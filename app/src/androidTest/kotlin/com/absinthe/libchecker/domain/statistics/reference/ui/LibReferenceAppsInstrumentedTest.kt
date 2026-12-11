package com.absinthe.libchecker.domain.statistics.reference.ui

import android.content.Intent
import androidx.lifecycle.ViewModelStore
import androidx.room3.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel.Query
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel.State
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class LibReferenceAppsInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  @Test
  fun replacingLiveQueryWithPackageListReleasesBothSubscriptionsAndKeepsProviderTarget() = runBlocking {
    val items = MutableStateFlow(emptyList<LCItem>())
    val store = ViewModelStore()
    try {
      withTimeout(15_000) {
        withContext(Dispatchers.Main) {
          val repo = object : AppListRepository by GlobalContext.get().get<AppListRepository>() {
            override val items = items
            override suspend fun getItemsByPackageNames(names: Set<String>) = items.value.filter { it.packageName in names }
          }
          val model = with(GlobalContext.get()) { LibReferenceAppsViewModel(repo, get(), get(), get(), get()) }
          store.put("apps", model)
          model.open(Query("old.so", NATIVE, null, null))
          val ready = model.uiState.filterIsInstance<State.Ready>()
          ready.first()
          assertEquals(1, items.subscriptionCount.value)

          val name = context.packageName
          items.value = listOf(LCItem(name, "App", "1", 1, 1, 1, false, 0, -1, 35, 0))
          val query = Query("authority", PROVIDER, null, listOf("$name|example.Provider"))
          model.open(query)
          val result = ready.first { it.query === query }
          items.subscriptionCount.first { it == 0 }
          assertEquals(name, result.apps.items.single().packageName)
          assertEquals("example.Provider" to PROVIDER, result.target(name))
          items.value = emptyList()
          assertSame(result, ready.first())
        }
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun knownPackagesReadOnlyMatchesAndPreserveInventoryOrderAcrossBatches() = runBlocking {
    val db = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = db.lcDao()
      val inventory = (0 until 2000).map { i ->
        val label = listOf("shared", "应用", "😀", "\uE000")[i % 4]
        LCItem("test.ref.$i", label, "1", 1, 1, 1, i % 7 == 1, 0, -1, 35, 0)
      }
      dao.insert(inventory)
      val local = LocalAppListRepository(dao)
      for (size in listOf(0, 5, 1001)) {
        val names = inventory.take(size).asReversed().map { it.packageName }
        val packages = (names + names.take(1) + if (size > 0) listOf("missing") else emptyList()).map { "$it|provider.$it" }
        val query = Query("authority", PROVIDER, null, packages)
        var expected: List<LCItem>? = null
        for (legacy in listOf(true, false)) {
          var rowsRead = -1
          val repo = object : AppListRepository by local {
            override suspend fun getItemsByPackageNames(names: Set<String>): List<LCItem> {
              val rows = if (legacy) local.items.first() else local.getItemsByPackageNames(names)
              rowsRead = rows.size
              return if (legacy) rows.filter { it.packageName in names } else rows
            }
          }
          val store = ViewModelStore()
          try {
            withContext(Dispatchers.Main) {
              val model = with(GlobalContext.get()) { LibReferenceAppsViewModel(repo, get(), get(), get(), get()) }
              store.put("apps", model)
              val start = android.os.SystemClock.elapsedRealtimeNanos()
              model.open(query)
              val ready = withTimeout(30_000) { model.uiState.filterIsInstance<State.Ready>().first() }
              val elapsed = (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
              println("REF_READY legacy=$legacy matches=$size rows=$rowsRead elapsedMs=$elapsed")
              assertEquals(if (legacy) 2000 else size, rowsRead)
              if (legacy) expected = ready.apps.items else assertEquals(expected, ready.apps.items)
              assertEquals(size > 0, ready.apps.items.isNotEmpty())
              ready.apps.items.firstOrNull()?.let { assertEquals("provider.${it.packageName}" to PROVIDER, ready.target(it.packageName)) }
            }
          } finally {
            withContext(Dispatchers.Main) { store.clear() }
          }
        }
      }
    } finally {
      db.close()
    }
  }

  @Test
  fun replacementIntentSurvivesRecreationAndReplaysCompletedRows() {
    fun intent(name: String) = Intent(context, LibReferenceActivity::class.java)
      .putExtra(EXTRA_REF_NAME, name)
      .putExtra(EXTRA_REF_LIST, emptyArray<String>())
      .putExtra(EXTRA_REFERENCE_ORIGIN, name)

    ActivityScenario.launch<LibReferenceActivity>(intent("first")).use { scenario ->
      lateinit var model: LibReferenceAppsViewModel
      scenario.onActivity {
        instrumentation.callActivityOnNewIntent(it, intent("second"))
        model = it.getViewModel()
      }
      val result = runBlocking {
        withTimeout(15_000) { model.uiState.filterIsInstance<State.Ready>().first { it.query.name == "second" } }
      }
      scenario.recreate()
      scenario.onActivity {
        assertEquals("second", it.supportActionBar?.subtitle)
        assertEquals("second", it.intent.getStringExtra(EXTRA_REFERENCE_ORIGIN))
        assertSame(it.binding.list, it.binding.vfContainer.currentView)
        assertSame(result, it.getViewModel<LibReferenceAppsViewModel>().uiState.value)
      }
    }
  }
}
