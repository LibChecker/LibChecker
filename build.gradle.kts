plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.android.test) apply false
  alias(libs.plugins.kotlin.parcelize) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.wire) apply false
  alias(libs.plugins.hiddenApiRefine) apply false
  alias(libs.plugins.ksp) apply false
  alias(libs.plugins.androidX.room3) apply false
  alias(libs.plugins.aboutlibraries) apply false
  alias(libs.plugins.gms) apply false
  alias(libs.plugins.firebase.crashlytics) apply false
  id("build-logic")
}

spotless {
  kotlin {
    target("src/**/*.kt", "build-logic/src/**/*.kt", "macrobenchmark/src/**/*.kt")
  }
  kotlinGradle {
    target("*.gradle.kts", "build-logic/*.gradle.kts", "macrobenchmark/*.gradle.kts")
  }
}
