plugins {
  `java-library`
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  id("build-logic")
}

dependencies {
  api(libs.kotlinX.serialization.json)
  api(libs.square.okio)
  api(libs.kapk)
  implementation(libs.kotlinX.serialization.jsonOkio)
  implementation(libs.kotlinX.coroutines.core)
  testImplementation(libs.kotlinTest)
}
