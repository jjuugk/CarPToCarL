pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "CarPToCarL"
include(":app")
// AAP（Android Auto）协议核：纯 JVM、GPL-3.0，原样搬入的 AARE v1.6.0。
// 独立 module 使其不进 app 的 spotless target（app/src/**）与 Android lint。
include(":aap")
