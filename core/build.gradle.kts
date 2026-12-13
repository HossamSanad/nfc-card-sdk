plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
}

group = "io.github.hossamsanad.cardkit"
version = "0.1.0-SNAPSHOT"

kotlin {
    // Every public declaration must state its visibility and type: the API of a library
    // should never change by accident.
    explicitApi()
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
    // The public API is written to api/ and compared on every build: a change to it fails
    // `check` until `./gradlew updateKotlinAbi` records it on purpose.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed", "skipped")
        showStandardStreams = false
    }
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

java {
    withSourcesJar()
}

configure<PublishingExtension> {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "cardkit-core"
            from(components["java"])
        }
    }
}
