package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.api.InFlight
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

class OfficialStatisticCatalogDataSource(
  private val remoteSource: OfficialStatisticRemoteSource,
  private val bundleStore: OfficialStatisticBundleStore,
  private val appVersionCode: Long
) : RemoteStatisticCatalogDataSource {

  private val refresh = InFlight<Unit, List<StatisticDefinition>?>()

  override suspend fun getCachedStatistics(): List<StatisticDefinition> = withContext(Dispatchers.IO) {
    bundleStore.loadCachedStatistics()
  }

  override suspend fun refreshStatistics(): List<StatisticDefinition>? = withContext(Dispatchers.IO) {
    refresh.get(Unit) {
      runCatching {
        val manifest = remoteSource.getManifest()
        OfficialStatisticBundleStore.validateManifest(manifest)
        if (manifest.minimumAppVersionCode > appVersionCode || manifest.bundleVersion < bundleStore.currentVersion) {
          return@runCatching bundleStore.loadCachedStatistics()
        }
        bundleStore.readCurrent(manifest.bundleSha256)?.let {
          bundleStore.recordVersion(manifest)
          return@runCatching it
        }
        val destination = bundleStore.downloadFile
        try {
          remoteSource.downloadBundle(destination, manifest)
          bundleStore.install(manifest, destination)
        } finally {
          destination.delete()
        }
      }.getOrElseRecoverable { error ->
        Timber.w(error, "Unable to refresh official chart rules")
        null
      }
    }
  }
}
