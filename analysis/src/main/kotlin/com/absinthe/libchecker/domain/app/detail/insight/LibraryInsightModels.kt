package com.absinthe.libchecker.domain.app.detail.insight

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class LibraryInsightCatalog(
  @SerialName("schema_version") val schemaVersion: Int,
  @SerialName("entries") val baseEntries: List<Entry>,
  @SerialName("entries_v3") val v3Entries: List<Entry> = emptyList()
) {
  // Older clients only read entries. Validate and resolve both groups together.
  @Transient
  val entries: List<Entry> = if (v3Entries.isEmpty()) baseEntries else baseEntries + v3Entries

  @Serializable
  data class Entry(
    @SerialName("sdk_id") val sdkId: String,
    @SerialName("library_uuids") val libraryUuids: List<String>,
    val definition: String,
    @SerialName("native_library_names") val nativeLibraryNames: List<String> = emptyList()
  )
}

@Serializable
data class LibraryInsightDefinition(
  @SerialName("schema_version") val schemaVersion: Int,
  @SerialName("sdk_id") val sdkId: String,
  @SerialName("target_uuids") val targetUuids: List<String>,
  val probes: List<Probe>,
  val lookups: List<Lookup> = emptyList(),
  val presentation: Presentation,
  @SerialName("native_library_names") val nativeLibraryNames: List<String> = emptyList()
) {
  @Serializable
  data class Probe(
    val id: String,
    val source: Source,
    val reader: Reader,
    val captures: List<Capture>
  )

  @Serializable
  data class Source(
    val operator: String,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("archive_paths") val archivePaths: List<String>,
    val container: Container? = null
  )

  @Serializable
  data class Container(val format: String, val entry: String)

  @Serializable
  data class Layout(val offset: Int, val checks: List<Check>)

  @Serializable
  data class Check(val left: String, val op: String, val right: String)

  @Serializable
  data class Reader(
    val operator: String,
    @SerialName("max_bytes_per_file") val maxBytesPerFile: Long,
    @SerialName("max_total_bytes") val maxTotalBytes: Long,
    val layouts: List<Layout> = emptyList()
  )

  @Serializable
  data class Capture(
    val output: String,
    val type: String,
    val prefix: String? = null,
    @SerialName("max_results") val maxResults: Int,
    val formats: List<String> = emptyList()
  )

  @Serializable
  data class Lookup(
    val input: String,
    @SerialName("path_template") val pathTemplate: String = "",
    @SerialName("expected_field") val expectedField: String? = null,
    @SerialName("items_field") val itemsField: String? = null,
    @SerialName("max_requests") val maxRequests: Int,
    @SerialName("max_items") val maxItems: Int,
    val outputs: List<Output>,
    @SerialName("index_path") val indexPath: String? = null,
    @SerialName("entries_field") val entriesField: String? = null
  )

  @Serializable
  data class Output(
    val output: String,
    val field: String
  )

  @Serializable
  data class Presentation(
    val summary: List<Field>,
    val details: List<Field> = emptyList()
  )

  @Serializable
  data class Field(
    val label: Map<String, String>,
    val source: String,
    @SerialName("max_values") val maxValues: Int,
    @SerialName("require_unique") val requireUnique: Boolean = false
  )
}

sealed interface RemoteDocumentResult<out T> {
  data class Success<T>(val value: T) : RemoteDocumentResult<T>
  data object NotFound : RemoteDocumentResult<Nothing>
  data object Failure : RemoteDocumentResult<Nothing>
}

data class LibraryInsightProbeResult(
  val evidenceFound: Boolean,
  val values: Map<String, List<String>>
)

data class LibraryInsightField(
  val label: String,
  val values: List<String>,
  val totalCount: Int
)

data class LibraryInsightContent(
  val sdkId: String,
  val summary: List<LibraryInsightField>,
  val details: List<LibraryInsightField>
)

sealed interface LibraryInsightResult {
  data object NotSupported : LibraryInsightResult
  data object Unavailable : LibraryInsightResult
  data class Content(val content: LibraryInsightContent) : LibraryInsightResult
}
