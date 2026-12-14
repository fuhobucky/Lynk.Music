pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com[.]github[.].*") }
        }
        maven("https://raw.githubusercontent.com/bravepipeproject/maven-repo/master/repository")
    }
}
rootProject.name = "LynkMusic"
include(":androidApp")
