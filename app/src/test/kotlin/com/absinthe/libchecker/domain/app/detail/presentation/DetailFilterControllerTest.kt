package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailFilterControllerTest {

  private val controller = DetailFilterController(FakeAppDetailSettingsRepository())

  private fun row(name: String, process: String? = null, size: Long = 0, source: String? = null) = LibStringItemChip(LibStringItem(name, size, source, process), null)

  private fun names(type: Int, vararg rows: LibStringItemChip) = controller.filterAndSort(rows.toList(), type, controller.state.value).map { it.item.name }

  @Test
  fun `search intersects process across component tabs but not permission or metadata`() {
    controller.setProcessMode(true)
    controller.select(SERVICE, "worker")
    controller.setProcessMode(true)
    assertEquals("worker", controller.state.value.process)
    controller.search("AUTH")
    controller.select(PERMISSION, "Not granted")
    val rows = arrayOf(row("authMain", "main", 2), row("other", "worker"), row("worker", "worker", source = "auth"))
    assertEquals(listOf("worker"), names(ACTIVITY, *rows))
    assertEquals(listOf("worker"), names(PERMISSION, *rows))
    assertEquals(listOf("authMain", "worker"), names(METADATA, *rows))
    controller.setProcessMode(false)
    assertEquals(listOf("authMain", "worker"), names(SERVICE, *rows))
    assertEquals(listOf("worker"), names(PERMISSION, *rows))
    controller.setProcessMode(true)
    assertEquals(null, controller.state.value.process)
    controller.select(PERMISSION, null)
    assertEquals(listOf("authMain", "worker"), names(PERMISSION, *rows))
  }

  @Test
  fun `sort uses the captured mode and clearing search preserves the process`() {
    controller.setProcessMode(true)
    controller.search("a")
    controller.select(ACTIVITY, "worker")
    val before = controller.state.value
    controller.toggleSortMode()
    val rows = arrayOf(row("alpha", "worker", 1), row("beta", "worker", 2), row("other", "main", 3))
    assertEquals(listOf("alpha", "beta"), controller.filterAndSort(rows.toList(), ACTIVITY, before).map { it.item.name })
    assertEquals(listOf("beta", "alpha"), names(ACTIVITY, *rows))
    controller.search("")
    assertEquals(listOf("beta", "alpha"), names(SERVICE, *rows))
    assertEquals(listOf("other", "beta", "alpha"), names(NATIVE, *rows))
  }

  @Test
  fun `restore keeps temporary filters but respects current preferences and resets counts`() {
    controller.setProcessMode(true)
    controller.select(SERVICE, "worker")
    controller.select(PERMISSION, "未授权")
    controller.search("auth")
    controller.updateCount(101, 5)
    assertEquals(5, controller.itemCounts.value[101])
    val saved = controller.state.value
    controller.setProcessMode(false)
    controller.toggleSortMode()
    controller.reset(saved)
    assertEquals(DetailFilterState(1, false, "auth", null, true), controller.state.value)
    assertTrue(controller.itemCounts.value.isEmpty())
    controller.reset()
    assertEquals(DetailFilterState(1, false), controller.state.value)
  }

  @Test
  fun `component filter bar receives process colors`() {
    val data = controller.buildProcessFilterData(
      type = ACTIVITY,
      componentProcessesMap = mapOf("com.example:worker" to 1),
      hasDeniedPermissions = false,
      permissionNotGrantedLabel = "Not granted",
      permissionNotGrantedColor = 2
    )

    assertEquals(mapOf("com.example:worker" to 1), data)
  }

  @Test
  fun `permission filter bar only receives denied permissions`() {
    val data = controller.buildProcessFilterData(
      type = PERMISSION,
      componentProcessesMap = mapOf("worker" to 1),
      hasDeniedPermissions = true,
      permissionNotGrantedLabel = "Not granted",
      permissionNotGrantedColor = 2
    )

    assertEquals(mapOf("Not granted" to 2), data)
  }
}

private class FakeAppDetailSettingsRepository : AppDetailSettingsRepository {
  override var longTapShareButtonTip = false
  private var sort = 0
  private var processes = false
  override val sortMode get() = sort
  override val processMode get() = processes

  override fun setSortMode(sortMode: Int) {
    sort = sortMode
  }

  override fun setProcessMode(enabled: Boolean) {
    processes = enabled
  }
}
