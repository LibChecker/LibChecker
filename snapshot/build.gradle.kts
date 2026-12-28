plugins {
  `java-library`
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.wire)
  id("build-logic")
}

dependencies {
  api(libs.square.okio)
  api(libs.square.wire.runtime)
  testImplementation(libs.kotlinTest)
}

wire {
  root("protocol.Snapshot")
  kotlin {}
}
