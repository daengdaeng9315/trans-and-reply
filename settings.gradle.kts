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
        // Rokid Nexus plugin SDK (bus-client + shared) is published through JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "rokid-travel-coach"
include(":app")
