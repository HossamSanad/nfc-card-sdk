import org.gradle.internal.os.OperatingSystem

plugins {
    alias(libs.plugins.kotlin.jvm)
}

group = "io.github.hossamsanad.cardkit"
version = "0.1.0-SNAPSHOT"

// This module puts the Rust TLV decoder (rust/cardkit-tlv) behind the same Kotlin types as
// :core. The Rust library and the Kotlin sources that call it are both produced by the build:
// nothing generated is checked in.

val rustDir = rootProject.layout.projectDirectory.dir("rust")
val rustLibraryDir = rustDir.dir("target/release")
val bindingsDir = layout.buildDirectory.dir("generated/uniffi/kotlin")

val os = OperatingSystem.current()
val rustLibraryName = when {
    os.isMacOsX -> "libcardkit_ffi.dylib"
    os.isWindows -> "cardkit_ffi.dll"
    else -> "libcardkit_ffi.so"
}

apply(from = rootProject.file("gradle/rust.gradle.kts"))

@Suppress("UNCHECKED_CAST")
val findCargo = extra["findCargo"] as () -> String

/** Runs cargo with its own directory on PATH, so that it finds rustc when the shell does not. */
fun Exec.cargo(vararg arguments: String) {
    val cargo = findCargo()
    environment("PATH", File(cargo).parent + File.pathSeparator + System.getenv("PATH").orEmpty())
    // UniFFI reads the interface from the library's symbol table. On Linux, `strip = true` in
    // the release profile removes that table, so the host library (used only for the JVM
    // tests and to generate the bindings) is built unstripped.
    environment("CARGO_PROFILE_RELEASE_STRIP", "false")
    commandLine(cargo, *arguments)
}

val rustSources = fileTree(rustDir) {
    include("Cargo.toml", "Cargo.lock", "*/Cargo.toml", "*/uniffi.toml", "*/src/**")
}

val cargoBuild = tasks.register<Exec>("cargoBuild") {
    description = "Compiles the Rust decoder into a shared library for this machine."
    workingDir = rustDir.asFile
    inputs.files(rustSources)
    outputs.file(rustLibraryDir.file(rustLibraryName))
    doFirst {
        cargo("build", "--release", "--locked", "-p", "cardkit-ffi")
    }
}

val generateBindings = tasks.register<Exec>("generateBindings") {
    description = "Generates the Kotlin side of the Rust interface with UniFFI."
    dependsOn(cargoBuild)
    workingDir = rustDir.asFile
    inputs.files(rustSources)
    outputs.dir(bindingsDir)
    doFirst {
        cargo(
            "run", "--quiet", "--release", "--locked", "-p", "cardkit-ffi",
            "--features", "cli", "--bin", "uniffi-bindgen", "--",
            "generate", "--library", rustLibraryDir.file(rustLibraryName).asFile.absolutePath,
            "--language", "kotlin", "--no-format",
            "--out-dir", bindingsDir.get().asFile.absolutePath,
        )
    }
}

kotlin {
    jvmToolchain(21)
    // Explicit-API mode and warnings-as-errors are left off here, unlike in :core: the
    // generated sources share this source set and follow neither.
    sourceSets.main {
        kotlin.srcDir(generateBindings.map { bindingsDir })
    }
}

dependencies {
    api(project(":core"))
    implementation(libs.jna)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    dependsOn(cargoBuild)
    // JNA loads the library by name from this directory.
    systemProperty("jna.library.path", rustLibraryDir.asFile.absolutePath)
    inputs.file(rustLibraryDir.file(rustLibraryName))
}
