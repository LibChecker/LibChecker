package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.database.entity.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.database.entity.FeatureScanStatus
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.repository.KotlinVersionRepository
import com.absinthe.libchecker.domain.statistics.chart.usecase.BuildFeatureFlagChartDataUseCase.Kind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureEvidenceChartTest {
  private val pending = List(1_000) { LCItem("app$it", "app", "1", 1, 0, 0, false, 0, -1, 35, 0) }

  @Test fun uninitializedRowsAreNeverMatchesOrVersionScanCandidates() = runBlocking {
    for (kind in Kind.entries) {
      val data = requireNotNull(BuildFeatureFlagChartDataUseCase()(BuildFeatureFlagChartDataUseCase.Request(pending, kind, true)))
      assertTrue(data.matched.isEmpty())
      assertTrue(data.unmatched.isEmpty())
      assertEquals(pending, data.unknown)
    }
    val detailed = BuildDetailedKotlinChartDataUseCase(object : KotlinVersionRepository {
      override suspend fun getVersion(packageName: String): String = error("No evidence for $packageName")
    })
    assertEquals(listOf(KotlinVersionChartGroup(null, pending)), detailed(pending, true) {})
  }

  @Test fun partialAndRestoredMasksPreservePositiveEvidenceWithoutInventingNegatives() = runBlocking {
    val update = FeatureUpdate("limited", 1, 1, Features.KOTLIN_USED, FeatureScanStatus.BUDGET_EXHAUSTED)
    val limited = pending[0].copy(features = update.storedFlags)
    val restored = pending[1].copy(features = (1 shl 28) or Features.JETPACK_COMPOSE)
    val retry = pending[2].copy(features = update.copy(status = FeatureScanStatus.RETRY).storedFlags)
    val complete = pending[3].copy(features = CURRENT_FEATURE_SCAN)
    val rows = listOf(limited, restored, retry, complete)
    suspend fun groups(kind: Kind) = requireNotNull(BuildFeatureFlagChartDataUseCase()(BuildFeatureFlagChartDataUseCase.Request(rows, kind, true)))
    assertEquals(FeatureFlagChartData(listOf(limited, retry), listOf(complete), listOf(restored)), groups(Kind.Kotlin))
    assertEquals(FeatureFlagChartData(listOf(restored), listOf(complete), listOf(limited, retry)), groups(Kind.JetpackCompose))
    assertEquals(listOf(limited, complete), groups(Kind.AppBundle).unmatched)
  }
}
