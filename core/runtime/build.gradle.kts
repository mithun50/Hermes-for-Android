plugins {
    alias(libs.plugins.android.library)
}

val manifestUrl = providers.gradleProperty("hfa.manifestUrl")
    .orElse("https://github.com/mithun50/Hermes-for-Android/releases/download/rootfs-stable/manifest-{arch}.json")

android {
    namespace = "io.github.mithun50.hermes.runtime"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 29
        buildConfigField("String", "MANIFEST_URL", "\"${manifestUrl.get()}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The androidTest APK must extract proot to nativeLibraryDir, same as the app.
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // proot binaries fetched by scripts/fetch_proot.py
    sourceSets["main"].jniLibs.directories.add("prootLibs")
    testOptions.unitTests.isReturnDefaultValues = true
}

kotlin { jvmToolchain(25); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api(project(":core:ffi"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.datastore.preferences)
    api(libs.kotlinx.coroutines.android)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
