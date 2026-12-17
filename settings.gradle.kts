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

rootProject.name = "portcullis-mobile"

include(":app")
include(":core-network")
include(":core-auth")
include(":core-ui")
include(":core-images")
include(":core-video")
include(":feature-panel")
include(":feature-images")
include(":feature-servitor")
