plugins {
  alias(libs.plugins.android.library)
  id("build-logic")
}

android {
  namespace = "com.absinthe.libchecker.compat"

  defaultConfig {
    minSdk = AndroidSdk.minSdk
  }

  configureChannelFlavors()
}

registerLibraryBoundaries()

dependencies {
  api(libs.androidX.annotation)
  api(libs.androidX.recyclerView)
  api(libs.brvah)
  api(libs.google.material)

  implementation(libs.timber)

  "marketCompileOnly"(fileTree("../app/ohos"))
}
