import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Date-based versions: `YYYY.MM.DD[.N][-beta[.M]]`, e.g. `2026.12.13-beta`, `2026.12.20.1`.
 * Releases pass the git tag (`-PhfaVersion=v2026.12.13-beta`); local builds get today's date + `-dev`.
 * versionCode = YYYYMMDD * 100 + N, so later dates (and `.N` same-day rebuilds) always upgrade.
 */
val hfaVersion: String = (findProperty("hfaVersion") as String?)?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }
    ?: (LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy.MM.dd")) + "-dev")
val hfaVersionCode: Int = run {
    val m = Regex("""^(\d{4})\.(\d{2})\.(\d{2})(?:\.(\d{1,2}))?(?:-[0-9A-Za-z.]+)?$""").matchEntire(hfaVersion)
        ?: error("Version '$hfaVersion' is not YYYY.MM.DD[.N][-suffix]")
    val (y, mo, d, n) = m.destructured
    LocalDate.of(y.toInt(), mo.toInt(), d.toInt()) // rejects impossible dates
    (y + mo + d).toInt() * 100 + (n.ifEmpty { "0" }).toInt()
}

val signingProps = rootProject.file("signing.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "io.github.mithun50.hermes"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.mithun50.hermes"
        minSdk = 29
        targetSdk = 36
        versionCode = hfaVersionCode
        versionName = hfaVersion
    }

    signingConfigs {
        if (signingProps != null) {
            create("release") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Never fall back to the debug key: an unsigned APK is better than a mis-signed one.
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    splits {
        abi {
            // AGP can't build ABI splits and an app bundle in one invocation (issuetracker 402800800):
            // bundles carry every ABI anyway, so build the .aab in a separate Gradle run.
            isEnable = gradle.startParameter.taskNames.none { it.contains("bundle", ignoreCase = true) }
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true // one APK for any phone, alongside the smaller per-ABI ones
        }
    }

    packaging {
        // proot & friends must be extracted to nativeLibraryDir to be executable (W^X on Android 10+).
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
}

kotlin { jvmToolchain(25); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core:runtime"))
    implementation(project(":core:gateway"))
    implementation(project(":core:phone"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.termux.terminal.view)
    testImplementation(libs.junit)
}
