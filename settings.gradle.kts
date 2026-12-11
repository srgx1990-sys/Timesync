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
        // Regional Maven Central mirror avoids transient HTTP 429 responses from repo.maven.apache.org.
        maven {
            name = "MavenCentralAsiaMirror"
            url = uri("https://maven-central-asia.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}
rootProject.name = "Timesync"
include(":app", ":touchreceiver")
