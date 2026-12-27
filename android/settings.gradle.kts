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
rootProject.name = "HopMap"
include(":app")

// The Murena account and the groups, shared with FrogTick: built from its sources, in the folder pond-kit next
// to this repository, or the one given with -PpondKitDir=<path>.
includeBuild(
    providers.gradleProperty("pondKitDir").orNull?.let { File(it) }
        ?: generateSequence(rootDir.parentFile) { it.parentFile }.map { File(it, "pond-kit") }.firstOrNull { it.isDirectory }
        ?: error("pond-kit not found next to HopMap"),
)
