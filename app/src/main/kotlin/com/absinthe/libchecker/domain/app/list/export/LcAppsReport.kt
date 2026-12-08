package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.utils.extensions.md5
import com.absinthe.libchecker.utils.extensions.sha1
import com.absinthe.libchecker.utils.extensions.sha256
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
internal data class ExportReport(
  val locale: String,
  val terminalSystem: TerminalSystemExport,
  val analysisProfile: AnalysisProfileExport,
  val durationMs: Long,
  val fileName: String,
  val fileSizeBytes: Long,
  val analyzedAt: String,
  val apkInfo: ApkInfoExport
)

@JsonClass(generateAdapter = true)
internal data class ApkInfoExport(
  val appName: String,
  val packageName: String,
  val versionName: String,
  val versionCode: String,
  val minSdk: String,
  val targetSdk: String,
  val compileSdk: String,
  val icon: IconEntry?,
  val permissions: List<String>,
  val nativeLibraries: List<NativeLibraryExport>,
  val components: ComponentsExport,
  val metaData: MetaDataExport,
  val buildFeatures: BuildFeaturesExport,
  val signatures: SignaturesExport,
  val sdkSummary: SdkSummaryExport
)

@JsonClass(generateAdapter = true)
internal data class IconEntry(
  val path: String,
  val size: Long,
  val mimeType: String = "image/png",
  val dataUri: String = ""
)

@JsonClass(generateAdapter = true)
internal data class NativeLibraryExport(
  val abi: String,
  val name: String,
  val path: String,
  val size: Long,
  val sdk: SdkRuleExport?
)

@JsonClass(generateAdapter = true)
internal data class ComponentsExport(
  val activities: List<ComponentExport>,
  val services: List<ComponentExport>,
  val receivers: List<ComponentExport>,
  val providers: List<ComponentExport>
)

@JsonClass(generateAdapter = true)
internal data class ComponentExport(
  val type: String,
  val section: String,
  val name: String,
  val shortName: String?,
  val exported: Boolean?,
  val enabled: Boolean?,
  val permission: String?,
  val process: String?,
  val authorities: String?,
  val targetActivity: String?,
  val label: String?,
  val labelRef: Long?,
  val actions: List<String>,
  val metaData: List<MetaDataItemExport>,
  val sdk: SdkRuleExport?
)

@JsonClass(generateAdapter = true)
internal data class MetaDataExport(
  val application: List<MetaDataItemExport>,
  val components: List<MetaDataItemExport>
)

@JsonClass(generateAdapter = true)
internal data class MetaDataItemExport(
  val name: String,
  val value: String?,
  val resourceId: Int?,
  val hasResourceReference: Boolean,
  val resolvedFromResource: Boolean
)

@JsonClass(generateAdapter = true)
internal data class BuildFeaturesExport(
  val kotlinDetected: Boolean,
  val kotlinVersion: String?,
  val gradleVersion: String?,
  val composeDetected: Boolean,
  val composeVersion: String?,
  val agpVersion: String?,
  val appMetadataVersion: String?
)

@JsonClass(generateAdapter = true)
internal data class SignaturesExport(
  val schemes: List<String>,
  val certificates: List<CertificateExport>
)

@JsonClass(generateAdapter = true)
internal data class CertificateExport(
  val schemes: List<String>,
  val sourceEntries: List<String>,
  val derLength: Long,
  val version: Int,
  val serialNumber: IntegerValueExport,
  val issuer: String,
  val subject: String,
  val validity: ValidityExport,
  val publicKey: PublicKeyExport,
  val signatureAlgorithm: SignatureAlgorithmExport,
  val fingerprints: FingerprintsExport,
  val charString: String
)

@JsonClass(generateAdapter = true)
internal data class IntegerValueExport(
  val decimal: String,
  val hex: String
)

@JsonClass(generateAdapter = true)
internal data class ValidityExport(
  val notBefore: String,
  val notAfter: String
)

@JsonClass(generateAdapter = true)
internal data class PublicKeyExport(
  val format: String?,
  val algorithm: String?,
  val algorithmOid: String?,
  val exponent: IntegerValueExport?,
  val modulusSizeBits: Int?,
  val modulusHex: String?,
  val y: String?,
  val type: String?
)

@JsonClass(generateAdapter = true)
internal data class SignatureAlgorithmExport(
  val name: String?,
  val oid: String?
)

@JsonClass(generateAdapter = true)
internal data class FingerprintsExport(
  val md5: String,
  val sha1: String,
  val sha256: String
)

@JsonClass(generateAdapter = true)
internal data class SdkSummaryExport(
  val native: List<SdkSummaryItemExport>,
  val components: List<SdkSummaryItemExport>
)

@JsonClass(generateAdapter = true)
internal data class SdkSummaryItemExport(
  val key: String,
  val label: String,
  val iconName: String,
  val iconUrl: String,
  val singleColorIcon: Boolean,
  val ruleDetail: String?,
  val count: Int,
  val detail: String,
  val previewItems: List<String>
)

@JsonClass(generateAdapter = true)
internal data class SdkRuleExport(
  val label: String,
  val iconName: String,
  val iconUrl: String,
  val singleColorIcon: Boolean,
  val matchSource: String,
  val regexName: String?,
  val ruleDetail: String?,
  val type: Int
)

@JsonClass(generateAdapter = true)
internal data class AnalysisProfileExport(
  val id: String,
  val capabilities: List<String>,
  val ruleCount: Int,
  val iconCount: Int,
  val uniqueSdkCount: Int,
  val sdkMarkerCount: Int,
  val nativeSdkMarkerCount: Int,
  val componentSdkMarkerCount: Int,
  val runtime: RuntimeProfileExport,
  val stats: StatsExport
)

@JsonClass(generateAdapter = true)
internal data class RuntimeProfileExport(
  val worker: Boolean,
  val decompressionStream: Boolean,
  val system: TerminalSystemExport
)

@JsonClass(generateAdapter = true)
internal data class StatsExport(
  val components: Int
)

@JsonClass(generateAdapter = true)
internal data class TerminalSystemExport(
  val name: String,
  val version: String,
  val sdkInt: Int,
  val manufacturer: String,
  val model: String
)
