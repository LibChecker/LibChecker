plugins {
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
      api(libs.kotlinX.serialization.json)
      api(libs.square.okio)
      api(libs.kapk)
      implementation(libs.kotlinX.serialization.jsonOkio)
      implementation(libs.kotlinX.coroutines.core)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
    }
  }
}

tasks.register("test") {
  group = "verification"
  dependsOn("jvmTest")
}
