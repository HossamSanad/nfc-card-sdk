pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "nfc-card-sdk"

include(":core")
include(":core-native")
include(":device-binding")
include(":verifier")
include(":cardkit-android")
include(":cardkit-android-native")
include(":app")
