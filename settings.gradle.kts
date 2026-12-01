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
        if (providers.gradleProperty("octowayland").orNull == "true") {
            maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies") {
                content { includeGroup("org.jetbrains.kotlin-desktop-toolkit") }
            }
        }
    }
}

rootProject.name = "OctoPlayer"
include(":app", ":design", ":subsonic", ":shared:core", ":desktop", ":desktop-design")

// The native Wayland build is opt-in (./gradlew -Poctowayland=true ...): Linux x86_64 only, and not part of the
// release.
if (providers.gradleProperty("octowayland").orNull == "true") {
    include(":wayland-probe", ":desktop-wayland")
}
