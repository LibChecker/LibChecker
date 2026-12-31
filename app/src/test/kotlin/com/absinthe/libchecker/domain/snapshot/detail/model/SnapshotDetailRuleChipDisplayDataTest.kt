package com.absinthe.libchecker.domain.snapshot.detail.model

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SnapshotDetailRuleChipDisplayDataTest {

  @Test
  fun mapsRuleToChipDisplayData() {
    val rule = RuleInfo("libfoo.so", NATIVE, "Foo SDK", AndroidRuleIcon(42, false), "https://example.com", "libfoo.*")

    assertEquals(
      SnapshotDetailRuleChipDisplayData(
        label = "Foo SDK",
        icon = rule.icon,
        regexName = "libfoo.*",
        isSimpleColorIcon = false,
        useColorfulIcon = true
      ),
      buildSnapshotDetailRuleChipDisplayData(rule, colorfulRuleIcon = true)
    )
  }

  @Test
  fun returnsNullWithoutRule() {
    assertNull(buildSnapshotDetailRuleChipDisplayData(null, colorfulRuleIcon = true))
  }
}
