package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import android.net.Uri
import android.os.Looper
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class SnapshotComparisonViewModelInstrumentedTest {
  @Test
  fun resolvesCacheOffMainOnlyForArchives() = runBlocking {
    val koin = GlobalContext.get()
    val workflow = SnapshotComparisonWorkflow(koin.get(), koin.get()) {
      assertFalse(Looper.getMainLooper().isCurrentThread)
      throw CacheRequested()
    }
    val model = SnapshotComparisonViewModel(koin.get(), koin.get(), koin.get(), workflow)
    withContext(Dispatchers.Main) {
      model.selectSnapshot(SnapshotComparisonSide.LEFT, 1L)
      model.selectSnapshot(SnapshotComparisonSide.RIGHT, 2L)
      val action = model.buildCompareAction(48) as SnapshotComparisonViewModel.CompareAction.Ready
      assertEquals(SnapshotComparisonPlan.TimestampRange(1L, 2L), action.plan)

      model.selectArchive(SnapshotComparisonSide.RIGHT, Uri.parse("content://test/app.apk"))
      val failure = runCatching { model.buildCompareAction(48) }.exceptionOrNull()
      assertTrue("Archive preparation must reach the cache resolver on a worker thread: $failure", failure is CacheRequested)
    }
  }

  private class CacheRequested : RuntimeException()
}
