plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.wire)
  id("build-logic")
}

kotlin {
  jvm()
  macosArm64()
  linuxX64()
  mingwX64()

  sourceSets {
    commonMain.dependencies {
      api(libs.square.okio)
      api(libs.square.wire.runtime)
      api(libs.kotlinX.serialization.json)
      api(libs.kotlinX.datetime)
      implementation(libs.kotlinX.coroutines.core)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
    }
  }
}

wire {
  root("protocol.Snapshot")
  kotlin {}
}

// Keep the existing JVM verification entry point for local scripts and root test runs.
tasks.register("test") {
  group = "verification"
  dependsOn("jvmTest")
}
