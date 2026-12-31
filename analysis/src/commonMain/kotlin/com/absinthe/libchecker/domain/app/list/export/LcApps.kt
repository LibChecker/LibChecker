package com.absinthe.libchecker.domain.app.list.export

import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.encodeToBufferedSink
import okio.BufferedSink

/** Wire conventions shared by .lcapps producers. The platform owns ZIP entries and PNG bytes. */
object LcApps {
  const val REPORT_PATH = "apps.json"

  // The installed-app format includes icon defaults, but omits unavailable evidence.
  private val json = Json {
    encodeDefaults = true
    explicitNulls = false
  }

  fun fileName(localTimestamp: String): String = "LibChecker-$localTimestamp.lcapps"

  fun timestamp(epochMillis: Long): String {
    val iso = Instant.fromEpochMilliseconds(epochMillis).toString()
    // Instant omits a zero fraction. This protocol always writes three decimal places.
    return if (epochMillis % 1000L == 0L) iso.dropLast(1) + ".000Z" else iso
  }

  /** Invoke the callback serially in input order. The caller flushes and closes the sink. */
  @OptIn(ExperimentalSerializationApi::class)
  suspend fun writeReports(sink: BufferedSink, produce: suspend ((ExportReport) -> Unit) -> Unit) {
    sink.writeByte('['.code)
    var first = true
    produce { report ->
      if (!first) sink.writeByte(','.code)
      first = false
      json.encodeToBufferedSink(ExportReport.serializer(), report, sink)
    }
    sink.writeByte(']'.code)
  }

  /** Allocate paths per archive, including collisions introduced by sanitizing the name. */
  class IconPaths {
    private val used = mutableSetOf<String>()
    private val unsafe = Regex("[^A-Za-z0-9._-]")

    fun next(packageName: String, index: Int): String {
      val name = packageName.replace(unsafe, "_").ifBlank { "app_$index" }
      var path = "icons/$name.png"
      var suffix = 1
      while (!used.add(path)) {
        path = "icons/$name-$suffix.png"
        suffix++
      }
      return path
    }
  }
}
