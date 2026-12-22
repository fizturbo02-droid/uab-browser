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

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "UAB Browser"

include(":app")
include(":core")
include(":storage")
include(":browser")
include(":profiles")
include(":inspector")
include(":recorder")
include(":automation")
include(":extraction")
include(":conditions")
include(":workflow")
include(":scripting")
include(":visual")
include(":diagnostics")
