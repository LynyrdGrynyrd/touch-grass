// Hosted runners can hit Maven Central's shared IP limit before Gradle starts
// testing. Prefer Google's public Central mirror on CI, keeping the project's
// repositories as fallbacks. Android SDK artifacts still come from Google Maven.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

beforeSettings {
    listOf(pluginManagement.repositories, dependencyResolutionManagement.repositories).forEach { repos ->
        repos.maven(centralMirror) {
            content {
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("androidx(\\..*)?")
            }
        }
    }
}

// Robolectric fetches its Android runtimes independently of Gradle.
allprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("robolectric.dependency.repo.url", centralMirror)
    }
}
