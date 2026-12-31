package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.domain.app.feature.BuildFeatureScan
import com.absinthe.libchecker.domain.app.feature.FeatureScanStatus
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.feature.archiveFeatures
import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.DexView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BuildFeatureScanTest {
  private class Input(private val files: Map<String, String>) : ApkBuildInput<String> {
    override fun entries() = files.keys.asSequence()
    override fun find(name: String) = name.takeIf(files::containsKey)
    override fun name(entry: String) = entry
    override fun isDirectory(entry: String) = false
    override fun firstLine(entry: String, maxChars: Int, checkCancelled: () -> Unit) = files.getValue(entry)
    override fun readText(entry: String, maxChars: Int, checkCancelled: () -> Unit) = files.getValue(entry)
    override fun property(entry: String, key: String, checkCancelled: () -> Unit): String? = error("unreadable properties")
    override fun firstValue(entry: String, prefix: String, checkCancelled: () -> Unit) = files.getValue(entry).removePrefix(prefix)
    override fun versionHeader(entry: String, validCounts: IntRange) = listOf(1, 9, 0)
    override fun scanClasses(
      entries: List<String>?,
      patterns: List<String>,
      hasAny: Boolean,
      probeRuntime: Boolean,
      checkCancelled: () -> Unit,
      onFailure: (UsageFailure) -> Unit
    ): ClassEvidence = error("Archive evidence should avoid DEX")
    override fun scanRuntime(entries: List<String>?, checkCancelled: () -> Unit, onFailure: (UsageFailure) -> Unit) = error("Unexpected runtime probe")
    override fun visitDex(
      fullIfPresent: String?,
      visitStrings: (suspend (DexStringView) -> Unit)?,
      checkCancelled: () -> Unit,
      onReadFailure: () -> Unit,
      visit: suspend (DexView) -> Unit
    ) = true
  }

  @Test fun strongerKotlinSourceWinsButFirstComposeVersionAndToolingMetadataAreStable() {
    val compose = "META-INF/androidx.compose.runtime_runtime.version"
    fun split(version: String) = Input(
      mapOf(
        compose to version,
        "kotlin-tooling-metadata.json" to """{"buildSystem":"Gradle","buildSystemVersion":"9.1","buildPlugin":"org.jetbrains.kotlin.gradle.plugin.KotlinAndroidPluginWrapper","buildPluginVersion":"$version","future":true}"""
      )
    )
    val scan = BuildFeatureScan(0, true, false, { null }, {})
    scan.read(Input(mapOf("META-INF/base.kotlin_module" to "", compose to "1.7.0")))
    assertEquals("1.9.x", scan.versions.kotlin.kotlinVersion)
    scan.read(split("2.3.20"))
    scan.read(split("2.4.0"))
    assertEquals("2.3.20", scan.versions.kotlin.kotlinVersion)
    assertEquals(KotlinVersionSource.TOOLING_METADATA, scan.versions.kotlin.kotlinVersionSource)
    assertEquals("1.7.0", scan.versions.compose)
    assertTrue(scan.usage.kotlinDetected && scan.usage.composeDetected)
  }

  @Test fun failedPreferredAgpSourceKeepsPositiveFallbackAndRequiresRetryEvenWithBudgetFailure() {
    val input = Input(mapOf("META-INF/com/android/build/gradle/app-metadata.properties" to "", "META-INF/MANIFEST.MF" to "Created-By: Android Gradle 9.0"))
    val agp = input.readAgpVersion()
    assertEquals(AgpVersionRead("9.0", false), agp)
    val usage = KotlinComposeUsage(kotlin = UsageSource.CLASS, failures = setOf(UsageFailure.BUDGET))
    val features = archiveFeatures(input, Features.SPLIT_APKS, usage, false, agp, {})
    assertEquals(Features.SPLIT_APKS or Features.AGP or Features.KOTLIN_USED, features.flags)
    assertEquals(FeatureScanStatus.RETRY, features.status)
    assertEquals(FeatureScanStatus.BUDGET_EXHAUSTED, archiveFeatures(input, 0, usage, false, agp.copy(complete = true), {}).status)
  }
}
