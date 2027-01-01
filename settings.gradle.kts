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
rootProject.name = "Darkloom"
include(":core", ":design", ":engine", ":camera", ":gallery", ":photo-editor", ":video-editor", ":search", ":cutout", ":eraser", ":updater", ":app")
