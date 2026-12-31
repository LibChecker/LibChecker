plugins {
  `java-library`
  jacoco
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  id("build-logic")
}

dependencies {
  api(projects.analysis)
  api(projects.snapshot)
  api(libs.androidX.lifecycle.viewModel)
  api(libs.androidX.lifecycle.savedState)
  api(libs.kotlinX.coroutines.core)
  implementation(libs.androidX.annotation)
  implementation(libs.kotlinX.serialization.json)
  testImplementation(libs.kotlinTest)
}

jacoco {
  toolVersion = libs.versions.jacoco.get()
}

val unitCoverage = providers.gradleProperty("unitCoverage").isPresent
tasks.test {
  extensions.configure<JacocoTaskExtension> {
    isEnabled = unitCoverage
  }
}

tasks.jacocoTestReport {
  enabled = unitCoverage
  dependsOn(tasks.test)
  if (unitCoverage) {
    // App tests also exercise the shared code via Android adapters.
    dependsOn(":app:testFossDebugUnitTest")
    executionData(layout.projectDirectory.file("../app/build/outputs/unit_test_code_coverage/fossDebugUnitTest/testFossDebugUnitTest.exec"))
  }
  reports.xml.required = true
}
