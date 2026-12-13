pluginManagement {
    repositories {
        // Only Android/Google artifacts come from Google's repo; everything else (e.g. the Kotlin
        // plugins) from Maven Central first. Avoids flaky "plugin was not found" in CI.
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroup("com.github.termux.termux-app") }
        }
    }
}

rootProject.name = "HermesForAndroid"
include(":app", ":core:ffi", ":core:runtime", ":core:gateway", ":core:phone")
