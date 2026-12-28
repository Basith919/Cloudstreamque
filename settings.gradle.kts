pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven("https://jitpack.io")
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

rootProject.name = "Cloudstreamque"
include(":AnimeKU")

// Auto-include provider modules added to this repository.
rootDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
    if (dir.name != "AnimeKU" && File(dir, "build.gradle.kts").isFile) include(":${dir.name}")
}
