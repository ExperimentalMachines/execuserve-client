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
        if (providers.gradleProperty("usePublishedClient").orNull == "true") {
            maven {
                url = uri(layout.rootDirectory.dir("build/release-repository"))
                content { includeGroup(providers.gradleProperty("GROUP").get()) }
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "execuserve-client"

// The library other apps depend on.
include(":client")
// A small app that uses it, and whose instrumented tests run against ExecuServe on a phone.
include(":sample")
// Compiles :client's public API with nothing but :client on the classpath.
include(":consumer-check")
