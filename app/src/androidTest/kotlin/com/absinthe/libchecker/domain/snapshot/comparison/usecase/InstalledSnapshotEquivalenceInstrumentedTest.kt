package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.data.snapshot.AndroidSnapshotItemFactory
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SNAPSHOT_COMPONENT_FLAGS
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.readSnapshotFields
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.toPackageSnapshot
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.extensions.maybeResourceId
import com.absinthe.libchecker.utils.toJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class InstalledSnapshotEquivalenceInstrumentedTest {
  @Test
  fun failedActivitiesAreRetriedAndSuccessfulEmptyActivitiesCanBeCached() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val inventory = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
      override fun getApplicationMap(forceUpdate: Boolean) = mapOf(info.packageName to info)
    }
    var reads = 0
    val factory = AndroidSnapshotItemFactory {
      if (++reads == 1) throw android.os.TransactionTooLargeException()
      emptyList()
    }
    val compare = CompareSnapshotWithInstalledAppsUseCase(context.packageManager, inventory, factory, CompareSnapshotItemsUseCase(), GlobalContext.get().get()) {
      snapshotResourceConfiguration(context.resources.configuration)
    }
    val plan = compare.prepare(emptyMap(), emptyList())
    val first = checkNotNull(compare(1, plan, emptyList(), emptyList()) {})
    assertEquals(1, first.rows.size)
    assertTrue(first.pending.isEmpty())
    val retry = checkNotNull(compare(1, plan, emptyList(), first.pending) {})
    assertEquals(1, retry.pending.size)
    assertEquals(retry.rows, compare(1, plan, emptyList(), retry.pending) {}?.rows)
    assertEquals(2, reads)
  }

  @Test
  fun allInstalledRowsMatchSeparateFrameworkAndZipReads() = runBlocking {
    val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
    val installed = GlobalContext.get().get<InstalledAppRepository>()
    val currentMap = installed.getApplicationMap(true)
    val packages = currentMap.values
    val factory = AndroidSnapshotItemFactory()
    val compare = CompareSnapshotItemsUseCase()
    val repository = GlobalContext.get().get<SnapshotRepository>()
    val timestamp = GlobalContext.get().get<SnapshotSelection>().getCurrentTimestamp()
    val baseline = repository.getSnapshots(timestamp).associateBy { it.packageName }.toMutableMap()
    val seedBaseline = baseline.isEmpty()
    val tracking = repository.getTrackItems()
    val tracked = tracking.mapTo(mutableSetOf()) { it.packageName }
    val expectedChanges = mutableMapOf<String, SnapshotDiffItem>()
    assertTrue(packages.isNotEmpty())
    for (info in packages) {
      val archived = info.isArchivedPackage()
      val activities = if (archived) {
        PackageUtils.getComponentStringList(info, ACTIVITY, false)
      } else {
        PackageUtils.getComponentStringList(info.packageName, ACTIVITY, false)
      }
      val components = if (archived) info else PackageUtils.getPackageInfo(info.packageName, SNAPSHOT_COMPONENT_FLAGS)
      val stats = DexStatsCollector.collect(info)
      val abi = NativeLibraryAnalyzer.getAbi(info)
      val expected = info.toPackageSnapshot(0, info.getAppName(pm).toString(), info.readSnapshotFields(components, activities, abi)).copy(
        abi = abi.toShort(),
        nativeLibs = NativeLibraryAnalyzer.getNativeDirLibs(info, abi).toJson().orEmpty(),
        activities = activities.toJson().orEmpty(),
        services = PackageUtils.getComponentStringList(components, SERVICE, false).toJson().orEmpty(),
        providers = PackageUtils.getComponentStringList(components, PROVIDER, false).toJson().orEmpty(),
        receivers = PackageUtils.getComponentStringList(components, RECEIVER, false).toJson().orEmpty(),
        permissions = components.getPermissionsList().toJson().orEmpty(),
        metadata = referenceMetadata(pm, components).toJson().orEmpty(),
        dexInfo = stats.entries.toJson().orEmpty(),
        resourceInfo = stats.resourceEntries.toJson().orEmpty(),
        resourcesSize = stats.resourcesSize,
        dexStatsAvailable = stats.isDexComplete,
        resourceStatsAvailable = stats.isResourceComplete
      )
      if (seedBaseline && info.packageName == InstrumentationRegistry.getInstrumentation().targetContext.packageName) {
        baseline[info.packageName] = expected.copy(versionCode = expected.versionCode - 1)
        val removedName = currentMap.keys.generateRemovedName()
        baseline[removedName] = expected.copy(packageName = removedName)
      }
      val read = factory.create(pm, info)
      assertEquals(info.packageName, expected, read.item)
      val previous = baseline[info.packageName]
      val difference = compare(previous, expected, tracked)
      assertEquals(info.packageName, difference, compare.compareInstalled(previous, read, tracked))
      if (previous == null || previous.versionCode != expected.versionCode || previous.isArchived != expected.isArchived ||
        previous.lastUpdatedTime != expected.lastUpdatedTime || previous.packageSize != expected.packageSize || info.packageName in tracked
      ) {
        expectedChanges[info.packageName] = checkNotNull(difference)
      }
      assertEquals(info.packageName, compare(expected, expected, tracked), compare.compareInstalled(expected, read, tracked))
    }
    assertTrue(baseline.isNotEmpty())
    val expectedRows = buildList {
      baseline.values.filter { it.packageName !in currentMap }.forEach { add(checkNotNull(compare(it, null, tracked))) }
      currentMap.keys.filterNot(baseline::containsKey).mapNotNullTo(this, expectedChanges::get)
      baseline.keys.mapNotNullTo(this, expectedChanges::get)
    }
    val frozenInventory = object : InstalledAppRepository by installed {
      override fun getApplicationMap(forceUpdate: Boolean) = currentMap
    }
    val live = CompareSnapshotWithInstalledAppsUseCase(pm, frozenInventory, factory, compare, GlobalContext.get().get()) {
      snapshotResourceConfiguration(InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration)
    }
    val plan = live.prepare(baseline.mapValues { it.value.comparisonKey() }, tracking)
    val previousRows = plan.baseline.keys.map(baseline::getValue)
    val uncached = checkNotNull(live(timestamp, plan, previousRows, emptyList()) {})
    val reused = checkNotNull(live(timestamp, plan, previousRows, uncached.pending) {})
    assertTrue("Uncached rows or order changed", expectedRows == uncached.rows)
    assertTrue("Reused rows or order changed", expectedRows == reused.rows)
    InstrumentationRegistry.getInstrumentation().sendStatus(
      0,
      android.os.Bundle().apply { putString("stream", "Snapshot parity: ${packages.size} packages, ${expectedRows.size} ordered rows, ${uncached.pending.size} cache writes\n") }
    )
  }

  private fun Set<String>.generateRemovedName(): String = generateSequence("com.example.snapshot.removed") { "$it.removed" }.first { it !in this }

  private fun referenceMetadata(pm: PackageManager, info: PackageInfo): List<LibStringItem> {
    val app = info.applicationInfo ?: return emptyList()
    val metadata = app.metaData ?: return emptyList()
    val resources by lazy { pm.getResourcesForApplication(app) }
    return metadata.keySet().map { key ->
      @Suppress("DEPRECATION")
      var value = metadata.get(key).toString()
      var id = 0L
      if (value.maybeResourceId()) {
        id = value.toLong()
        runCatching { value = resources.getResourceName(id.toInt()) }
      }
      LibStringItem(key, id, value)
    }
  }
}

internal fun SnapshotItem.comparisonKey() = SnapshotComparisonKey(id?.toLong() ?: 0, packageName, versionCode, lastUpdatedTime, isArchived, packageSize)
