package com.absinthe.libchecker.domain.app.list.model

import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.utils.apk.PackageIconKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AppListRenderStateTest {

  @Test
  fun skippedViewportEmissionsStillNotifyEveryNewPositionWithoutRescanningTheList() {
    var reads = 0
    val items = object : AbstractList<LCItem>() {
      override val size = 1000
      override fun get(index: Int): LCItem {
        reads++
        return LCItem("app$index", "app$index", "1", 1, 1, 1, false, 0, 0, 35, 0)
      }
    }
    val ready = itemViewState("1")
    val initial = AppListRenderState(itemViewStates = mapOf("app0" to ready))
    val first = initial.appendViewport(items, listOf(800), mapOf("app800" to ready))
    val skipped = first.appendViewport(items, listOf(801, 802), mapOf("app801" to ready, "app802" to ready))
    val latest = skipped.appendViewport(items, listOf(401, 802), mapOf("app401" to ready, "app802" to ready))
    assertEquals(setOf("app0", "app800"), first.itemViewStates.keys)
    assertNull(first.itemViewStates["app801"])
    assertEquals(5, latest.itemViewStates.size)
    reads = 0
    assertEquals(listOf(801, 802, 401), latest.changedSince(first, items))
    assertEquals(listOf(800, 801, 802, 401), latest.changedSince(initial, items))
    assertEquals(0, reads)

    // The complete pass is based on the initial state. It still owes every
    // position that the renderer had not yet applied, including skipped windows.
    val complete = initial.mergeItemViewStates(items.associate { it.packageName to ready })
    assertEquals((1..999).filter { it != 800 }, complete.changedSince(first, items))
  }

  @Test
  fun sortOnlyRebindsNoRowsInEitherPassOfAThousandItems() {
    val items = List(1000) { LCItem("app$it", "app$it", "1", 1, 1, 1, false, 0, 0, 35, 0) }.reversed()
    val prepared = items.associate {
      it.packageName to itemViewState("1").copy(icon = AppListItemIconDisplay(PackageInfo(), PackageIconKey(it.packageName, 40)))
    }
    val old = AppListRenderState(itemViewStates = prepared)
    val sorted = AppListRenderState(
      itemViewStates = items.take(32).associate { it.packageName to prepared.getValue(it.packageName) },
      fallbackDisplayOptions = AdvancedOptions.DEFAULT_OPTIONS xor AdvancedOptions.SORT_BY_NAME or AdvancedOptions.SORT_BY_UPDATE_TIME
    )
    val retained = sorted.retainPendingRows(old, items.asSequence().drop(32)) { true }
    val completed = retained.mergeItemViewStates(prepared.mapValues { it.value.copy() })

    assertEquals(0, old.changedRows(items, items.indices, retained).size)
    assertEquals(0, retained.changedRows(items, items.indices, completed).size)
    assertEquals(0, AppListRenderState().changedRows(items, 32..999, sorted).size)
  }

  @Test
  fun `insert and reorder leave unchanged rows alone while metadata changes rebind`() {
    val key = PackageIconKey("same", 40)
    val old = itemViewState("1").copy(icon = AppListItemIconDisplay(PackageInfo(), key))
    val rebuilt = old.copy(icon = AppListItemIconDisplay(PackageInfo(), key))
    val previous = AppListRenderState(itemViewStates = mapOf("a" to old, "b" to old))
    val items = listOf("new", "b", "a").map { LCItem(it, it, "1", 1, 1, 1, false, 0, 0, 35, 0) }
    val updated = mapOf("new" to rebuilt, "b" to rebuilt, "a" to rebuilt.copy(isPackageMissing = true))

    assertEquals(listOf(2), previous.changedRows(items, items.indices, AppListRenderState(itemViewStates = updated), setOf("a", "b")))
  }

  @Test
  fun `jumped rows rebind when old metadata or pending icons disappear then complete`() {
    val items = listOf("ready", "adjacent", "far").map { LCItem(it, it, "1", 1, 1, 1, false, 0, 0, 35, 0) }
    val old = AppListRenderState(
      itemViewStates = mapOf("ready" to itemViewState("1")),
      pendingIcons = mapOf("adjacent" to AppListItemIconDisplay(PackageInfo(), PackageIconKey("old", 40)))
    )
    val pending = AppListRenderState()
    assertEquals(listOf(0, 1), old.changedRows(items, items.indices, pending))
    val changedOptions = pending.copy(fallbackDisplayOptions = 0)
    val retained = changedOptions.retainPendingRows(old, items.asSequence()) { true }
    assertNull(retained.itemViewStates["ready"])
    assertSame(old.iconFor("adjacent"), retained.iconFor("adjacent"))
    val completed = pending.mergeItemViewStates(items.associate { it.packageName to itemViewState("2") })
    assertEquals(listOf(0, 1, 2), pending.changedRows(items, items.indices, completed))
  }

  @Test
  fun `deferred rows keep metadata until replacement and removed rows are dropped`() {
    val prepared = itemViewState("1")
    val previous = AppListRenderState(itemViewStates = mapOf("keep" to prepared, "removed" to prepared))
    val initial = AppListRenderState(itemViewStates = mapOf("first" to prepared))
    val pending = sequenceOf("keep", "new").map { LCItem(it, it, "1", 1, 1, 1, false, 0, 0, 35, 0) }
    val retained = initial.retainPendingRows(previous, pending) { true }

    assertEquals(setOf("first", "keep"), retained.itemViewStates.keys)
    assertSame(prepared, retained.itemViewStates["keep"])
    assertEquals("2", retained.mergeItemViewStates(mapOf("keep" to itemViewState("2"))).itemViewStates["keep"]?.versionInfo)
  }

  @Test
  fun `a verified icon survives option and metadata changes but obsolete text does not`() {
    val icon = AppListItemIconDisplay(PackageInfo(), PackageIconKey("app:1", 40))
    val old = AppListRenderState(itemViewStates = mapOf("app" to itemViewState("1").copy(icon = icon)))
    val item = LCItem("app", "app", "1", 1, 1, 1, false, 0, 0, 35, 0)
    val options = AppListRenderState(fallbackDisplayOptions = 0).retainPendingRows(old, sequenceOf(item)) { true }
    val changed = AppListRenderState().retainPendingRows(old, sequenceOf(item.copy(abi = 1, variant = 2, versionName = "2"))) { it == item }
    for (state in listOf(options, changed)) {
      assertNull(state.itemViewStates["app"])
      assertSame(icon, state.iconFor("app"))
    }
  }

  @Test
  fun `merges prepared rows without losing shared render inputs`() {
    val first = itemViewState("1.0")
    val oldIcon = AppListItemIconDisplay(PackageInfo(), PackageIconKey("second:1:0", 40))
    val updatedIcon = AppListItemIconDisplay(PackageInfo(), PackageIconKey("second:2:0", 40))
    val second = itemViewState("2.0").copy(icon = updatedIcon)
    val initial = AppListRenderState(
      pendingIcons = mapOf("second" to oldIcon),
      itemViewStates = mapOf("first" to first),
      fallbackDisplayOptions = 7,
      highlightText = "sample"
    )

    val merged = initial.mergeItemViewStates(mapOf("second" to second))

    assertEquals(listOf("first", "second"), merged.itemViewStates.keys.toList())
    assertSame(first, merged.itemViewStates["first"])
    assertSame(second, merged.itemViewStates["second"])
    assertSame(oldIcon, initial.iconFor("second"))
    assertSame(updatedIcon, merged.iconFor("second"))
    assertNull(merged.pendingIcons["second"])
    assertEquals(7, merged.fallbackDisplayOptions)
    assertEquals("sample", merged.highlightText)
  }

  @Test
  fun `empty row merge reuses render state`() {
    val state = AppListRenderState(highlightText = "sample")

    assertSame(state, state.mergeItemViewStates(emptyMap()))
  }

  private fun itemViewState(versionInfo: String): AppListItemViewState {
    return AppListItemViewState(
      icon = null,
      isPackageMissing = false,
      versionInfo = versionInfo,
      abiInfo = "arm64-v8a",
      accessibilityAbiInfo = "arm64-v8a",
      useDetachedAbiBadges = false,
      abiBadgeRes = 0,
      largeAbiBadgeRes = 0,
      isAbiBadge64Bit = true,
      showMultiArchBadge = false,
      tintAbiLabels = false,
      showFrozenBadge = false
    )
  }
}
