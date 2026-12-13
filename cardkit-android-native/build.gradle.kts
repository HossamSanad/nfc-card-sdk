import org.gradle.internal.os.OperatingSystem

plugins {
    alias(libs.plugins.android.library)
}

group = "io.github.hossamsanad.cardkit"
version = "0.1.0-SNAPSHOT"

// The Rust TLV decoder for Android: the same crate and the same Kotlin wrapper as
// :core-native, cross-compiled with the NDK and packaged as an AAR with one .so per ABI.

apply(from = rootProject.file("gradle/rust.gradle.kts"))

@Suppress("UNCHECKED_CAST")
val findCargo = extra["findCargo"] as () -> String

val rustDir = rootProject.layout.projectDirectory.dir("rust")
val jniLibsDir = layout.buildDirectory.dir("rustJniLibs")
val coreNative = project(":core-native")

// The lowest Android version the libraries are linked for. Matches minSdk.
val minApi = 28

/** Android ABI name to Rust target triple. arm64 for phones, x86_64 for emulators on CI. */
val abis = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "x86_64" to "x86_64-linux-android",
)

android {
    namespace = "io.github.hossamsanad.cardkit.nativecore"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    // Pinned so that every machine links with the same toolchain.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = minApi
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets.getByName("main") {
        jniLibs.directories.add(jniLibsDir.get().asFile.path)
        // The wrapper is written once, in :core-native; the UniFFI sources are generated there.
        kotlin.directories.add(coreNative.file("src/main/kotlin").path)
        kotlin.directories.add(coreNative.layout.buildDirectory.dir("generated/uniffi/kotlin").get().asFile.path)
    }

    lint {
        warningsAsErrors = true
    }
}

val ndkDirectory = androidComponents.sdkComponents.ndkDirectory

val cargoBuildTasks = abis.map { (abi, triple) ->
    val cargoBuild = tasks.register<Exec>("cargoBuild${abi.replace("-", "").replaceFirstChar(Char::uppercase)}") {
        description = "Cross-compiles the Rust decoder for $abi."
        workingDir = rustDir.asFile
        inputs.files(fileTree(rustDir) { include("Cargo.toml", "Cargo.lock", "*/Cargo.toml", "*/src/**") })
        outputs.file(rustDir.file("target/$triple/release/libcardkit_ffi.so"))
        doFirst {
            val cargo = findCargo()
            val host = if (OperatingSystem.current().isMacOsX) "darwin-x86_64" else "linux-x86_64"
            val linker = ndkDirectory.get().file("toolchains/llvm/prebuilt/$host/bin/$triple$minApi-clang").asFile
            if (!linker.exists()) throw GradleException("NDK linker not found: $linker")
            environment("PATH", File(cargo).parent + File.pathSeparator + System.getenv("PATH").orEmpty())
            // Cargo reads the linker for a target from this variable.
            environment("CARGO_TARGET_${triple.uppercase().replace("-", "_")}_LINKER", linker.absolutePath)
            commandLine(cargo, "build", "--release", "--locked", "-p", "cardkit-ffi", "--target", triple)
        }
    }
    tasks.register<Copy>("copyRustLibrary${abi.replace("-", "").replaceFirstChar(Char::uppercase)}") {
        from(cargoBuild)
        into(jniLibsDir.map { it.dir(abi) })
    }
}

tasks.named("preBuild") {
    dependsOn(cargoBuildTasks)
    dependsOn(":core-native:generateBindings")
}

dependencies {
    api(project(":core"))
    // The generated bindings call the library through JNA; the AAR carries JNA's own .so files.
    implementation("${libs.jna.get()}@aar")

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
                artifactId = "cardkit-android-native"
                from(components["release"])
            }
        }
    }
}
