import com.android.build.api.variant.LibraryAndroidComponentsExtension
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.mithun50.hermes.ffi"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(25); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // UniFFI's Kotlin bindings call into libhfa.so through JNA.
    api("${libs.jna.get()}@aar")
}

val rustDir = rootProject.layout.projectDirectory.dir("rust")
val cargoHome = providers.environmentVariable("CARGO_HOME").orElse(System.getProperty("user.home") + "/.cargo")
val cargoBin = cargoHome.map { "$it/bin/cargo" }
val ndkDir = providers.environmentVariable("ANDROID_NDK_HOME")
    .orElse(providers.provider { extensions.getByType(LibraryAndroidComponentsExtension::class.java).sdkComponents.ndkDirectory.get().asFile.absolutePath })
val abis = providers.gradleProperty("hfa.abis").orElse("arm64-v8a,x86_64")
val release = providers.gradleProperty("hfa.rustDebug").map { it != "true" }.orElse(true)

abstract class CargoNdkTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val crates: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val cargoToml: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) @get:Optional abstract val cargoLock: RegularFileProperty
    @get:Internal abstract val workDir: DirectoryProperty
    @get:Input abstract val cargo: Property<String>
    @get:Input abstract val ndk: Property<String>
    @get:Input abstract val abiList: Property<String>
    @get:Input abstract val releaseBuild: Property<Boolean>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun run() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val args = mutableListOf("ndk")
        abiList.get().split(',').forEach { args += listOf("-t", it.trim()) }
        args += listOf("-P", "29", "-o", out.absolutePath, "build", "-p", "hfa-ffi", "--locked")
        if (releaseBuild.get()) args += "--release"
        exec.exec {
            workingDir = this@CargoNdkTask.workDir.get().asFile
            executable = cargo.get()
            args(args)
            environment("ANDROID_NDK_HOME", ndk.get())
            environment("PATH", File(cargo.get()).parent + File.pathSeparator + System.getenv("PATH"))
        }
    }
}

abstract class UniffiBindgenTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val crates: DirectoryProperty
    @get:Internal abstract val workDir: DirectoryProperty
    @get:Input abstract val cargo: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun run() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val wd = workDir.get().asFile
        val path = File(cargo.get()).parent + File.pathSeparator + System.getenv("PATH")
        // Host build of the same crate: bindings are generated from its embedded metadata.
        exec.exec {
            workingDir = wd
            executable = cargo.get()
            args("build", "--locked", "-p", "hfa-ffi", "-p", "uniffi-bindgen")
            environment("PATH", path)
        }
        exec.exec {
            workingDir = wd
            executable = File(wd, "target/debug/uniffi-bindgen").absolutePath
            args("generate", "--language", "kotlin", "--no-format", "--out-dir", out.absolutePath, File(wd, "target/debug/libhfa.so").absolutePath)
            environment("PATH", path)
        }
    }
}

val cargoNdk = tasks.register<CargoNdkTask>("cargoNdk") {
    crates.set(rustDir.dir("crates"))
    cargoToml.set(rustDir.file("Cargo.toml"))
    cargoLock.set(rustDir.file("Cargo.lock"))
    workDir.set(rustDir)
    cargo.set(cargoBin)
    ndk.set(ndkDir)
    abiList.set(abis)
    releaseBuild.set(release)
    outputDir.set(layout.buildDirectory.dir("rustJniLibs"))
}

val uniffiBindgen = tasks.register<UniffiBindgenTask>("uniffiBindgen") {
    crates.set(rustDir.dir("crates"))
    workDir.set(rustDir)
    cargo.set(cargoBin)
    outputDir.set(layout.buildDirectory.dir("generated/uniffi"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoNdk, CargoNdkTask::outputDir)
        variant.sources.kotlin?.addGeneratedSourceDirectory(uniffiBindgen, UniffiBindgenTask::outputDir)
    }
}
