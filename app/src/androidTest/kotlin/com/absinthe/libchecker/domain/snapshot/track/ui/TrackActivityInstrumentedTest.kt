package com.absinthe.libchecker.domain.snapshot.track.ui

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotTrackChangeRepository
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.track.presentation.TrackViewModel
import com.absinthe.libchecker.domain.snapshot.track.presentation.TrackWorkflow
import com.absinthe.libchecker.domain.snapshot.track.ui.adapter.TrackAdapter
import com.absinthe.libchecker.view.app.DotLoadingView
import com.absinthe.libchecker.view.app.EmptyListView
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class TrackActivityInstrumentedTest {

  @Test
  fun retainedSearchReflectsReplacementTrackedPackages() = runBlocking {
    val koin = GlobalContext.get()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val changes = GlobalSnapshotTrackChangeRepository()
    var tracked = emptyList<TrackItem>()
    val snapshots = object : SnapshotRepository by koin.get<SnapshotRepository>() {
      override suspend fun getTrackItems() = tracked
    }
    val store = ViewModelStore()
    try {
      withTimeout(30_000) {
        val model = withContext(Dispatchers.Main) {
          TrackViewModel(TrackWorkflow(context.packageManager, koin.get(), snapshots, changes)).also {
            store.put("track", it)
            it.loadTrackList()
          }
        }
        val name = model.uiState.first { it.items.isNotEmpty() }.items.first().packageName
        withContext(Dispatchers.Main) { model.setQuery(name) }
        val filtered = model.uiState.value.items.map { it.packageName }
        tracked = listOf(TrackItem(name))
        changes.markChanged()
        val updated = model.uiState.first { state -> state.items.any { it.packageName == name && it.switchState } }
        assertEquals(filtered, updated.items.map { it.packageName })
        tracked = emptyList()
        changes.markChanged()
        model.uiState.first { state -> state.items.none { it.switchState } }
        Unit
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun stateHolderIsDisabledBeforeInitialListRowsAreInserted() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val intent = Intent(instrumentation.targetContext, TrackActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val monitor = instrumentation.addMonitor(TrackActivity::class.java.name, null, false)
    instrumentation.targetContext.startActivity(intent)
    val activity = instrumentation.waitForMonitorWithTimeout(monitor, 2_000L) as TrackActivity

    val commitObserved = AtomicBoolean(false)
    val stateHolderEnabledAtInsert = AtomicBoolean(true)
    var adapter: TrackAdapter? = null
    var observer: RecyclerView.AdapterDataObserver? = null

    try {
      instrumentation.runOnMainSync {
        val trackAdapter = activity.findViewById<RecyclerView>(android.R.id.list).adapter as TrackAdapter
        adapter = trackAdapter
        assertTrue("The initial adapter state is not loading", trackAdapter.stateView is DotLoadingView)
        assertTrue("The initial state holder is not enabled", trackAdapter.isStateViewEnable)
        val commitObserver = object : RecyclerView.AdapterDataObserver() {
          override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            if (itemCount <= 0 || trackAdapter.data.isEmpty()) return
            stateHolderEnabledAtInsert.set(trackAdapter.isStateViewEnable)
            commitObserved.set(true)
          }
        }
        observer = commitObserver
        trackAdapter.registerAdapterDataObserver(commitObserver)
      }

      val deadline = SystemClock.uptimeMillis() + 10_000L
      while (!commitObserved.get() && SystemClock.uptimeMillis() < deadline) {
        SystemClock.sleep(16L)
      }
    } finally {
      instrumentation.runOnMainSync {
        val trackAdapter = adapter
        val commitObserver = observer
        if (trackAdapter != null && commitObserver != null) {
          trackAdapter.unregisterAdapterDataObserver(commitObserver)
        }
        activity.finish()
      }
      instrumentation.removeMonitor(monitor)
    }

    assertTrue("The initial track list was never committed", commitObserved.get())
    assertFalse("The loading holder was still enabled while list rows were inserted", stateHolderEnabledAtInsert.get())
  }

  @Test
  fun emptyHolderIsDisabledBeforeFilteredRowsAreRestored() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val intent = Intent(instrumentation.targetContext, TrackActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val monitor = instrumentation.addMonitor(TrackActivity::class.java.name, null, false)
    instrumentation.targetContext.startActivity(intent)
    val activity = instrumentation.waitForMonitorWithTimeout(monitor, 2_000L) as TrackActivity

    val rowsRestored = AtomicBoolean(false)
    val stateHolderEnabledAtInsert = AtomicBoolean(true)
    var adapter: TrackAdapter? = null
    var observer: RecyclerView.AdapterDataObserver? = null

    try {
      assertTrue(
        "The initial track list did not load",
        waitUntil(instrumentation) {
          val trackAdapter = activity.findViewById<RecyclerView>(android.R.id.list).adapter as TrackAdapter
          adapter = trackAdapter
          trackAdapter.data.isNotEmpty()
        }
      )

      instrumentation.runOnMainSync {
        activity.onQueryTextChange("__codex_no_track_item_should_match_8f31c__")
      }
      assertTrue(
        "Filtering did not show the empty holder",
        waitUntil(instrumentation) {
          val trackAdapter = checkNotNull(adapter)
          trackAdapter.data.isEmpty() &&
            trackAdapter.stateView is EmptyListView &&
            trackAdapter.isStateViewEnable
        }
      )

      instrumentation.runOnMainSync {
        val trackAdapter = checkNotNull(adapter)
        val restoreObserver = object : RecyclerView.AdapterDataObserver() {
          override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            if (itemCount <= 0 || trackAdapter.data.isEmpty()) return
            stateHolderEnabledAtInsert.set(trackAdapter.isStateViewEnable)
            rowsRestored.set(true)
          }
        }
        observer = restoreObserver
        trackAdapter.registerAdapterDataObserver(restoreObserver)
        activity.onQueryTextChange("")
      }

      val deadline = SystemClock.uptimeMillis() + 10_000L
      while (!rowsRestored.get() && SystemClock.uptimeMillis() < deadline) {
        SystemClock.sleep(16L)
      }
    } finally {
      instrumentation.runOnMainSync {
        val trackAdapter = adapter
        val restoreObserver = observer
        if (trackAdapter != null && restoreObserver != null) {
          trackAdapter.unregisterAdapterDataObserver(restoreObserver)
        }
        activity.finish()
      }
      instrumentation.removeMonitor(monitor)
    }

    assertTrue("The filtered track rows were never restored", rowsRestored.get())
    assertFalse("The empty holder was still enabled while list rows were inserted", stateHolderEnabledAtInsert.get())
  }

  private fun waitUntil(
    instrumentation: android.app.Instrumentation,
    condition: () -> Boolean
  ): Boolean {
    val conditionMet = AtomicBoolean(false)
    val deadline = SystemClock.uptimeMillis() + 10_000L
    while (!conditionMet.get() && SystemClock.uptimeMillis() < deadline) {
      instrumentation.runOnMainSync {
        conditionMet.set(condition())
      }
      if (!conditionMet.get()) {
        SystemClock.sleep(16L)
      }
    }
    return conditionMet.get()
  }
}
