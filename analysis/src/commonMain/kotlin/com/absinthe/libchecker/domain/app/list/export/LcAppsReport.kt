package com.absinthe.libchecker.domain.app.list.export

import kotlinx.serialization.Serializable

@Serializable
data class ExportReport(
  val locale: String,
  val terminalSystem: TerminalSystemExport,
  val analysisProfile: AnalysisProfileExport,
  val durationMs: Long,
  val fileName: String,
  val fileSizeBytes: Long,
  val analyzedAt: String,
  val apkInfo: ApkInfoExport
)

@Serializable
data class ApkInfoExport(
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

@Serializable
data class IconEntry(
  val path: String,
  val size: Long,
  val mimeType: String = "image/png",
  val dataUri: String = ""
)

@Serializable
data class NativeLibraryExport(
  val abi: String,
  val name: String,
  val path: String,
  val size: Long,
  val sdk: SdkRuleExport?
)

@Serializable
data class ComponentsExport(
  val activities: List<ComponentExport>,
  val services: List<ComponentExport>,
  val receivers: List<ComponentExport>,
  val providers: List<ComponentExport>
)

@Serializable
data class ComponentExport(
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

@Serializable
data class MetaDataExport(
  val application: List<MetaDataItemExport>,
  val components: List<MetaDataItemExport>
)

@Serializable
data class MetaDataItemExport(
  val name: String,
  val value: String?,
  val resourceId: Int?,
  val hasResourceReference: Boolean,
  val resolvedFromResource: Boolean
)

@Serializable
data class BuildFeaturesExport(
  val kotlinDetected: Boolean,
  val kotlinVersion: String?,
  val gradleVersion: String?,
  val composeDetected: Boolean,
  val composeVersion: String?,
  val agpVersion: String?,
  val appMetadataVersion: String?
)

@Serializable
data class SignaturesExport(
  val schemes: List<String>,
  val certificates: List<CertificateExport>
)

@Serializable
data class CertificateExport(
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

@Serializable
data class IntegerValueExport(
  val decimal: String,
  val hex: String
)

@Serializable
data class ValidityExport(
  val notBefore: String,
  val notAfter: String
)

@Serializable
data class PublicKeyExport(
  val format: String?,
  val algorithm: String?,
  val algorithmOid: String?,
  val exponent: IntegerValueExport?,
  val modulusSizeBits: Int?,
  val modulusHex: String?,
  val y: String?,
  val type: String?
)

@Serializable
data class SignatureAlgorithmExport(
  val name: String?,
  val oid: String?
)

@Serializable
data class FingerprintsExport(
  val md5: String,
  val sha1: String,
  val sha256: String
)

@Serializable
data class SdkSummaryExport(
  val native: List<SdkSummaryItemExport>,
  val components: List<SdkSummaryItemExport>
)

@Serializable
data class SdkSummaryItemExport(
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

@Serializable
data class SdkRuleExport(
  val label: String,
  val iconName: String,
  val iconUrl: String,
  val singleColorIcon: Boolean,
  val matchSource: String,
  val regexName: String?,
  val ruleDetail: String?,
  val type: Int
)

@Serializable
data class AnalysisProfileExport(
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

@Serializable
data class RuntimeProfileExport(
  val worker: Boolean,
  val decompressionStream: Boolean,
  val system: TerminalSystemExport
)

@Serializable
data class StatsExport(
  val components: Int
)

@Serializable
data class TerminalSystemExport(
  val name: String,
  val version: String,
  val sdkInt: Int,
  val manufacturer: String,
  val model: String
)

fun installedAppProfile(components: ComponentsExport, system: TerminalSystemExport): AnalysisProfileExport {
  return AnalysisProfileExport(
    id = "libchecker-installed-app-exporter",
    capabilities = listOf(
      "package-manager",
      "manifest",
      "native-libraries",
      "apk-signatures",
      "installed-app-icons"
    ),
    ruleCount = 0,
    iconCount = 0,
    uniqueSdkCount = 0,
    sdkMarkerCount = 0,
    nativeSdkMarkerCount = 0,
    componentSdkMarkerCount = 0,
    runtime = RuntimeProfileExport(
      worker = false,
      decompressionStream = false,
      system = system
    ),
    stats = StatsExport(
      components = components.activities.size + components.services.size + components.receivers.size + components.providers.size
    )
  )
}
