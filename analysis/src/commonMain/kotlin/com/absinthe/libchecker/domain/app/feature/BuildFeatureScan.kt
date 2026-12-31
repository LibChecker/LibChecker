package com.absinthe.libchecker.domain.app.feature

import com.absinthe.libchecker.domain.app.buildmetadata.AgpVersionRead
import com.absinthe.libchecker.domain.app.buildmetadata.ApkBuildInput
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.PackageBuildVersions
import com.absinthe.libchecker.domain.app.buildmetadata.R8BuildMetadataDetector
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable

const val XPOSED_ENTRY = "META-INF/xposed/module.prop"

data class ArchiveFeatures(val flags: Int, val status: FeatureScanStatus)

fun archiveFeatures(
  input: ApkBuildInput<*>,
  declaredFlags: Int,
  usage: KotlinComposeUsage,
  splitReadFailed: Boolean,
  agp: AgpVersionRead,
  checkCancelled: () -> Unit
): ArchiveFeatures {
  var features = declaredFlags
  var complete = !splitReadFailed && UsageFailure.READ !in usage.failures && agp.complete
  if (usage.kotlinDetected) features = features or Features.KOTLIN_USED
  if (agp.version != null) features = features or Features.AGP
  checkCancelled()
  runCatching {
    if (input.find(XPOSED_ENTRY) != null) features = features or Features.XPOSED_MODULE
  }.getOrElseRecoverable { e ->
    complete = false
  }
  if (usage.composeDetected) features = features or Features.JETPACK_COMPOSE
  checkCancelled()
  val status = when {
    !complete -> FeatureScanStatus.RETRY
    UsageFailure.BUDGET in usage.failures -> FeatureScanStatus.BUDGET_EXHAUSTED
    else -> FeatureScanStatus.COMPLETE
  }
  return ArchiveFeatures(features, status)
}

/** Feed the base first, followed by eligible splits. No archive is retained between calls. */
class BuildFeatureScan(
  private val previous: Int,
  private val hasSplits: Boolean,
  private val includeR8: Boolean,
  loadHints: () -> KotlinVersionInferenceHints?,
  private val checkCancelled: () -> Unit
) {
  val scan = previous and CURRENT_FEATURE_SCAN == 0
  val versions = PackageBuildVersions(loadHints, checkCancelled)
  private val markers = linkedSetOf<String>()
  val r8: Set<String> get() = markers
  var usage = KotlinComposeUsage()
    private set

  fun <E : Any> read(input: ApkBuildInput<E>) {
    // A later split may prove usage for a version found in an earlier member.
    val inspectSet = scan && hasSplits
    if (scan) usage = KotlinComposeEvidenceReader.readUsage(input, usage, checkCancelled)
    if (inspectSet || usage.kotlinDetected || previous and Features.KOTLIN_USED != 0) {
      if (includeR8) {
        versions.readKotlin(input, onR8Dex = { dex -> markers.addAll(R8BuildMetadataDetector.detect(dex, checkCancelled = checkCancelled)) })
      } else {
        versions.readKotlin(input)
      }
    } else if (includeR8) {
      runCatching { markers.addAll(R8BuildMetadataDetector.detect(input, checkCancelled = checkCancelled)) }.getOrElseRecoverable { Unit }
    }
    if (inspectSet || usage.composeDetected || previous and Features.JETPACK_COMPOSE != 0) {
      versions.readCompose(input)
    }
  }
}
