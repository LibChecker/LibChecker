package com.absinthe.libchecker.domain.statistics.reference.ui

import android.content.Context
import android.os.SystemClock
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceComputationController
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceViewModel
import com.absinthe.libchecker.domain.statistics.reference.ui.adapter.LibReferenceAdapter
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import com.google.android.material.navigation.NavigationBarView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class LibReferenceCommitLifecycleInstrumentedTest {
  @Test
  fun tabChangeSkipsSnapshotWhoseViewWasDestroyed() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity {
        it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_snapshot
      }
      val deadline = SystemClock.uptimeMillis() + 30_000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        SystemClock.sleep(100)
        scenario.onActivity {
          ready = it.supportFragmentManager.findFragmentByTag("f2")?.view != null
        }
      }
      assertTrue("Snapshot page must have a view", ready)
      var failure: Throwable? = null
      scenario.onActivity {
        val fragment = checkNotNull(it.supportFragmentManager.findFragmentByTag("f2"))
        it.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
        assertNull(fragment.view)
        failure = runCatching {
          it.findViewById<ViewPager2>(R.id.viewpager).setCurrentItem(0, false)
        }.exceptionOrNull()
      }
      assertNull("Page visibility must not access a destroyed view: $failure", failure)
    }
  }

  @Test
  fun activeCatalogChangeReplacesRowsWithoutReopeningThePage() = runBlocking {
    val store = ViewModelStore()
    try {
      withTimeout(30_000) {
        withContext(Dispatchers.Main.immediate) {
          val version = MutableStateFlow<Int?>(1)
          val model = with(GlobalContext.get()) {
            val settings = object : RuleSettingsRepository by get<RuleSettingsRepository>() {
              override val activeRuleVersion = version
            }
            LibReferenceViewModel(SavedStateHandle(), get(), get(), get(), settings)
          }
          store.put("references", model)
          model.onReferencePageVisible(hasDisplayedReferences = false)
          val initial = model.uiState.first { it.rows != null }.rows
          version.value = 2
          val refreshed = model.uiState.first { it.rows != null && it.rows !== initial }
          assertNull(refreshed.loading)
        }
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun restoredSearchTracksTheLatestReferencesWithoutAView() = runBlocking {
    val store = ViewModelStore()
    try {
      withTimeout(5_000) {
        withContext(Dispatchers.Main) {
          val saved = SavedStateHandle(mapOf("query" to "alpha"))
          val model = with(GlobalContext.get()) {
            LibReferenceViewModel(saved, get(), get(), get(), get())
          }
          store.put("references", model)
          val controller = checkNotNull(field(model, "libReferenceComputationController"))

          @Suppress("UNCHECKED_CAST")
          val source = field(controller, "_libReference") as MutableStateFlow<LibReferenceComputationController.Result?>
          source.value = result(listOf(reference("alpha"), reference("beta")))
          val restored = model.uiState.first { it.rows != null }
          assertEquals("alpha", checkNotNull(restored.rows).references.single().libName)

          model.onSearchQueryChanged("missing")
          model.onSearchQueryChanged("beta")
          source.value = result(listOf(reference("beta-new"), reference("alpha")))
          val updated = model.uiState.first { it.rows?.references?.singleOrNull()?.libName == "beta-new" }
          assertEquals("beta", checkNotNull(updated.rows).query)
          assertEquals("beta", saved.get<String>("query"))
        }
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun silentScanKeepsSearchableRowsUntilReplacementArrives() = runBlocking {
    val store = ViewModelStore()
    try {
      withTimeout(5_000) {
        withContext(Dispatchers.Main.immediate) {
          val model = with(GlobalContext.get()) {
            LibReferenceViewModel(SavedStateHandle(), get(), get(), get(), get())
          }
          store.put("references", model)
          val controller = checkNotNull(field(model, "libReferenceComputationController"))

          @Suppress("UNCHECKED_CAST")
          val source = field(controller, "_libReference") as MutableStateFlow<LibReferenceComputationController.Result?>

          @Suppress("UNCHECKED_CAST")
          val progress = field(controller, "updateLoadingState") as (LibReferenceLoadingState) -> Unit
          val original = listOf(reference("alpha"), reference("beta"))
          source.value = result(original)
          model.uiState.first { it.rows?.references == original }
          progress(LibReferenceLoadingState.Preparing)
          source.value = null
          model.onSearchQueryChanged("beta")
          val filtered = model.uiState.first { it.rows?.query == "beta" }
          assertEquals(listOf(original.last()), filtered.rows?.references)
          progress(LibReferenceLoadingState.Scanning(50))
          assertTrue(model.uiState.value.rows === filtered.rows)
          model.onSearchQueryChanged("")
          model.uiState.first { it.rows?.references == original }

          var events = 0
          val collector = launch(start = CoroutineStart.UNDISPATCHED) { model.showEasterEgg.collect { events++ } }
          model.onSearchQueryChanged("Easter Egg")
          val replacement = reference("Easter Egg-new")
          source.value = result(listOf(replacement, reference("beta-new")))
          model.uiState.first { it.rows?.references == listOf(replacement) }
          assertNull(model.uiState.value.loading)
          assertEquals(1, events)
          collector.cancel()

          source.value = null
          progress(LibReferenceLoadingState.Failed)
          model.onSearchQueryChanged("")
          assertNull(model.uiState.value.rows)
          assertEquals(LibReferenceLoadingState.Failed, model.uiState.value.loading)
        }
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun pendingLayoutSubmissionDoesNotAccessDestroyedView() {
    val commits = LinkedBlockingQueue<Runnable>()
    lateinit var layoutHost: DeferredLayoutRecyclerView
    lateinit var fragment: LibReferenceFragment
    lateinit var adapter: LibReferenceAdapter
    lateinit var model: LibReferenceViewModel
    val updatedReferences = listOf(reference("new"))
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity {
        it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_classify
        it.supportFragmentManager.executePendingTransactions()
      }
      val deadline = SystemClock.uptimeMillis() + 30_000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        SystemClock.sleep(100)
        scenario.onActivity {
          ready = findReference(it.supportFragmentManager)?.view != null
        }
      }
      scenario.onActivity {
        fragment = checkNotNull(findReference(it.supportFragmentManager))
        model = (field(fragment, "libReferenceViewModel\$delegate") as Lazy<*>).value as LibReferenceViewModel
        val controller = field(model, "libReferenceComputationController")!!
        (field(controller, "computationJob") as? Job)?.cancel()
        adapter = (field(fragment, "refAdapter\$delegate") as Lazy<*>).value as LibReferenceAdapter
        adapter.setList(emptyList())
        adapter.setList(listOf(reference("old")))
        layoutHost = DeferredLayoutRecyclerView(it, commits)
        adapter.onAttachedToRecyclerView(layoutHost)
        @Suppress("UNCHECKED_CAST")
        val references = field(controller, "_libReference") as MutableStateFlow<LibReferenceComputationController.Result?>
        references.value = result(updatedReferences)
      }
      val submissionDeadline = SystemClock.uptimeMillis() + 10_000
      while ((model.uiState.value.rows?.references != updatedReferences || commits.isEmpty()) &&
        SystemClock.uptimeMillis() < submissionDeadline
      ) {
        SystemClock.sleep(10)
      }
      var failure: Throwable? = null
      scenario.onActivity {
        assertFalse("Submission must be deferred during layout", commits.isEmpty())
        layoutHost.computingLayout = false
        fragment.parentFragmentManager.beginTransaction().remove(fragment).commitNow()
        assertFalse(fragment.isBindingInitialized())
        assertFalse(fragment.isDetached)
        (field(fragment, "prewarmNextViewHolder") as Runnable).run()
      }
      val commitDeadline = SystemClock.uptimeMillis() + 10_000
      var applied = false
      while (!applied && failure == null && SystemClock.uptimeMillis() < commitDeadline) {
        val commit = commits.poll(1, TimeUnit.SECONDS) ?: continue
        scenario.onActivity {
          failure = runCatching { commit.run() }.exceptionOrNull()
          applied = adapter.data == updatedReferences
        }
      }
      assertEquals("The deferred result must actually apply, rather than be discarded as stale", updatedReferences, adapter.data)
      assertNull("A completed submission must not render a destroyed view: $failure", failure)
    }
  }

  private fun result(rows: List<LibReference>) = LibReferenceComputationController.Result(
    rows,
    ComputeLibReferenceUseCase.MatchConfig(1, false)
  )

  private fun reference(name: String) = LibReference(name, null, setOf("com.tencent.mm"), NATIVE)

  private class DeferredLayoutRecyclerView(context: Context, private val commits: LinkedBlockingQueue<Runnable>) : RecyclerView(context) {
    var computingLayout = true

    override fun isComputingLayout() = computingLayout

    override fun post(action: Runnable): Boolean = commits.add(action)
  }

  private fun findReference(manager: FragmentManager): LibReferenceFragment? {
    manager.fragments.forEach {
      if (it is LibReferenceFragment) return it
      findReference(it.childFragmentManager)?.let { reference -> return reference }
    }
    return null
  }

  private fun field(instance: Any, name: String): Any? {
    var type: Class<*>? = instance.javaClass
    while (type != null) {
      val field = type.declaredFields.firstOrNull { it.name == name }
      if (field != null) return field.apply { isAccessible = true }.get(instance)
      type = type.superclass
    }
    error("Missing field $name")
  }
}
