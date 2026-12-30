package com.absinthe.libchecker.domain.app.list.ui

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.awaitUiState
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.presentation.AppListUiState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.ui.adapter.AppAdapter
import com.absinthe.libchecker.ui.base.LandscapeListLayoutManager
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppListReplacementLightInstrumentedTest {
  @Test
  fun replacementUsesCommittedPositionAndDoesNotReplayOnRebind() {
    checkReplacementFeedback(landscape = false)
  }

  @Test
  fun landscapeGridSuppressesOffscreenFeedbackOnBothEdges() {
    checkReplacementFeedback(landscape = true)
  }

  private fun checkReplacementFeedback(landscape: Boolean) {
    val rows = (0 until 80).map { LCItem("row.$it", "App $it", "1", 1, 1, 1, false, 0, 0, 33, 0) }
    val target = rows.first()
    val names = rows.mapTo(mutableSetOf()) { it.packageName }
    val lights = LinkedBlockingQueue<Boolean>()
    val installColor = CompletableDeferred<Unit>()
    val displayed = LinkedBlockingQueue<Long>()
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      lateinit var renderer: AppListRecyclerRenderer
      lateinit var list: RecyclerView
      scenario.onActivity { activity ->
        val config = Configuration(activity.resources.configuration).apply {
          orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        }
        val context = ContextThemeWrapper(activity.createConfigurationContext(config), activity.theme)
        list = RecyclerView(context)
        list.layoutManager = if (landscape) LandscapeListLayoutManager() else LinearLayoutManager(context)
        activity.addContentView(list, ViewGroup.LayoutParams(-1, -1))
        renderer = AppListRecyclerRenderer(
          list, AppAdapter(), activity.lifecycleScope, BuildAppListUpdatePlanUseCase(),
          { name ->
            if (name == "mixed.install") installColor.await()
            null
          }, { true }, {
            check(list.isAttachedToWindow) { "Cannot map a detached list into host coordinates" }
            list.height
          },
          { color, bottom ->
            activity.showAppListLight(color, bottom)
            lights.add(bottom)
          }, {}, {}, {}, { displayed.add(it.generation) }
        )
      }

      fun awaitLayout(position: Int? = null) {
        awaitUiState("App list did not finish layout for position $position") {
          list.isLaidOut && !list.isLayoutRequested && !list.isComputingLayout && !list.hasPendingAdapterUpdates() &&
            (position == null || list.findViewHolderForAdapterPosition(position)?.itemView?.isShown == true)
        }
      }

      fun submit(generation: Long, revision: Long, items: List<LCItem>, replaced: Map<String, Long> = mapOf(target.packageName to revision)) {
        scenario.onActivity {
          renderer.render(
            AppListUiState.Content(generation, revision, items, names, AppListRenderState(), items.size, replaced)
          )
        }
        assertEquals(generation, displayed.poll(10, TimeUnit.SECONDS))
        awaitLayout()
      }

      submit(1, 1, rows)
      scenario.onActivity {
        list.scrollToPosition(35)
        renderer.onUserScrolled()
      }
      awaitLayout(35)
      val bothEdges = listOf(rows.first(), rows.last()).associate { it.packageName to 2L }
      submit(2, 2, rows, bothEdges)
      if (landscape) {
        assertNull("Landscape played an edge light", lights.poll(500, TimeUnit.MILLISECONDS))
        scenario.onActivity { renderer.dispose() }
        return@use
      }
      assertEquals(false, lights.poll(5, TimeUnit.SECONDS))
      assertEquals(true, lights.poll(5, TimeUnit.SECONDS))
      // Overwrite with identical fields above the viewport.
      submit(3, 3, rows)
      assertEquals(false, lights.poll(5, TimeUnit.SECONDS))
      // A version upgrade moves the same app from above to below.
      val reordered = rows.drop(1) + target.copy(versionCode = 2)
      submit(4, 4, reordered)
      assertEquals(true, lights.poll(5, TimeUnit.SECONDS))
      submit(5, 4, reordered)
      assertNull("Rebinding the same revision replayed the light", lights.poll(300, TimeUnit.MILLISECONDS))

      scenario.onActivity { list.scrollToPosition(reordered.lastIndex) }
      awaitLayout(reordered.lastIndex)
      scenario.onActivity { assertTrue((list.layoutManager as LinearLayoutManager).findLastVisibleItemPosition() >= reordered.lastIndex) }
      submit(6, 5, reordered)
      assertNull("A visible replacement played an edge light", lights.poll(300, TimeUnit.MILLISECONDS))
      scenario.onActivity { list.scrollToPosition(35) }
      awaitLayout(35)
      val mixed = listOf(rows.first().copy(packageName = "mixed.install")) + reordered
      submit(7, 6, mixed, mapOf(reordered.last().packageName to 6L))
      assertEquals("Bottom upgrade feedback", true, lights.poll(5, TimeUnit.SECONDS))
      installColor.complete(Unit)
      assertEquals("Top install feedback", false, lights.poll(5, TimeUnit.SECONDS))
      scenario.onActivity {
        val before = renderer.firstVisiblePosition()
        assertTrue(checkNotNull(before) > 0)
        (list.parent as ViewGroup).removeView(list)
        assertEquals(before, renderer.firstVisiblePosition())
        renderer.dispose()
      }
    }
  }
}
