package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking

class ComponentRuleTest {
  private val rule = RuleInfo("sdk.View", ACTIVITY, "SDK", AndroidRuleIcon(42, false))

  @Test
  fun classMatchAvoidsReadingManifest() = runBlocking {
    val result = matchComponentRule("sdk.View", ACTIVITY, { name, type, regex ->
      rule.takeIf { name == "sdk.View" && type == ACTIVITY && regex }
    }) { error("Unexpected manifest read") }
    assertSame(rule, result)
  }

  @Test
  fun usesFirstDeclaredMatchingActionWhenClassIsUnknown() = runBlocking {
    val result = matchComponentRule("app.Sync", SERVICE, { name, type, regex ->
      when {
        type != ACTION_IN_RULES || regex -> null
        name == "sdk.sync" -> rule
        name == "other" -> error("Already matched")
        else -> null
      }
    }) { listOf("unknown", "sdk.sync", "other") }
    assertSame(rule, result)
  }
}
