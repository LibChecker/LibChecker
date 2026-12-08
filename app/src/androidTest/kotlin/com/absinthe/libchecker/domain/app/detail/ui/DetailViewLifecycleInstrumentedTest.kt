package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Context
import android.content.Intent
import android.graphics.drawable.TransitionDrawable
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.AbilityType
import com.absinthe.libchecker.databinding.FragmentLibComponentBinding
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.NativeLibraryItemDisplayData
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.impl.DetailListFragment
import com.absinthe.libchecker.domain.app.detail.ui.impl.NativeAnalysisFragment
import com.absinthe.libchecker.view.app.EmptyListView
import com.absinthe.libchecker.view.app.ResourcePreviewButton
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailViewLifecycleInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private lateinit var activity: AppDetailActivity
  private val model get() = ViewModelProvider(activity)[DetailViewModel::class.java]
  private val manager get() = activity.supportFragmentManager

  @Before
  fun launch() {
    activity = instrumentation.startActivitySync(
      Intent(instrumentation.targetContext, AppDetailActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ) as AppDetailActivity
  }

  @After
  fun finish() = main {
    activity.finish()
  }

  @Test
  fun metadataPreviewResolvesAndRestoresTheOriginalValue() {
    val context = instrumentation.targetContext
    val tab = DetailListFragment.newInstance(context.packageName, METADATA)
    val original = "raw-resource"
    val resource = R.string.empty_list
    val row = LibStringItemChip(LibStringItem("key", resource.toLong(), original), null, labels = listOf("string"))
    fun view() = tab.getRecyclerView().findViewHolderForAdapterPosition(0)?.itemView as? ViewGroup
    fun toggle() {
      val button = checkNotNull(view()).descendants.filterIsInstance<ResourcePreviewButton>().single()
      assertTrue(button.isShown && button.performClick())
    }
    main {
      model.contentState.metaDataItems.value = listOf(row)
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
      val menu = model.buildDetailItemLongClickActions(row, context.packageName, METADATA)
      assertEquals("key: $original", menu.copyText)
      assertTrue(menu.reference != null && !menu.integrationsAvailable)
    }
    await { view()?.contentDescription?.contains(original) == true }
    main { toggle() }
    await { view()?.contentDescription?.contains(context.getString(resource)) == true }
    main { toggle() }
    await { view()?.contentDescription?.contains(original) == true }
  }

  @Test
  fun harmonyAndAndroidUseDifferentSourcesForOverlappingTypes() {
    lateinit var ability: DetailListFragment
    main {
      val builder = DetailTabSpecBuilder(activity)
      val harmony = builder.build(isHarmonyMode = true, isApkPreview = false).withStaticLibraryTab("Static")
      assertTrue(harmony.items.single { it.type == AbilityType.PAGE }.ability)
      assertTrue(harmony.items.filter { it.type in listOf(NATIVE, STATIC, SIGNATURES) }.none { it.ability })
      assertTrue(builder.build(isHarmonyMode = false, isApkPreview = true).items.none { it.ability || it.type == SIGNATURES })
      ability = DetailListFragment.newInstance("", AbilityType.PAGE, ability = true)
      model.contentState.abilitiesMap[AbilityType.PAGE].value = listOf(item("ability"))
      model.contentState.componentsMap[SERVICE].value = listOf(item("android"))
      manager.beginTransaction().add(android.R.id.content, ability).commitNow()
    }
    await { ability.rows().singleOrNull()?.item?.name == "ability" && ability.getRecyclerView().findViewHolderForAdapterPosition(0) != null }
    main {
      val row = checkNotNull(ability.getRecyclerView().findViewHolderForAdapterPosition(0)).itemView
      assertTrue(!row.hasOnClickListeners() && row.isLongClickable)
      manager.beginTransaction().remove(ability).commitNow()
    }
    val component = DetailListFragment.newInstance("", SERVICE)
    main { manager.beginTransaction().add(android.R.id.content, component).commitNow() }
    await { component.rows().singleOrNull()?.item?.name == "android" }
  }

  @Test
  fun nativeEmptyResultClearsRowsAndRecreatedViewGetsFreshAdapter() {
    val tab = NativeAnalysisFragment.newInstance("")
    val rows = listOf(item("libfirst.so"))
    main {
      model.contentState.nativeLibItems.value = rows
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
    }
    await { tab.rows() == rows }
    main { model.contentState.nativeLibItems.value = emptyList() }
    await { tab.rows().isEmpty() }
    main { assertEquals(0, model.filters.itemCounts.value[NATIVE]) }
    main {
      val oldList = tab.getRecyclerView()
      val oldAdapter = oldList.adapter
      manager.beginTransaction().detach(tab).commitNow()
      assertNull(oldList.adapter)
      model.contentState.nativeLibItems.value = rows
      manager.beginTransaction().attach(tab).commitNow()
      assertNotSame(oldAdapter, tab.getRecyclerView().adapter)
    }
    await { tab.rows() == rows && model.filters.itemCounts.value[NATIVE] == 1 }
  }

  @Test
  fun replacedContentCannotPublishRowsOrPopulateTheCurrentAbiCache() {
    val tab = DeferredTab()
    main {
      val previous = model.contentState
      model.tabs.reset()
      val current = model.contentState
      assertNotSame(previous, current)
      current.nativeLibItems.value = listOf(item("current"))
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
      val late = listOf(item("late"))
      previous.cacheNativeLibItems("arm64-v8a", true, late)
      previous.nativeLibItems.value = late
      assertNull(current.cachedNativeLibItems("arm64-v8a", true))
    }
    await { tab.rows().singleOrNull()?.item?.name == "current" }
  }

  @Test
  fun resetInvalidatesOldPageEvenWhenTheSameRowsReturn() {
    val tab = DeferredTab()
    val rows = listOf(item("same"))
    main {
      model.contentState.nativeLibItems.value = rows
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
    }
    await { tab.rows().size == 1 }
    main {
      model.tabs.reset()
      model.contentState.nativeLibItems.value = rows
      model.filters.search("absent")
      manager.beginTransaction().detach(tab).commitNow()
      manager.beginTransaction().attach(tab).commitNow()
    }
    instrumentation.waitForIdleSync()
    main { assertTrue(model.filters.itemCounts.value.isEmpty()) }
  }

  @Test
  fun delayedCommitFromDestroyedViewCannotOverwriteNewCount() {
    val tab = DeferredTab()
    main {
      model.contentState.nativeLibItems.value = listOf(item("initial"))
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
    }
    await { tab.rows().size == 1 }
    main {
      tab.list.defer = true
      tab.replace(listOf(item("old")))
    }
    await { tab.list.pending.isNotEmpty() }
    lateinit var old: DeferredList
    lateinit var oldAdapter: LibStringAdapter
    main {
      old = tab.list
      oldAdapter = old.adapter as LibStringAdapter
      old.defer = false
      manager.beginTransaction().detach(tab).commitNow()
      model.contentState.nativeLibItems.value = listOf(item("new1"), item("new2"))
      manager.beginTransaction().attach(tab).commitNow()
    }
    await { tab.rows().size == 2 && model.filters.itemCounts.value[NATIVE] == 2 }
    main { old.flush() }
    await { oldAdapter.data.singleOrNull()?.item?.name == "old" }
    main {
      assertEquals(2, model.filters.itemCounts.value[NATIVE])
      assertEquals(2, tab.rows().size)
    }
  }

  @Test
  fun navigationWaitsForCommitAndDoesNotRepeatOnAnotherSubmission() {
    val tab = DeferredTab()
    main {
      model.contentState.nativeLibItems.value = listOf(item("initial"))
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
    }
    await { tab.rows().size == 1 }
    main {
      tab.list.defer = true
      tab.replace(listOf(item("target")))
      model.tabs.locate(NATIVE, "target")
    }
    await { tab.list.pending.isNotEmpty() }
    main {
      assertEquals(0, tab.scrolls)
      tab.list.flush()
    }
    await { tab.scrolls == 1 }
    main { tab.replace(listOf(item("target"), item("other"))) }
    await { tab.rows().size == 2 }
    instrumentation.waitForIdleSync()
    main { assertEquals(1, tab.scrolls) }
  }

  @Test
  fun highlightFollowsNameAcrossDiffAndRecreationWithoutFullRefresh() {
    val tab = NativeAnalysisFragment.newInstance("")
    var fullRefreshes = 0
    fun highlighted(index: Int) = tab.getRecyclerView().findViewHolderForAdapterPosition(index)?.itemView?.background is TransitionDrawable
    main {
      model.contentState.nativeLibItems.value = listOf(item("target"))
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
    }
    await { tab.rows().size == 1 }
    main {
      tab.getRecyclerView().adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() {
          fullRefreshes++
        }
      })
      model.tabs.locate(NATIVE, "target")
    }
    await { highlighted(0) }
    main { model.contentState.nativeLibItems.value = listOf(item("aaa"), item("target")) }
    await { tab.rows().size == 2 && highlighted(1) && !highlighted(0) }
    main {
      assertEquals(0, fullRefreshes)
      manager.beginTransaction().detach(tab).commitNow()
      manager.beginTransaction().attach(tab).commitNow()
    }
    await { highlighted(1) && !highlighted(0) }
  }

  @Test
  fun loadingAndFilteredEmptyRestoreRowsWithoutRemovingOtherDecorations() {
    val tab = NativeAnalysisFragment.newInstance("")
    val extra = object : RecyclerView.ItemDecoration() {}
    fun message(): String {
      val adapter = tab.getRecyclerView().adapter as LibStringAdapter
      return (adapter.stateView as EmptyListView).text.text.toString()
    }
    main {
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
      tab.getRecyclerView().addItemDecoration(extra)
      assertEquals(activity.getString(R.string.loading), message())
      model.contentState.nativeLibItems.value = listOf(item("visible"))
    }
    await { tab.rows().size == 1 && tab.getRecyclerView().itemDecorationCount == 2 }
    main { model.filters.search("missing") }
    await {
      tab.rows().isEmpty() && message() == activity.getString(R.string.empty_list) &&
        tab.getRecyclerView().itemDecorationCount == 1
    }
    main {
      assertTrue(tab.getRecyclerView().getItemDecorationAt(0) === extra)
      model.filters.search("")
    }
    await { tab.rows().size == 1 && tab.getRecyclerView().itemDecorationCount == 2 }
  }

  @Test
  fun pendingLocationSurvivesViewReplacementAndIgnoresOldCommit() {
    val tab = DeferredTab()
    main {
      model.contentState.nativeLibItems.value = listOf(item("initial"))
      manager.beginTransaction().add(android.R.id.content, tab).commitNow()
    }
    await { tab.rows().size == 1 }
    main {
      tab.list.defer = true
      tab.replace(listOf(item("target")))
      model.tabs.locate(NATIVE, "target")
    }
    await { tab.list.pending.isNotEmpty() }
    lateinit var old: DeferredList
    main {
      old = tab.list
      old.defer = false
      manager.beginTransaction().detach(tab).commitNow()
      manager.beginTransaction().attach(tab).commitNow()
    }
    await { tab.scrolls == 1 }
    main { old.flush() }
    instrumentation.waitForIdleSync()
    main { assertEquals(1, tab.scrolls) }
  }

  @Test
  fun replacementPageConsumesPendingRequestOnceAndCanLocateSameNameAgain() {
    val old = DeferredTab()
    val replacement = DeferredTab()
    main {
      manager.beginTransaction().add(android.R.id.content, old).commitNow()
      model.filters.search("target")
      model.tabs.locate(NATIVE, "target")
      manager.beginTransaction().detach(old).add(android.R.id.content, replacement).commitNow()
      model.contentState.nativeLibItems.value = listOf(item("target"), item("other"))
    }
    await { replacement.scrolls == 1 }
    main {
      assertNull(old.view)
      assertEquals(0, old.scrolls)
      assertEquals("target", replacement.rows().single().item.name)
      assertNull(model.tabs.state.value.navigation.pending)
      model.tabs.locate(NATIVE, "target")
    }
    await { replacement.scrolls == 2 }
  }

  @Test
  fun hiddenResumedPageCannotConsumeTheVisiblePagesRequest() {
    val hidden = DeferredTab()
    val visible = DeferredTab()
    main {
      model.contentState.nativeLibItems.value = listOf(item("target"))
      manager.beginTransaction().add(android.R.id.content, hidden).commitNow()
    }
    await { hidden.rows().size == 1 }
    main {
      manager.beginTransaction().hide(hidden).commitNow()
      assertTrue(hidden.isResumed && !hidden.isVisible)
      model.tabs.locate(NATIVE, "target")
    }
    instrumentation.waitForIdleSync()
    main {
      assertEquals(0, hidden.scrolls)
      assertEquals("target", model.tabs.state.value.navigation.pending?.name)
      manager.beginTransaction().add(android.R.id.content, visible).commitNow()
    }
    await { visible.scrolls == 1 }
    main {
      assertEquals(0, hidden.scrolls)
      manager.beginTransaction().hide(visible).commitNow()
      model.tabs.locate(NATIVE, "target")
    }
    instrumentation.waitForIdleSync()
    main { manager.beginTransaction().show(hidden).commitNow() }
    await { hidden.scrolls == 1 }
    main { assertEquals(1, visible.scrolls) }
  }

  @Test
  fun resetRejectsLateAcknowledgementEvenForRestoredRequest() {
    main {
      val tabs = model.tabs
      tabs.locate(NATIVE, "target")
      val owner = tabs.session
      val saved = tabs.state.value.navigation
      val request = checkNotNull(saved.pending)
      tabs.reset(navigation = saved)
      assertTrue(!tabs.completeLocation(owner, NATIVE, request, true))
      assertTrue(tabs.state.value.navigation.pending === request)
      tabs.reset()
      assertNull(tabs.state.value.navigation.pending)
      assertTrue(tabs.state.value.navigation.highlights.isEmpty())
    }
  }

  private fun main(block: () -> Unit) {
    var result: Result<Unit>? = null
    instrumentation.runOnMainSync { result = runCatching(block) }
    checkNotNull(result).getOrThrow()
  }

  private fun await(condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 5_000
    while (SystemClock.uptimeMillis() < deadline) {
      var done = false
      main { done = condition() }
      if (done) return
      SystemClock.sleep(20)
    }
    main {
      val current = manager.fragments.filterIsInstance<BaseDetailFragment<*>>().firstOrNull { it.isResumed }
      error(
        "Timed out: rows=${current?.rows()?.size}, count=${model.filters.itemCounts.value[NATIVE]}, " +
          "source=${model.contentState.nativeLibItems.value?.size}, lifecycle=${current?.lifecycle?.currentState}"
      )
    }
  }

  private fun item(name: String) = LibStringItemChip(
    item = LibStringItem(name),
    rule = null,
    nativeDisplayData = NativeLibraryItemDisplayData("0 B", emptyList())
  )

  private fun BaseDetailFragment<*>.rows() = (getRecyclerView().adapter as LibStringAdapter).data

  class DeferredTab : BaseDetailFragment<FragmentLibComponentBinding>() {
    var scrolls = 0
    lateinit var list: DeferredList
    override fun inflateBinding(inflater: LayoutInflater) = FragmentLibComponentBinding.inflate(inflater)
    override fun getRecyclerView() = list
    fun replace(rows: List<LibStringItemChip>) {
      viewModel.contentState.nativeLibItems.value = rows
    }

    override fun init() {
      list = DeferredList(requireContext()).also {
        it.layoutManager = object : LinearLayoutManager(requireContext()) {
          override fun scrollToPositionWithOffset(position: Int, offset: Int) {
            scrolls++
          }
        }
      }
      super.init()
    }
  }

  class DeferredList(context: Context) : RecyclerView(context) {
    var defer = false
    val pending = mutableListOf<Runnable>()
    override fun isComputingLayout() = defer
    override fun post(action: Runnable): Boolean = if (defer) pending.add(action) else super.post(action)

    fun flush() {
      defer = false
      pending.toList().forEach { it.run() }
      pending.clear()
    }
  }
}
