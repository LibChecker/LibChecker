package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.api.bean.GetAppUpdateInfo
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.api.bean.RepoInfoResp
import com.absinthe.libchecker.data.rules.RuleBundleStore
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightCatalog
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightDefinition
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.rules.RuleBundleMetadata
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.snapshotDiffItem
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticBundle
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticEvidence
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticRemoteManifest
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticCatalogUseCase
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.toJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonCompatibilityTest {
  private fun fixture(name: String) = requireNotNull(javaClass.getResource("/json/$name.json")).readText().trim()

  @Test
  fun legacySnapshotFieldsRetainTheirWireRepresentation() {
    val items = listOf(LibStringItem("lib.so"), LibStringItem("中文", 9007199254740993L, "line\n\u2028\u2029"))
    assertEquals(items, SnapshotJsonLists.items.read(fixture("items")))
    assertEquals(fixture("items"), SnapshotJsonLists.items.write(items))
    val diff = snapshotDiffItem()
    assertEquals(diff, fixture("diff").fromJson<SnapshotDiffItem>())
    assertEquals(fixture("diff"), diff.toJson())
    val visit = RecentVisit("example", label = "Example")
    assertEquals(visit, fixture("visit").fromJson<RecentVisit>())
    assertEquals(fixture("visit"), visit.toJson())
  }

  @Test
  fun publishedDocumentsUseTheirOriginalFieldAndEnumNames() {
    val manifest = RuleBundleStore.parseManifest(fixture("rules"))
    assertEquals(50, manifest.dataVersion)
    assertEquals(manifest.metadata, fixture("metadata").fromJson<RuleBundleMetadata>())
    assertEquals(25, fixture("chartManifest").fromJson<StatisticRemoteManifest>()?.bundleVersion)
    val chart = requireNotNull(fixture("chart").fromJson<StatisticBundle>())
    assertEquals(StatisticEvidence.APPLICATION_ICON_TRAIT, chart.definitions.single().calculation.predicate?.evidence)
    assertTrue(ValidateStatisticCatalogUseCase()(chart).isEmpty())
    val definition = requireNotNull(fixture("definition").fromJson<LibraryInsightDefinition>())
    assertEquals("androidx_activity", definition.sdkId)
    assertEquals(definition.sdkId, fixture("sdk").fromJson<LibraryInsightCatalog>()?.entries?.first()?.sdkId)
    assertEquals("Flutter", fixture("detail").fromJson<LibDetailBean>()?.data?.first()?.data?.label)
    assertEquals(2955, fixture("update").fromJson<GetAppUpdateInfo>()?.app?.versionCode)
  }

  @Test
  fun additiveFieldsAreAllowedButInvalidValuesRemainInvalid() {
    val visit = """{"name":"example","label":null,"future":true}"""
    assertEquals(RecentVisit("example"), visit.fromJson<RecentVisit>())
    assertNull("""{"name":null}""".fromJson<RecentVisit>())
    assertNull("""{"name":"example","type":{}}""".fromJson<RecentVisit>())
    val unknown = fixture("chart").replace("application_icon_trait", "future_evidence")
    assertNull(unknown.fromJson<StatisticBundle>())
    val repo = """{"id":1,"pushed_at":"2026-01-01","owner":{"login":"test"}}"""
    assertEquals("2026-01-01", repo.fromJson<RepoInfoResp>()?.pushedAt)
    assertNull("""{"id":1}""".fromJson<RepoInfoResp>())
  }

  @Test
  fun componentNamesKeepLegacyEscaping() {
    assertEquals("""["?","😀","\u2028","\u2029"]""", SnapshotJsonLists.writeNames(listOf("\uD800", "😀", "\u2028", "\u2029")))
  }
}
