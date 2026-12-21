pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: Central answers CI runners with 429 (Too Many Requests) at times
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central first: Central answers CI runners with 429 (Too Many Requests) at times
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "MiniiChat"
include(":app")
include(":whisper-opt")
include(":whisper-gpu")
include(":llm-local")
