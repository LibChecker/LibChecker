package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.detail.presentation.content.SdkGroupingSource
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ComponentSdkGroupingTest {
  private val host = "org.example.photo"
  private val pkg = "com.vendor.analytics.core"

  private fun row(name: String, label: String? = null, process: String? = null) = LibStringItemChip(
    LibStringItem(name, process = process),
    label?.let { RuleInfo(name, SERVICE, it, AndroidRuleIcon(1, false)) }
  )

  private fun detect(vararg rows: LibStringItemChip) = ComponentSdkDetector.detect(mapOf(SERVICE to rows.toList()), host, emptyMap()).getValue(SERVICE)

  @Test
  fun repeatedRegexMatchesShareOnlyTheirOwnTranslation() = runBlocking {
    val items = listOf("A", "B", "C", "D").map { name ->
      val item = row("$pkg.$name", "Shared")
      item.copy(rule = requireNotNull(item.rule).copy(regexName = if (name in listOf("A", "B")) "common" else null))
    }
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun alternateLabels(rules: Set<RuleInfo>): Map<RuleInfo, String> {
        assertEquals(3, rules.size)
        return rules.associateWith { it.regexName ?: it.libName }
      }
    }
    val source = SdkGroupingSource(catalog, mapOf(SERVICE to items))
    val resolved = requireNotNull(source.resolve(SERVICE, items))
    assertEquals(listOf(0, 1, null, null), items.groupBySdk(resolved.otherLabels).map { it.group?.index })
  }

  @Test
  fun incompleteTranslationsAreRetried() = runBlocking {
    val items = listOf(row("$pkg.A", "Shared"), row("$pkg.B", "Shared"))
    var calls = 0
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun alternateLabels(rules: Set<RuleInfo>): Map<RuleInfo, String> {
        calls++
        return rules.take(calls).associateWith { "Alternate" }
      }
    }
    val source = SdkGroupingSource(catalog, mapOf(SERVICE to items))
    source.resolve(SERVICE, items)
    val complete = requireNotNull(source.resolve(SERVICE, items))
    assertEquals(2, calls)
    assertEquals(2, complete.otherLabels.size)
  }

  @Test
  fun groupsCrossTabEvidenceWithoutPromotingSuggestions() {
    val services = listOf(row("$pkg.Z", "Analytics"), row("$pkg.A"), row(".Mine"))
    val result = ComponentSdkDetector.detect(
      mapOf(SERVICE to services, ACTIVITY to listOf(row("$pkg.Screen", "Analytics"))),
      host,
      emptyMap()
    ).getValue(SERVICE)
    val rows = result.groupBySdk()
    assertEquals(services.map { it.item }, rows.map { it.item })
    assertEquals(2, rows.first().group?.count)
    assertEquals("Analytics", rows.first().group?.rule?.label)
    assertEquals(SdkEvidence.MULTIPLE_MATCHES, rows[1].suggestion?.evidence)
    assertNull(rows[1].rule)
    assertNull(rows.last().group)
    assertTrue(result.all { it.group == null })
    assertNull(result.take(1).groupBySdk().single().group)
    assertNull(listOf(result[1]).groupBySdk().single().group)
  }

  @Test
  fun oneAnchorRequiresAnIndependentSignalAndDoesNotPropagate() {
    val known = row("$pkg.Entry", "Analytics", "$host:analytics")
    val related = row("$pkg.Upload", process = ":analytics")
    val unrelated = row("$pkg.Other")
    val result = detect(known, related, unrelated)
    assertEquals(SdkEvidence.PRIVATE_PROCESS, result[1].suggestion?.evidence)
    assertNull(result.last().suggestion)
    for (process in listOf(":push", ":remote", host, null)) {
      assertNull(detect(row("$pkg.Entry", "A", process), row("$pkg.Upload", process = process)).last().suggestion)
    }
    val actions = listOf(known, unrelated).associate { (SERVICE to it.item.name) to setOf("$pkg.SYNC") }
    val matched = ComponentSdkDetector.detect(mapOf(SERVICE to listOf(known, unrelated)), host, actions)
    assertEquals(SdkEvidence.CUSTOM_ACTION, matched.getValue(SERVICE).last().suggestion?.evidence)
  }

  @Test
  fun genericPathRequiresCorroborationAndActionsStayScopedToTheComponentType() {
    val base = "cn.example.android.service"
    val known = row("$base.First", "One", ":tracking")
    val unknown = row("$base.Other")
    assertNull(detect(known, row("$base.Second", "One"), unknown).last().suggestion)
    assertEquals(SdkEvidence.PRIVATE_PROCESS, detect(known, row("$base.Other", process = ":tracking")).last().suggestion?.evidence)
    val actions = listOf(known, unknown).associate { (SERVICE to it.item.name) to setOf("$base.SYNC") }
    val result = ComponentSdkDetector.detect(mapOf(SERVICE to listOf(known, unknown), ACTIVITY to listOf(unknown)), host, actions)
    assertNull(result.getValue(ACTIVITY).single().suggestion)
    assertEquals(SdkEvidence.CUSTOM_ACTION, result.getValue(SERVICE).last().suggestion?.evidence)
  }

  @Test
  fun conflictingRulesAndWeakNamespacesNeverInfer() {
    val conflict = detect(row("$pkg.First", "One"), row("$pkg.Second", "One"), row("$pkg.Third", "Two"), row("$pkg.Other"))
    assertTrue(conflict.all { it.suggestion == null })
    for (prefix in listOf("com.vendor", "com.vendor.android.sdk", "a.b.c.d", ".internal.photo", "$host.analytics", "com.vendor.analytics2.x")) {
      val rows = detect(row("$prefix.A", "A"), row("$prefix.B", "A"), row("$prefix.C"))
      assertNull(rows.last().suggestion, message = prefix)
    }
  }

  @Test
  fun renamedHostIsExcludedWithoutBlockingSiblingProducts() {
    val main = (1..9).map { row("com.vendor.android.store.install.Service$it") }
    val sdk = (1..3).map { row("com.vendor.android.maps.core.Service$it") }
    val rows = detect(*(main + sdk).toTypedArray())
    assertTrue(rows.take(main.size).all { it.suggestion == null })
    assertTrue(rows.takeLast(sdk.size).all { it.suggestion?.evidence == SdkEvidence.COMMON_PACKAGE })
    val small = ComponentSdkDetector.detect(
      mapOf(SERVICE to main.take(3)),
      host,
      emptyMap(),
      "com.vendor.android.store.launch.StoreApp"
    )
    assertTrue(small.getValue(SERVICE).all { it.suggestion == null })
  }

  @Test
  fun groupsLeadSinglesAndLocalizedCollisionsDoNotMerge() {
    val single = row("A", "First")
    val one = row("B", "Shared")
    val two = row("C", "Shared")
    val differentIcon = two.copy(rule = requireNotNull(two.rule).copy(icon = AndroidRuleIcon(7, false)))
    val possible = detect(row("$pkg.A"), row("$pkg.B"), row("$pkg.C"))
    val list = listOf(single, one, differentIcon, row("Other")) + possible
    val grouped = list.groupBySdk()
    assertEquals(listOf(0, 1, 0, 1, 2, null, null), grouped.map { it.group?.index })
    assertEquals("First", grouped[5].rule?.label)
    val alternatives = mapOf(requireNotNull(one.rule) to "One", requireNotNull(differentIcon.rule) to "Two")
    val separate = list.groupBySdk(alternatives)
    assertEquals(listOf(0, 1, 2, null, null, null, null), separate.map { it.group?.index })
    val a = row("$pkg.A", "Shared")
    val b = row("$pkg.B", "Shared")
    val conflict = ComponentSdkDetector.detect(
      mapOf(SERVICE to listOf(a, b, row("$pkg.C"))),
      host,
      emptyMap(),
      otherLabels = mapOf(requireNotNull(a.rule) to "One", requireNotNull(b.rule) to "Two")
    )
    assertNull(conflict.getValue(SERVICE).last().suggestion)
  }

  @Test
  fun groupingIsLazySharedAcrossTabsAndIsolatedBySnapshot() = runBlocking {
    val service = row("$pkg.One", "Common")
    val activity = row("$pkg.Two", "Common")
    val rows = mapOf(SERVICE to listOf(service, row("$pkg.Other")), ACTIVITY to listOf(activity))
    var lookups = 0
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun alternateLabels(rules: Set<RuleInfo>): Map<RuleInfo, String> {
        lookups++
        return rules.associateWith { "Alternative" }
      }
    }
    fun snapshot() = SdkGroupingSource(catalog, rows) { labels ->
      SdkGroupingSource.Result(ComponentSdkDetector.detect(rows, host, emptyMap(), otherLabels = labels), labels)
    }
    val source = snapshot()
    assertNull(source.resolve(SERVICE, emptyList()))
    assertEquals(0, lookups)
    val initial = requireNotNull(source.resolve(SERVICE, rows.getValue(SERVICE)))
    assertEquals(SdkEvidence.MULTIPLE_MATCHES, initial.rows.getValue(SERVICE).last().suggestion?.evidence)
    assertTrue(initial === source.resolve(ACTIVITY, rows.getValue(ACTIVITY)))
    assertEquals(1, lookups)
    assertTrue(initial !== snapshot().resolve(SERVICE, rows.getValue(SERVICE)))
    assertEquals(2, lookups)
  }

  @Test
  fun unknownNamespaceNeedsThreeDistinctNamesAndTwoVisibleRows() {
    val items = listOf("A", "B", "C").map { row("$pkg.$it") }
    assertTrue(detect(items[0], items[1], items[1]).all { it.suggestion == null })
    val result = detect(*items.toTypedArray())
    val subset = result.take(2).groupBySdk()
    assertEquals(pkg, subset.first().group?.label)
    assertEquals(2, subset.first().group?.count)
    assertNull(subset.first().group?.rule)
    assertNull(result.take(1).groupBySdk().single().group)
  }
}
