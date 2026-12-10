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
    }
}

rootProject.name = "DELTA"

include(":app")
include(":design-system")
include(":linux-runtime")
include(":agent-manager")
include(":provider-manager")
include(":memory-engine")
include(":updater")