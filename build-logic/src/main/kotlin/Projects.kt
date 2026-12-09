import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import groovy.json.JsonOutput
import java.io.File
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

const val baseVersionName = "2.5.6"

object AndroidSdk {
  const val compileSdk = 37
  const val compileSdkMinor = 2
  const val targetSdk = 37
  const val minSdk = 26
}

fun CommonExtension.configureChannelFlavors() {
  flavorDimensions += "channel"
  for (channel in listOf("foss", "market")) {
    productFlavors.create(channel).dimension = "channel"
  }
}

internal fun Project.configureApplication() {
  val projectVersion = resolveProjectVersion()
  val releaseInfo = JsonOutput.toJson(
    mapOf(
      "baseVersion" to baseVersionName,
      "versionName" to projectVersion.name,
      "versionCode" to projectVersion.code,
      "stable" to !projectVersion.isDev,
      "minSdk" to AndroidSdk.minSdk,
      "targetSdk" to AndroidSdk.targetSdk,
      "compileSdk" to AndroidSdk.compileSdk
    )
  )
  val metadata = tasks.register("writeReleaseInfo") {
    inputs.property("releaseInfo", releaseInfo)
    outputs.file(layout.buildDirectory.file("outputs/release-info.json"))
    doLast {
      outputs.files.singleFile.writeText(releaseInfo + "\n")
    }
  }
  registerDistributionApks(metadata)

  includeKotlinToolingMetadataInApk()
  if (!projectVersion.isDev) {
    extensions.configure<ApplicationAndroidComponentsExtension> {
      onVariants { variant ->
        variant.sources.manifests.addStaticManifestFile("src/stable/AndroidManifest.xml")
      }
    }
  }
  extensions.configure<ApplicationExtension> {
    setupBaseModule()
    defaultConfig {
      versionCode = projectVersion.code
      versionName = projectVersion.name
      minSdk = AndroidSdk.minSdk
      targetSdk = AndroidSdk.targetSdk

      androidResources {
        ignoreAssetsPatterns += "!PublicSuffixDatabase.list" // OkHttp5
        generateLocaleConfig = true
        localeFilters += mutableSetOf(
          "en",
          "ar-rSA",
          "de-rDE",
          "in-rID",
          "iw-rIL",
          "ja-rJP",
          "pt-rBR",
          "ru-rRU",
          "tr-rTR",
          "uk-rUA",
          "vi-rVN",
          "zh-rCN",
          "zh-rTW",
          "zh-rHK"
        )
      }
    }
    val releaseStoreFile = providers.gradleProperty("releaseStoreFile")
    val releaseSigning = if (releaseStoreFile.isPresent) {
      signingConfigs.create("release") {
        storeFile = File(releaseStoreFile.get())
        storePassword = providers.gradleProperty("releaseStorePassword").get()
        keyAlias = providers.gradleProperty("releaseKeyAlias").get()
        keyPassword = providers.gradleProperty("releaseKeyPassword").get()
      }
    } else {
      signingConfigs.getByName("debug")
    }
    buildTypes {
      debug {
        applicationIdSuffix = ".debug"
      }
      release {
        isMinifyEnabled = true
        isShrinkResources = true
      }
      configureEach {
        signingConfig = releaseSigning
        buildConfigField("Boolean", "IS_DEV_VERSION", projectVersion.isDev.toString())
      }
    }
  }
}

internal fun CommonExtension.setupBaseModule() {
  compileSdk = AndroidSdk.compileSdk
  compileSdkMinor = AndroidSdk.compileSdkMinor
  lint.toolchain.languageVersion.set(javaToolchainVersion)

  // App and compat intentionally keep Java parser and shim sources under src/*/kotlin.
  sourceSets.configureEach {
    java.directories.add("src/$name/kotlin")
  }
}

private data class ProjectVersion(
  val name: String,
  val code: Int,
  val isDev: Boolean
)

private fun Project.resolveProjectVersion(): ProjectVersion {
  val isDev = exec("git", "tag", "--points-at", "HEAD", "--list", baseVersionName).isEmpty()
  providers.gradleProperty("publicationTag").orNull?.let { tag ->
    require(tag == baseVersionName && !isDev) {
      "Publication tag $tag must match $baseVersionName and point to HEAD"
    }
  }
  val suffix = if (isDev) ".dev" else ""
  val commit = exec("git", "rev-parse", "--short=7", "HEAD")
  val code = exec("git", "rev-list", "--count", "HEAD").toInt()

  return ProjectVersion(
    name = "$baseVersionName$suffix.$commit",
    code = code,
    isDev = isDev
  )
}

private fun Project.exec(vararg command: String): String = providers.exec {
  commandLine(*command)
}.standardOutput.asText.get().trim()
