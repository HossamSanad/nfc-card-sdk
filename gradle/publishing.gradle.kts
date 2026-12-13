// Applied by every module that is published. Declares where artifacts go and the metadata
// they carry; each module adds its own publication.
//
//   ./gradlew publishToMavenLocal      installs into ~/.m2 for local consumers
//   ./gradlew publish                  uploads to GitHub Packages (needs GITHUB_ACTOR and
//                                      GITHUB_TOKEN, which the release workflow provides)

apply(plugin = "maven-publish")

configure<PublishingExtension> {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/HossamSanad/nfc-card-sdk")
            credentials {
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set(artifactId)
            description.set("CardKit: ISO 7816 smart card SDK")
            url.set("https://github.com/HossamSanad/nfc-card-sdk")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/licenses/MIT")
                }
            }
            scm {
                url.set("https://github.com/HossamSanad/nfc-card-sdk")
            }
        }
    }
}
