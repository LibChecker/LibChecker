package com.absinthe.libchecker

import android.os.Bundle
import android.os.SystemClock
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.room3.Room
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.findInstalledSnapshotPackage
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

class SnapshotBenchmarkActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val result = TextView(this)
    setContentView(result)
    lifecycleScope.launch {
      val elapsed = withContext(Dispatchers.IO) { capture() }
      result.text = "snapshotMs=$elapsed"
    }
  }

  private suspend fun capture(): Long {
    // Keep retention, selection and incremental capture isolated from the installed app's history.
    val name = "benchmark-${UUID.randomUUID()}"
    val baseline = File(cacheDir, name)
    val database = Room.databaseBuilder(this, LCDatabase::class.java, name).build()
    try {
      val selection = object : SnapshotSelectionRepository {
        override var currentTimestamp = 0L
      }
      val repository = LocalSnapshotRepository(database.lcDao())
      val koin = GlobalContext.get()
      val capture = CaptureInstalledSnapshotUseCase(
        packageManager,
        repository,
        koin.get(),
        koin.get(),
        ::findInstalledSnapshotPackage,
        SnapshotSelection(selection),
        koin.get(),
        RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase()),
        SnapshotCaptureBaseline(baseline)
      ) { FileSnapshotCaptureStage(File(cacheDir, "$name.stage")) }
      val start = SystemClock.elapsedRealtime()
      val apps = koin.get<InstalledAppRepository>().getApplicationList(true)
      val result = capture(CaptureInstalledSnapshotUseCase.Request(apps, null, emptyMap())) {}
      check(result.processedCount > 0 && selection.currentTimestamp == result.timestamp)
      return SystemClock.elapsedRealtime() - start
    } finally {
      database.close()
      deleteDatabase(name)
      baseline.delete()
    }
  }
}
