package com.absinthe.libchecker.domain.statistics.reference.ui

import android.content.Intent
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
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
          val model = with(GlobalContext.get()) { LibReferenceAppsViewModel(items, get(), get(), get(), get()) }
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
