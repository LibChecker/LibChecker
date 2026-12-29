plugins {
  `java-library`
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  id("build-logic")
}

dependencies {
  api(libs.kotlinX.serialization.json)
  testImplementation(libs.kotlinTest)
}
