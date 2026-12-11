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
        mavenCentral()
        // NewPipe Extractor (YouTube / YouTube Music search, playlists and audio streams)
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "DriveTube"
include(":app")
