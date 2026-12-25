package com.absinthe.libchecker.domain.snapshot.list.model

import com.absinthe.libchecker.constant.options.SnapshotOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotMenuBottomSheetStateTest {

  @Test
  fun `builds supported options and current checked state`() {
    val state = buildSnapshotMenuBottomSheetState(
      currentOptions = SnapshotOptions.SHOW_UPDATE_TIME,
      demoDisplayData = createSnapshotItemDisplayData(),
      includeIecUnits = true
    )

    assertEquals(
      listOf(
        SnapshotOptions.SHOW_UPDATE_TIME,
        SnapshotOptions.HIDE_NO_COMPONENT_CHANGES,
        SnapshotOptions.DIFF_HIGHLIGHT,
        SnapshotOptions.DIFF_EMPHASIS,
        SnapshotOptions.USE_IEC_UNITS
      ),
      state.options.map { it.option }
    )
    assertTrue(state.options.first().isChecked)
    assertFalse(state.options.first { it.option == SnapshotOptions.DIFF_EMPHASIS }.isChecked)
    assertFalse(state.options.last().isChecked)
  }

  @Test
  fun `omits IEC units when unsupported`() {
    val state = buildSnapshotMenuBottomSheetState(
      currentOptions = SnapshotOptions.USE_IEC_UNITS,
      demoDisplayData = createSnapshotItemDisplayData(),
      includeIecUnits = false
    )

    assertFalse(state.options.any { it.option == SnapshotOptions.USE_IEC_UNITS })
  }

  @Test
  fun `diff highlight and emphasis keep independent checked states`() {
    val state = buildSnapshotMenuBottomSheetState(
      currentOptions = SnapshotOptions.DIFF_EMPHASIS,
      demoDisplayData = createSnapshotItemDisplayData(),
      includeIecUnits = true
    )

    assertFalse(state.options.first { it.option == SnapshotOptions.DIFF_HIGHLIGHT }.isChecked)
    assertTrue(state.options.first { it.option == SnapshotOptions.DIFF_EMPHASIS }.isChecked)
  }
}
