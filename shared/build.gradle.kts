plugins {
  jacoco
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
  id("build-logic")
}

kotlin {
  jvm()
  macosArm64()
  linuxX64()
  mingwX64()

  sourceSets {
    commonMain.dependencies {
      api(projects.analysis)
      api(projects.snapshot)
      api(libs.androidX.lifecycle.viewModel)
      api(libs.androidX.lifecycle.savedState)
      api(libs.kotlinX.coroutines.core)
      implementation(libs.androidX.annotation)
      implementation(libs.kotlinX.serialization.json)
    }
    nativeMain.dependencies {
      implementation(libs.kotlinX.atomicfu)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
    }
  }
}

jacoco {
  toolVersion = libs.versions.jacoco.get()
}

val unitCoverage = providers.gradleProperty("unitCoverage").isPresent
val jvmTest = tasks.named<Test>("jvmTest") {
  extensions.configure<JacocoTaskExtension> {
    isEnabled = unitCoverage
  }
}

tasks.register("test") {
  group = "verification"
  dependsOn(jvmTest)
}

tasks.register<JacocoReport>("jacocoTestReport") {
  group = "verification"
  enabled = unitCoverage
  dependsOn(jvmTest)
  val main = kotlin.targets.getByName("jvm").compilations.getByName("main")
  classDirectories.from(main.output.classesDirs)
  sourceDirectories.from(main.allKotlinSourceSets.map { it.kotlin.sourceDirectories })
  executionData(jvmTest.get())
  if (unitCoverage) {
    // App tests also exercise the shared code via Android adapters.
    dependsOn(":app:testFossDebugUnitTest")
    executionData(layout.projectDirectory.file("../app/build/outputs/unit_test_code_coverage/fossDebugUnitTest/testFossDebugUnitTest.exec"))
  }
  reports.xml.required = true
  reports.xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml"))
}
