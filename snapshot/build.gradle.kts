plugins {
  `java-library`
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.wire)
  id("build-logic")
}

dependencies {
  api(libs.square.okio)
  api(libs.square.wire.runtime)
  api(libs.kotlinX.serialization.json)
  api(libs.kotlinX.datetime)
  implementation(libs.kotlinX.coroutines.core)
  testImplementation(libs.kotlinTest)
}

wire {
  root("protocol.Snapshot")
  kotlin {}
}
