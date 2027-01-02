pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "quietly-client"

include(":core")
include(":cli")
include(":ui")
include(":app")
include(":dev-http")
include(":phone-check")
project(":phone-check").projectDir = file("tools/phone-check")
include(":demo")
project(":demo").projectDir = file("tools/demo")
