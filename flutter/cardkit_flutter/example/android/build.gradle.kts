allprojects {
    repositories {
        google()
        mavenCentral()
        // An app resolves its plugins' dependencies itself, so it needs the SDK's repository too.
        mavenLocal {
            content { includeGroup("io.github.hossamsanad.cardkit") }
        }
    }
}

val newBuildDir: Directory =
    rootProject.layout.buildDirectory
        .dir("../../build")
        .get()
rootProject.layout.buildDirectory.value(newBuildDir)

subprojects {
    val newSubprojectBuildDir: Directory = newBuildDir.dir(project.name)
    project.layout.buildDirectory.value(newSubprojectBuildDir)
}
subprojects {
    project.evaluationDependsOn(":app")
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}
