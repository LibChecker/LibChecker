package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.utils.ParsedComponent
import com.absinthe.libchecker.utils.ParsedIntentFilter
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportComponentReaderTest {
  @Test
  fun combinesSplitActionsOnlyWithinTheSameTypeAndClass() {
    fun component(type: Int, vararg actions: String) = ParsedComponent(
      type,
      "example.Shared",
      listOf(ParsedIntentFilter(actions.toList(), emptyList(), emptyList()))
    )
    val actions = indexActions(
      sequenceOf(
        component(ACTIVITY, "z", "a"),
        component(RECEIVER, "broadcast"),
        component(ACTIVITY, "b", "a")
      )
    )
    assertEquals(listOf("a", "b", "z"), actions[ACTIVITY to "example.Shared"])
    assertEquals(listOf("broadcast"), actions[RECEIVER to "example.Shared"])
  }
}
