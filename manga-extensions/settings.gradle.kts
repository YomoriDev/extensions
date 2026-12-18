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
        maven("https://jitpack.io")
    }
}

rootProject.name = "yomori-manga-extensions"

include(":rnscanlation")
include(":mhscans")
include(":manhwalatino")
include(":manhwaweb")
include(":olympusscanlation")
