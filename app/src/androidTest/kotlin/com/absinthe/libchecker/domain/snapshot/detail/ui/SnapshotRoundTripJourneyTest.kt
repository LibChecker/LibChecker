package com.absinthe.libchecker.domain.snapshot.detail.ui

import android.content.Context
import android.content.pm.PackageInfo
import android.net.Uri
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.room3.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.os.Parcelables
import androidx.test.platform.app.InstrumentationRegistry
import coil3.BitmapImage
import coil3.result
import com.absinthe.libchecker.awaitActivity
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.FileSnapshotDetailPayloadRepository
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.data.snapshot.findInstalledSnapshotPackage
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BackupSnapshotArchiveToUriUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BuildSnapshotRestorePlanUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotArchiveFromUriUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotArchiveBackupResult
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.list.usecase.DeleteSnapshotTimeStampUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.context.GlobalContext

class SnapshotRoundTripJourneyTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @get:Rule
  val temporary = TemporaryFolder(context.cacheDir)

  @Test
  fun capturedVersionsRemainVisibleAfterExportAndImport() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = database.lcDao()
      val selection = object : SnapshotSelectionRepository {
        override var currentTimestamp = 0L
      }
      val repository = LocalSnapshotRepository(dao)
      val refresh = RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase())
      val baseline = SnapshotCaptureBaseline(File(temporary.root, "baseline"))
      val koin = GlobalContext.get()
      val settings = object : SnapshotSettingsRepository by koin.get<SnapshotSettingsRepository>() {
        override var autoRemoveThreshold = 0
      }
      val selected = SnapshotSelection(selection)
      val capture = CaptureInstalledSnapshotUseCase(
        context.packageManager,
        repository,
        koin.get(),
        koin.get(),
        ::findInstalledSnapshotPackage,
        selected,
        settings,
        refresh,
        baseline
      ) { FileSnapshotCaptureStage(File(temporary.root, "stage")) }
      // Scan the installed APK while controlling only the update metadata.
      val name = context.packageName
      val installedInfo = context.packageManager.getPackageInfo(name, 0)
      for (time in listOf(10L, 20L)) {
        val info = Parcelables.forceParcel(installedInfo, PackageInfo.CREATOR)
        info.versionName = "fixture-$time"
        info.lastUpdateTime = time
        capture(CaptureInstalledSnapshotUseCase.Request(listOf(info), null, emptyMap(), time)) {}
      }
      val duplicate = CaptureInstalledSnapshotUseCase.Request(emptyList(), SnapshotWrites.target(20), emptyMap(), 20)
      assertTrue(runCatching { capture(duplicate) {} }.isFailure)
      assertEquals(listOf(20L, 10L), dao.getTimeStamps().map { it.timestamp })
      suspend fun compare() = requireNotNull(
        CompareSnapshotItemsUseCase()(repository.getSnapshot(10, name), repository.getSnapshot(20, name), emptySet())
      )
      val before = compare()
      assertEquals("fixture-10", before.versionNameDiff.old)
      assertEquals("fixture-20", before.versionNameDiff.new)
      val staleDrop = SnapshotWrites.target(20)
      val archive = SnapshotArchiveUseCase(repository, ProtoSnapshotArchiveCodec(), refresh, baseline, selected) {
        FileSnapshotCaptureStage(File.createTempFile("archive", ".stage", context.cacheDir))
      }
      val uri = FileProvider.getUriForFile(context, "$name.fileprovider", temporary.newFile("history.lcss.gz"))
      val export = BackupSnapshotArchiveToUriUseCase(context.contentResolver, archive)
      val restore = RestoreSnapshotArchiveFromUriUseCase(context.contentResolver, archive)
      assertEquals(SnapshotArchiveBackupResult.Success(2), export(uri))
      repository.retainLatestSnapshots(0)
      assertEquals(emptyMap<Long, Int>(), repository.getSnapshotCountsByTimestamp())
      val planner = BuildSnapshotRestorePlanUseCase(context.contentResolver, temporary.newFolder())
      planner.withStagedBackup(uri) { _, staged ->
        assertEquals(20L, restore(Uri.fromFile(staged.file))?.latestTimeStamp)
      }
      val restored = compare()
      assertEquals(before, restored)
      verifyDetail(context, restored)
      val delete = DeleteSnapshotTimeStampUseCase(repository, selected)
      assertTrue(runCatching { delete(staleDrop) }.isFailure)
      assertEquals(listOf(20L, 10L), dao.getTimeStamps().map { it.timestamp })
      val installed = listOf(installedInfo)
      capture(CaptureInstalledSnapshotUseCase.Request(installed, staleDrop, emptyMap(), 30)) {}
      assertEquals(listOf(30L, 20L, 10L), dao.getTimeStamps().map { it.timestamp })
      capture(CaptureInstalledSnapshotUseCase.Request(installed, SnapshotWrites.target(30), emptyMap(), 40)) {}
      assertEquals(listOf(40L, 20L, 10L), dao.getTimeStamps().map { it.timestamp })
    } finally {
      database.close()
    }
  }

  private suspend fun verifyDetail(context: Context, item: SnapshotDiffItem) {
    val directory = File(context.cacheDir, "snapshot_details")
    val id = FileSnapshotDetailPayloadRepository(directory).save(item)
    try {
      ActivityScenario.launch<SnapshotDetailActivity>(snapshotDetailIntent(context, id)).use { scenario ->
        scenario.awaitActivity("Restored versions and both package icons", 15_000) { activity ->
          val binding = activity.binding
          val text = binding.root.descendants.filterIsInstance<TextView>()
            .filter { it.isShown }.joinToString { it.text }
          if (activity.requirePackageName() != item.packageName || "fixture-10" !in text || "fixture-20" !in text) {
            return@awaitActivity false
          }
          val expanded = binding.snapshotTitle.loadedIcon() ?: return@awaitActivity false
          val collapsed = binding.collapsedToolbarTitle.loadedIcon() ?: return@awaitActivity false
          assertSame("Both headers should share one package raster", expanded, collapsed)
          true
        }
      }
    } finally {
      File(directory, id).delete()
    }
  }

  private fun ViewGroup.loadedIcon() = (children.filterIsInstance<ImageView>().single().result?.image as? BitmapImage)?.bitmap
}
