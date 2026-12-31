package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.api.InFlight
import com.absinthe.libchecker.api.SourceRace
import com.absinthe.libchecker.api.consume
import com.absinthe.libchecker.api.readBytesWithinLimit
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticRemoteManifest
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.download
import java.io.File
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request

interface OfficialStatisticRemoteSource {
  suspend fun getManifest(): StatisticRemoteManifest

  suspend fun downloadBundle(destination: File, manifest: StatisticRemoteManifest)
}

class HttpOfficialStatisticRemoteSource(
  private val client: OkHttpClient,
  private val race: SourceRace,
  private val minimumVersion: () -> Int = { 0 },
  private val roots: () -> List<String>
) : OfficialStatisticRemoteSource {
  private val manifests = InFlight<List<String>, StatisticRemoteManifest>()

  override suspend fun getManifest(): StatisticRemoteManifest {
    val urls = urls("manifest.json")
    return manifests.get(urls) {
      val floor = minimumVersion()
      race.fetch<StatisticRemoteManifest>(urls, version = {
        if (it.minimumAppVersionCode <= BuildConfig.VERSION_CODE) it.bundleVersion else 0
      }) { url ->
        readManifest(url).also { if (it.bundleVersion < floor) throw IOException("Older chart manifest") }
      }
    }
  }

  private suspend fun readManifest(url: String): StatisticRemoteManifest {
    val request = Request.Builder().url(url).header("Cache-Control", "max-age=0").build()
    return client.newCall(request).consume { body ->
      val bytes = body.readBytesWithinLimit(32 * 1024, this) ?: throw IOException("Chart manifest is too large")
      try {
        JsonUtil.json.decodeFromString<StatisticRemoteManifest>(bytes.toString(Charsets.UTF_8))
          .also { OfficialStatisticBundleStore.validateManifest(it) }
      } catch (failure: IllegalArgumentException) {
        throw IOException("Invalid chart manifest", failure)
      } catch (failure: IllegalStateException) {
        throw IOException("Invalid chart manifest", failure)
      }
    }
  }

  override suspend fun downloadBundle(destination: File, manifest: StatisticRemoteManifest) {
    race.download(client, urls("chart.bundle"), destination, manifest.bundleSize, manifest.bundleSha256)
  }

  private fun urls(name: String) = roots().map { ApiUrls.file(it, ApiUrls.CHART_PATH + name) }
}

internal fun File.ensureDirectoryExists(): Boolean = isDirectory || mkdirs()
