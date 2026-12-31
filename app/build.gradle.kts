import com.android.build.api.dsl.ManagedVirtualDevice
import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import com.google.firebase.crashlytics.buildtools.gradle.tasks.InjectMappingFileIdTask
import com.google.firebase.crashlytics.buildtools.gradle.tasks.InjectVersionControlInfoTask
import com.google.gms.googleservices.GoogleServicesTask

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.parcelize)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.hiddenApiRefine)
  alias(libs.plugins.ksp)
  alias(libs.plugins.androidX.room3)
  alias(libs.plugins.aboutlibraries)
  alias(libs.plugins.gms)
  alias(libs.plugins.firebase.crashlytics)
  id("build-logic")
  id("res-opt")
}

val rulesBundleTestData = configurations.create("rulesBundleTestData") {
  isCanBeConsumed = false
  isTransitive = false
}
tasks.withType<Test>().configureEach {
  val archive = files(rulesBundleTestData)
  inputs.files(archive)
  doFirst { systemProperty("rulesBundleAar", archive.singleFile.absolutePath) }
}

ksp {
  arg("appfunctions:aggregateAppFunctions", "true")
}

room3 {
  schemaDirectory("$projectDir/schemas")
}

android {
  namespace = "com.absinthe.libchecker"
  testOptions.managedDevices.localDevices.create("coreApi29") {
    device = "Pixel 2"
    apiLevel = 29
    // The x86 API 29 emulator can start with a 16 MiB runtime heap on hosted runners.
    require64Bit = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
    systemImageSource = "google"
  }
  testOptions.managedDevices.localDevices.create("coreApi37") {
    device = "Pixel 6"
    apiLevel = 37
    pageAlignment = ManagedVirtualDevice.PageAlignment.FORCE_16KB_PAGES
    systemImageSource = "google"
  }

  defaultConfig {
    applicationId = "com.absinthe.libchecker"
    testInstrumentationRunner = "com.absinthe.libchecker.CoreTestRunner"
  }

  // Run transport contracts on the JVM while preserving both Android runtime checks.
  sourceSets.getByName("test").kotlin.directories.add("src/sharedTest/kotlin")
  sourceSets.getByName("androidTest").kotlin.directories.add("src/sharedTest/kotlin")

  buildFeatures {
    aidl = true
    buildConfig = true
    viewBinding = true
  }

  buildTypes {
    debug {
      enableUnitTestCoverage = providers.gradleProperty("unitCoverage").isPresent
      configure<CrashlyticsExtension> {
        mappingFileUploadEnabled = false
      }
    }
    release {
      optimization {
        enable = true
        // Review local consumer rules whenever these catalog versions change.
        keepRules {
          includeDefault = false
          ignoreFrom(
            libs.androidX.annotation.jvm.get().toString(),
            libs.androidX.coordinatorLayout.get().toString(),
            libs.androidX.recyclerView.get().toString(),
            libs.google.material.get().toString()
          )
        }
      }
    }
    create("benchmark") {
      initWith(getByName("release"))
      applicationIdSuffix = ".debug"
      matchingFallbacks += listOf("release")
      proguardFiles("src/benchmark/keepRules/proguard-rules.keep")
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  configureChannelFlavors()
  productFlavors {
    named("foss") {
      isDefault = true
      buildConfigField("Boolean", "IS_FOSS", "true")
      configure<CrashlyticsExtension> {
        mappingFileUploadEnabled = false
      }
    }
    named("market") {
      // AGP 9.5 exposes no non-deprecated flavor/variant keepRules API.
      @Suppress("DEPRECATION")
      optimization {
        keepRules { ignoreFrom(libs.google.playServices.basement.get().toString()) }
      }
      buildConfigField("Boolean", "IS_FOSS", "false")
    }
    configureEach {
      manifestPlaceholders["channel"] = this.name
    }
  }

  packaging {
    jniLibs {
      excludes += "lib/**/libdatastore_shared_counter.so" // Jetpack DataStore
    }
    resources {
      excludes += setOf(
        "META-INF/**",
        "okhttp3/**",
        "kotlin/**",
        "org/**",
        "**.properties",
        "**.bin",
        "**/*.proto"
      )
    }
  }

  lint {
    disable += "MissingTranslation"
  }

  dependenciesInfo.includeInApk = false
}

registerAppBoundaries(rulesBundleTestData)

// Both plugins register resource producers for every flavor. A skipped task can still
// expose its old output to the resource merger in an existing checkout.
tasks.configureEach {
  when {
    this is GoogleServicesTask && name.startsWith("processFoss") -> outputDirectory
    this is InjectMappingFileIdTask && name.startsWith("injectCrashlyticsMappingFileIdFoss") -> resourceDir
    this is InjectVersionControlInfoTask && name.startsWith("injectCrashlyticsVersionControlInfoFoss") -> resourceDir
    else -> return@configureEach
  }.set(layout.buildDirectory.dir("generated/unusedFossResources/$name"))
  enabled = false
}

androidComponents {
  onVariants { variant ->
    variant.outputs.forEach { output ->
      // Only disposable PR emulators use a stable version. Keep real source
      // revisions in the job summary instead of invalidating BuildConfig on every push.
      if (variant.name == "fossDebug" && providers.environmentVariable("LC_PR_EMULATOR").orNull == "true") {
        output.versionName.set("$baseVersionName.dev.ci")
      }
      output.outputFileName.set(
        output.versionName.zip(output.versionCode) { versionName, versionCode ->
          "LibChecker-$versionName-$versionCode-${variant.buildType}.apk"
        }
      )
    }
  }
}

dependencies {
  implementation(projects.compat)
  implementation(projects.shared)
  implementation(projects.analysis)
  implementation(projects.snapshot)
  compileOnly(projects.hiddenApi)

  implementation(libs.kotlinX.coroutines)
  implementation(libs.kotlinX.datetime)
  implementation(libs.kotlinX.serialization.json)
  implementation(platform(libs.koin.bom))
  implementation(libs.koin.android)

  implementation(libs.androidX.activity)
  implementation(libs.androidX.appcompat)
  implementation(libs.androidX.appfunctions)
  implementation(libs.androidX.browser)
  implementation(libs.androidX.collection)
  implementation(libs.androidX.constraintLayout)
  implementation(libs.androidX.core)
  implementation(libs.androidX.fragment)
  implementation(libs.bundles.androidX.lifecycle)
  implementation(libs.androidX.preference)
  implementation(libs.androidX.recyclerView)
  implementation(libs.androidX.room3.runtime)
  implementation(libs.androidX.viewPager2)
  implementation(libs.androidX.window)

  implementation(libs.google.material)
  implementation(libs.appIconLoader)
  implementation(libs.bundles.coil)
  implementation(libs.fastScroll)
  implementation(libs.mpAndroidChart)
  implementation(libs.rikkax.borderview)

  implementation(libs.square.okHttp)
  implementation(libs.square.okio)
  implementation(libs.bundles.retrofit)

  implementation(libs.kapk)
  implementation(libs.lc.rules)

  implementation(libs.hiddenApiBypass)
  implementation(libs.rikka.refine.runtime)
  implementation(libs.bundles.shizuku)

  implementation(libs.aboutlibraries.core)
  implementation(libs.timber)

  ksp(libs.androidX.appfunctions.compiler)
  ksp(libs.androidX.room3.compiler)

  "marketImplementation"(platform(libs.firebase.bom))
  "marketImplementation"(libs.bundles.firebase) {
    exclude(group = "com.google.android.gms", module = "play-services-ads-identifier")
  }

  constraints {
    // Sessions 4.0.3 removed the single-process DataStore fallback and crashes at
    // startup without libdatastore_shared_counter.so, which we exclude above.
    add("marketImplementation", libs.firebase.sessions)
  }

  add(rulesBundleTestData.name, libs.lc.rules)
  testImplementation(libs.archunit)
  testImplementation(libs.kotlinTest)
  testImplementation(libs.square.wire.runtime)
  androidTestImplementation(libs.androidX.room3.testing)
  androidTestImplementation(libs.androidX.test.ext.junit)
  androidTestImplementation(libs.androidX.test.runner)
  androidTestImplementation(libs.square.mockWebServer)
}

aboutLibraries {
  collect {
    configPath = file("aboutlibraries")
  }
}
