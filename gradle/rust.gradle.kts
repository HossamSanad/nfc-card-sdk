// Shared by the modules that compile Rust. Adds `findCargo`, which locates cargo lazily so
// that a machine without Rust can still build every module that does not need it.

val findCargo: () -> String = {
    val windows = System.getProperty("os.name").startsWith("Windows")
    val name = if (windows) "cargo.exe" else "cargo"
    val candidates = listOfNotNull((findProperty("cargo") as String?)?.let(::File)) +
        System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, name) } +
        File(System.getProperty("user.home"), ".cargo/bin/$name") +
        File("/opt/homebrew/opt/rustup/bin/$name")
    candidates.firstOrNull { it.canExecute() }?.absolutePath
        ?: throw GradleException("cargo not found. Install Rust (https://rustup.rs) or pass -Pcargo=/path/to/cargo")
}

extra["findCargo"] = findCargo
