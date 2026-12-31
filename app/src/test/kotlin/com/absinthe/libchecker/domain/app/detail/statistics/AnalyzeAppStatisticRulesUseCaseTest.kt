package com.absinthe.libchecker.domain.app.detail.statistics

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticComparisonOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticEvidence
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetsSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticIconSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateValue
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticSource
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticTitleSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AnalyzeAppStatisticRulesUseCaseTest {

  private val flutterQuery = StatisticArtifactQuery.NativeLibrary("libflutter.so")
  private val securityPasteQuery = StatisticArtifactQuery.DexClasses(
    listOf(
      StatisticDexClassQuery(
        name = StatisticStringPattern(
          operator = StatisticStringOperator.EQUAL,
          value = "Lcom/os/widget/SecurityPasteView;"
        )
      )
    )
  )
  private var selectedStatistics = listOf(
    predicateDefinition("builtin.local", StatisticSource.BUILTIN),
    predicateDefinition("official.flutter", StatisticSource.OFFICIAL),
    facetsDefinition()
  )
  private val batches = mutableListOf<Set<StatisticArtifactQuery>>()
  private var unreadable = false
  private var analyzedPackageName: String? = null
  private val useCase = AnalyzeAppStatisticRulesUseCase(
    catalogRepository = object : StatisticCatalogRepository {
      override suspend fun getSelectedStatistics(): List<StatisticDefinition> = selectedStatistics

      override suspend fun getAvailableStatistics(): List<StatisticDefinition> = selectedStatistics

      override suspend fun refreshAvailableStatistics(): List<StatisticDefinition>? = selectedStatistics

      override fun getSelectedStatisticIds(availableStatistics: List<StatisticDefinition>): List<String> = selectedStatistics.map { it.id }

      override fun setSelectedStatisticIds(ids: List<String>) = Unit
    },
    evidenceRepository = object : StatisticEvidenceRepository {
      override fun matchesAll(
        item: AppListEntry,
        queries: Set<StatisticArtifactQuery>,
        checkCancellation: () -> Unit
      ): Nothing = error("Single-app analysis must use the analysis source")

      override fun matchesAll(
        source: AnalysisSource,
        queries: Set<StatisticArtifactQuery>,
        onProgress: (Int) -> Unit,
        checkCancellation: () -> Unit
      ): Map<StatisticArtifactQuery, Boolean> {
        batches += queries
        analyzedPackageName = source.info.packageName
        onProgress(50)
        onProgress(100)
        if (unreadable) return emptyMap()
        return queries.associateWith { query ->
          query == flutterQuery || query == securityPasteQuery
        }
      }
    }
  )

  @Test
  fun `analyzes selected official rules in chart order once per required stage`() = runBlocking {
    val progress = mutableListOf<Int>()

    val result = useCase(AnalysisSource.Archive(packageInfo()), progress::add)

    assertEquals(listOf("official.flutter", "official.itgsa"), result.map { it.definition.id })
    assertTrue(result[0].matched)
    assertEquals(emptyList<String>(), result[0].matchedFacetIds)
    assertTrue(result[1].matched)
    assertEquals(listOf("security-paste-view"), result[1].matchedFacetIds)
    assertEquals(2, batches.size)
    assertEquals(setOf(flutterQuery), batches.first())
    assertEquals(2, batches.last().size)
    assertTrue(batches.last().all { it is StatisticArtifactQuery.DexClasses })
    assertEquals("com.example.app", analyzedPackageName)
    assertEquals(0, progress.first())
    assertEquals(100, progress.last())
    assertTrue(progress.zipWithNext().all { (previous, next) -> previous <= next })
  }

  @Test
  fun `returns empty without scanning when chart has no selected online rules`() = runBlocking {
    selectedStatistics = listOf(predicateDefinition("builtin.local", StatisticSource.BUILTIN))
    val progress = mutableListOf<Int>()

    val result = useCase(AnalysisSource.Archive(packageInfo()), progress::add)

    assertTrue(result.isEmpty())
    assertTrue(batches.isEmpty())
    assertEquals(listOf(0, 100), progress)
  }

  @Test
  fun `reports unmatched when a predicate has no matching evidence`() = runBlocking {
    selectedStatistics = listOf(
      predicateDefinition(
        id = "official.target-sdk",
        source = StatisticSource.OFFICIAL,
        predicate = StatisticPredicateSpec(
          matchedTitle = title("Modern"),
          unmatchedTitle = title("Legacy"),
          evidence = StatisticEvidence.TARGET_SDK,
          operator = StatisticComparisonOperator.GREATER_THAN_OR_EQUAL,
          value = StatisticPredicateValue(integer = 36)
        )
      )
    )

    val result = useCase(AnalysisSource.Archive(packageInfo()))

    assertFalse(result.single().matched)
  }

  @Test
  fun `sorts matched rules before unmatched rules while preserving group order`() = runBlocking {
    selectedStatistics = listOf(
      predicateDefinition(
        id = "official.unmatched-first",
        source = StatisticSource.OFFICIAL,
        predicate = targetSdkPredicate(36)
      ),
      predicateDefinition("official.matched-first", StatisticSource.OFFICIAL),
      predicateDefinition(
        id = "official.unmatched-second",
        source = StatisticSource.OFFICIAL,
        predicate = targetSdkPredicate(37)
      ),
      facetsDefinition()
    )

    val result = useCase(AnalysisSource.Archive(packageInfo()))

    assertEquals(
      listOf(
        "official.matched-first",
        "official.itgsa",
        "official.unmatched-first",
        "official.unmatched-second"
      ),
      result.map { it.definition.id }
    )
  }

  @Test
  fun `reports whether selected online rules are available`() = runBlocking {
    assertTrue(useCase.hasSelectedRules())

    selectedStatistics = listOf(predicateDefinition("builtin.local", StatisticSource.BUILTIN))

    assertFalse(useCase.hasSelectedRules())
  }

  @Test
  fun `metadata previews cannot match negative conditions or query installed evidence`() = runBlocking {
    assertTrue(useCase(AnalysisSource.Preview(packageInfo())).isEmpty())
    assertTrue(batches.isEmpty())
  }

  @Test fun decisiveSdkAndNativeHitsSkipDexAcrossDefinitions() = runBlocking {
    val native = StatisticConditionSpec(
      evidence = StatisticEvidence.NATIVE_LIBRARY,
      operator = StatisticComparisonOperator.CONTAINS,
      value = StatisticPredicateValue(string = flutterQuery.name)
    )
    val dex = checkNotNull(facetsDefinition().calculation.facets).items.first().condition
    val sdk = StatisticConditionSpec(
      evidence = StatisticEvidence.TARGET_SDK,
      operator = StatisticComparisonOperator.GREATER_THAN_OR_EQUAL,
      value = StatisticPredicateValue(integer = 35)
    )
    fun rule(id: String, condition: StatisticConditionSpec) = predicateDefinition(
      id,
      StatisticSource.OFFICIAL,
      StatisticPredicateSpec(title("yes"), title("no"), condition = condition)
    )
    selectedStatistics = listOf(
      rule("sdk", StatisticConditionSpec(any = listOf(dex, sdk))),
      rule("native", StatisticConditionSpec(any = listOf(dex, native))),
      rule("again", native)
    )
    val results = useCase(AnalysisSource.Archive(packageInfo()))
    assertEquals(listOf("sdk", "native", "again"), results.map { it.definition.id })
    assertTrue(results.all { it.matched })
    assertEquals(listOf(setOf<StatisticArtifactQuery>(flutterQuery)), batches)
  }

  @Test fun failedEvidenceDoesNotTurnIntoAMatchUnderNot() = runBlocking {
    unreadable = true
    val dex = checkNotNull(facetsDefinition().calculation.facets).items.first().condition
    val predicate = StatisticPredicateSpec(title("yes"), title("no"), condition = StatisticConditionSpec(not = dex))
    selectedStatistics = listOf(predicateDefinition("not", StatisticSource.OFFICIAL, predicate), facetsDefinition())
    val results = useCase(AnalysisSource.Archive(packageInfo()))
    assertEquals(2, results.size)
    assertTrue(results.all { it.unknown && !it.matched && it.matchedFacetIds.isEmpty() })
    assertEquals(1, batches.size)
  }

  private fun packageInfo() = PackageInfo().apply {
    packageName = "com.example.app"
    applicationInfo = ApplicationInfo().apply {
      targetSdkVersion = 35
      sourceDir = "/tmp/example.apk"
    }
  }

  private fun predicateDefinition(
    id: String,
    source: StatisticSource,
    predicate: StatisticPredicateSpec = StatisticPredicateSpec(
      matchedTitle = title("Flutter apps"),
      unmatchedTitle = title("Other apps"),
      evidence = StatisticEvidence.NATIVE_LIBRARY,
      operator = StatisticComparisonOperator.CONTAINS,
      value = StatisticPredicateValue(string = flutterQuery.name)
    )
  ) = StatisticDefinition(
    id = id,
    revision = 1,
    source = source,
    title = title(id),
    icon = StatisticIconSpec(asset = "icons/example.svg"),
    calculation = StatisticCalculationSpec(
      kind = StatisticCalculationKind.PREDICATE,
      predicate = predicate
    )
  )

  private fun targetSdkPredicate(minimum: Long) = StatisticPredicateSpec(
    matchedTitle = title("Modern"),
    unmatchedTitle = title("Legacy"),
    evidence = StatisticEvidence.TARGET_SDK,
    operator = StatisticComparisonOperator.GREATER_THAN_OR_EQUAL,
    value = StatisticPredicateValue(integer = minimum)
  )

  private fun facetsDefinition() = StatisticDefinition(
    id = "official.itgsa",
    revision = 1,
    source = StatisticSource.OFFICIAL,
    title = title("ITGSA"),
    icon = StatisticIconSpec(asset = "icons/itgsa.svg"),
    calculation = StatisticCalculationSpec(
      kind = StatisticCalculationKind.FACETS,
      facets = StatisticFacetsSpec(
        matchedTitle = title("ITGSA apps"),
        unmatchedTitle = title("Other apps"),
        items = listOf(
          StatisticFacetSpec(
            id = "voip-service-kit",
            title = title("VoIP Service Kit"),
            condition = StatisticConditionSpec(
              evidence = StatisticEvidence.DEX_CLASS,
              operator = StatisticComparisonOperator.CONTAINS_ANY,
              value = StatisticPredicateValue(
                dexClasses = listOf(
                  StatisticDexClassQuery(
                    name = StatisticStringPattern(
                      operator = StatisticStringOperator.STARTS_WITH,
                      value = "Lcom/voip/service/"
                    )
                  )
                )
              )
            )
          ),
          StatisticFacetSpec(
            id = "security-paste-view",
            title = title("Security Paste View"),
            condition = StatisticConditionSpec(
              evidence = StatisticEvidence.DEX_CLASS,
              operator = StatisticComparisonOperator.CONTAINS_ANY,
              value = StatisticPredicateValue(dexClasses = securityPasteQuery.queries)
            )
          )
        )
      )
    )
  )

  private fun title(value: String) = StatisticTitleSpec(
    translations = mapOf("en" to value)
  )
}
