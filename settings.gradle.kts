pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories { mavenCentral() }
}
rootProject.name = "ktor-server-cf-workers-root"
include(":ktor-server-cf-workers", ":hello")
project(":hello").projectDir = file("samples/hello")
