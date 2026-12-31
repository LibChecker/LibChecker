pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex(".*google.*")
        includeGroupByRegex(".*android.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }

  includeBuild("build-logic")
}

dependencyResolutionManagement {
  repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
  repositories {
    exclusiveContent {
      forRepository {
        if (providers.gradleProperty("githubPackagesUsername").isPresent) {
          maven("https://maven.pkg.github.com/libchecker/kapk") {
            name = "githubPackages"
            credentials(PasswordCredentials::class)
          }
        } else {
          // Offline builds can install the same version in Maven Local.
          mavenLocal()
        }
      }
      filter {
        includeModuleByRegex("io[.]github[.]libchecker", "kapk(-.*)?")
      }
    }
    google {
      content {
        includeGroupByRegex(".*google.*")
        includeGroupByRegex(".*android.*")
      }
    }
    maven("https://jitpack.io") {
      content {
        includeGroupByRegex("com.github.*")
      }
    }
    mavenCentral()
  }
}

plugins {
  id("com.gradle.develocity") version "4.6.2"
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

develocity {
  buildScan {
    termsOfUseUrl = "https://gradle.com/terms-of-service"
    termsOfUseAgree = "yes"
    // TODO: workaround for https://github.com/gradle/gradle/issues/22879.
    val isCI = providers.environmentVariable("CI").isPresent
    publishing.onlyIf { isCI }
  }
}

enableFeaturePreview("STABLE_CONFIGURATION_CACHE")
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")
enableFeaturePreview("NO_IMPLICIT_LOOKUP_IN_PARENT_PROJECTS")

include(":app", ":compat", ":hidden-api", ":macrobenchmark", ":snapshot", ":analysis", ":shared")

rootProject.name = "LibChecker"
