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
        // GeckoView (Mozilla's browser engine) is published here.
        maven { url = uri("https://maven.mozilla.org/maven2/") }
    }
}

rootProject.name = "DesktopBrowser"
include(":app")
include(":desktop")
