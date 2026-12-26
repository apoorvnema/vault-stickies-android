pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Robolectric (tests only) comes from Google's mirror of Maven Central:
        // Central itself often refuses its large files (429 Too Many Requests).
        exclusiveContent {
            forRepository { maven("https://maven-central.storage-download.googleapis.com/maven2/") }
            filter { includeGroup("org.robolectric") }
        }
        mavenCentral()
    }
}
rootProject.name = "vault-stickies-mobile"
include(":app")
