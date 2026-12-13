plugins {
    alias(libs.plugins.android.library)
}

group = "io.github.hossamsanad.cardkit"
version = "0.1.0-SNAPSHOT"

android {
    namespace = "io.github.hossamsanad.cardkit.android"
    // Compiled against the newest API the AndroidX libraries ask for; minSdk and targetSdk
    // decide what the code runs on.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // Android 9: the first release with StrongBox, which KeystoreSigner asks for.
        minSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

android {
    lint {
        warningsAsErrors = true
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    // Both appear in this library's public API.
    api(project(":core"))
    api(project(":device-binding"))
    implementation(libs.kotlinx.coroutines.android)

    androidTestImplementation(kotlin("test"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

android {
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

// The release component exists only after the Android plugin has created its variants.
afterEvaluate {
    configure<PublishingExtension> {
        publications {
            create<MavenPublication>("maven") {
                artifactId = "cardkit-android"
                from(components["release"])
            }
        }
    }
}
