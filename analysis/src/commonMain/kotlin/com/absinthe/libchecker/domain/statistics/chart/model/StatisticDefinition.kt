package com.absinthe.libchecker.domain.statistics.chart.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val STATISTIC_SCHEMA_VERSION = 1

@Serializable
data class StatisticBundle(
  val schemaVersion: Int,
  val definitions: List<StatisticDefinition>
)

@Serializable
data class StatisticDefinition(
  val id: String,
  val revision: Int,
  val source: StatisticSource,
  val title: StatisticTitleSpec,
  val icon: StatisticIconSpec,
  val calculation: StatisticCalculationSpec,
  val details: StatisticDetailsSpec? = null,
  val availability: StatisticAvailability = StatisticAvailability.ALWAYS,
  val requiresFeatureInitialization: Boolean = false,
  val controls: List<StatisticControl> = emptyList(),
  val dashboard: StatisticDashboard = StatisticDashboard.NONE,
  val fingerprint: StatisticFingerprint = StatisticFingerprint.STANDARD
) {
  fun hasControl(control: StatisticControl): Boolean = control in controls
}

@Serializable
data class StatisticTitleSpec(
  val resource: StatisticTitleResource? = null,
  val translations: Map<String, String> = emptyMap()
)

@Serializable
data class StatisticDetailsSpec(
  val description: StatisticTitleSpec,
  val referenceUrl: String
)

@Serializable
data class StatisticIconSpec(
  val drawable: StatisticDrawableIcon? = null,
  val asset: String? = null,
  val renderMode: StatisticIconRenderMode = StatisticIconRenderMode.MONOCHROME,
  val tintRole: StatisticIconTintRole = StatisticIconTintRole.ON_SURFACE,
  @kotlinx.serialization.Transient val localPath: String? = null
)

@Serializable
data class StatisticCalculationSpec(
  val kind: StatisticCalculationKind,
  val nativeOperator: StatisticNativeOperator? = null,
  val predicate: StatisticPredicateSpec? = null,
  val facets: StatisticFacetsSpec? = null
)

@Serializable
data class StatisticPredicateSpec(
  val matchedTitle: StatisticTitleSpec,
  val unmatchedTitle: StatisticTitleSpec,
  val evidence: StatisticEvidence? = null,
  val operator: StatisticComparisonOperator? = null,
  val value: StatisticPredicateValue? = null,
  val condition: StatisticConditionSpec? = null
)

@Serializable
data class StatisticFacetsSpec(
  val matchedTitle: StatisticTitleSpec,
  val unmatchedTitle: StatisticTitleSpec,
  val items: List<StatisticFacetSpec>
)

@Serializable
data class StatisticFacetSpec(
  val id: String,
  val title: StatisticTitleSpec,
  val shortTitle: StatisticTitleSpec? = null,
  val condition: StatisticConditionSpec
) {
  val summaryTitle: StatisticTitleSpec get() = shortTitle ?: title
}

@Serializable
data class StatisticConditionSpec(
  val evidence: StatisticEvidence? = null,
  val operator: StatisticComparisonOperator? = null,
  val value: StatisticPredicateValue? = null,
  val all: List<StatisticConditionSpec>? = null,
  val any: List<StatisticConditionSpec>? = null,
  val not: StatisticConditionSpec? = null
)

@Serializable
data class StatisticPredicateValue(
  val integer: Long? = null,
  val boolean: Boolean? = null,
  val string: String? = null,
  val strings: List<String>? = null,
  val dexClasses: List<StatisticDexClassQuery>? = null,
  val manifestAttribute: StatisticManifestAttributeQuery? = null
)

@Serializable
data class StatisticManifestAttributeQuery(
  val element: StatisticManifestElement,
  val name: String,
  val boolean: Boolean
)

@Serializable
data class StatisticDexClassQuery(
  val name: StatisticStringPattern? = null,
  val stringConstants: List<String> = emptyList(),
  val methodReferences: List<StatisticDexMethodReference> = emptyList()
)

@Serializable
data class StatisticStringPattern(
  val operator: StatisticStringOperator,
  val value: String
)

@Serializable
data class StatisticDexMethodReference(
  val definingClass: String,
  val name: String,
  val parameterTypes: List<String>? = null
)

@Serializable
enum class StatisticSource {
  @SerialName("builtin")
  BUILTIN,

  @SerialName("official")
  OFFICIAL,

  @SerialName("custom")
  CUSTOM
}

@Serializable
enum class StatisticTitleResource {
  @SerialName("abi")
  ABI,

  @SerialName("kotlin")
  KOTLIN,

  @SerialName("target_sdk")
  TARGET_SDK,

  @SerialName("min_sdk")
  MIN_SDK,

  @SerialName("compile_sdk")
  COMPILE_SDK,

  @SerialName("jetpack_compose")
  JETPACK_COMPOSE,

  @SerialName("android_distribution")
  ANDROID_DISTRIBUTION,

  @SerialName("app_bundle")
  APP_BUNDLE,

  @SerialName("page_size_16kb")
  PAGE_SIZE_16_KB
}

@Serializable
enum class StatisticIconRenderMode {
  @SerialName("monochrome")
  MONOCHROME,

  @SerialName("original")
  ORIGINAL
}

@Serializable
enum class StatisticDrawableIcon {
  @SerialName("abi")
  ABI,

  @SerialName("kotlin")
  KOTLIN,

  @SerialName("target_sdk")
  TARGET_SDK,

  @SerialName("min_sdk")
  MIN_SDK,

  @SerialName("compile_sdk")
  COMPILE_SDK,

  @SerialName("jetpack_compose")
  JETPACK_COMPOSE,

  @SerialName("android_distribution")
  ANDROID_DISTRIBUTION,

  @SerialName("app_bundle")
  APP_BUNDLE,

  @SerialName("page_size_16kb")
  PAGE_SIZE_16_KB
}

@Serializable
enum class StatisticIconTintRole {
  @SerialName("on_surface")
  ON_SURFACE,

  @SerialName("on_surface_variant")
  ON_SURFACE_VARIANT,

  @SerialName("primary")
  PRIMARY,

  @SerialName("secondary")
  SECONDARY,

  @SerialName("tertiary")
  TERTIARY
}

@Serializable
enum class StatisticCalculationKind {
  @SerialName("native")
  NATIVE,

  @SerialName("predicate")
  PREDICATE,

  @SerialName("facets")
  FACETS
}

@Serializable
enum class StatisticEvidence {
  @SerialName("target_sdk")
  TARGET_SDK,

  @SerialName("native_library")
  NATIVE_LIBRARY,

  @SerialName("dex_class")
  DEX_CLASS,

  @SerialName("archive_entry")
  ARCHIVE_ENTRY,

  @SerialName("requested_permission")
  REQUESTED_PERMISSION,

  @SerialName("application_icon_trait")
  APPLICATION_ICON_TRAIT,

  @SerialName("manifest_receiver_action")
  MANIFEST_RECEIVER_ACTION,

  @SerialName("manifest_attribute")
  MANIFEST_ATTRIBUTE
}

@Serializable
enum class StatisticManifestElement {
  @SerialName("application")
  APPLICATION
}

@Serializable
enum class StatisticComparisonOperator {
  @SerialName("equal")
  EQUAL,

  @SerialName("greater_than_or_equal")
  GREATER_THAN_OR_EQUAL,

  @SerialName("less_than_or_equal")
  LESS_THAN_OR_EQUAL,

  @SerialName("contains")
  CONTAINS,

  @SerialName("contains_any")
  CONTAINS_ANY
}

@Serializable
enum class StatisticStringOperator {
  @SerialName("equal")
  EQUAL,

  @SerialName("starts_with")
  STARTS_WITH
}

@Serializable
enum class StatisticNativeOperator {
  @SerialName("abi")
  ABI,

  @SerialName("kotlin")
  KOTLIN,

  @SerialName("target_sdk")
  TARGET_SDK,

  @SerialName("min_sdk")
  MIN_SDK,

  @SerialName("compile_sdk")
  COMPILE_SDK,

  @SerialName("jetpack_compose")
  JETPACK_COMPOSE,

  @SerialName("android_distribution")
  ANDROID_DISTRIBUTION,

  @SerialName("app_bundle")
  APP_BUNDLE,

  @SerialName("page_size_16kb")
  PAGE_SIZE_16_KB
}

@Serializable
enum class StatisticAvailability {
  @SerialName("always")
  ALWAYS,

  @SerialName("page_size_16kb")
  PAGE_SIZE_16_KB
}

@Serializable
enum class StatisticControl {
  @SerialName("detailed_abi")
  DETAILED_ABI
}

@Serializable
enum class StatisticDashboard {
  @SerialName("none")
  NONE,

  @SerialName("android_distribution")
  ANDROID_DISTRIBUTION
}

@Serializable
enum class StatisticFingerprint {
  @SerialName("standard")
  STANDARD,

  @SerialName("features")
  FEATURES,

  @SerialName("artifact")
  ARTIFACT
}
