package com.absinthe.libchecker.data.statistics

import android.content.Context
import android.content.ContextWrapper
import android.util.AtomicFile
import android.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.api.request.AndroidDistributionRequest
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.statistics.chart.source.showBarData
import com.absinthe.libchecker.domain.statistics.chart.usecase.GetAndroidDistributionUseCase
import com.github.mikephil.charting.charts.BarChart
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CachedAndroidDistributionRepositoryInstrumentedTest {
  private val target = InstrumentationRegistry.getInstrumentation().targetContext
  private val name = "distribution-test-${Uuid.random()}"
  private val directory = File(target.cacheDir, name)
  private val context = object : ContextWrapper(target) {
    override fun getFilesDir() = directory
  }
  private val file = File(directory, "rules/android_distribution.json")
  private val preferences = target.getSharedPreferences(name, Context.MODE_PRIVATE)
  private val timestampKey = Constants.PREF_DISTRIBUTION_UPDATE_TIMESTAMP
  private val published = listOf(
    AndroidDistribution("Example", "17", 37, 0.42, "", listOf(AndroidDistribution.DescriptionBlock("", "Last updated: 2025-01-01")))
  )

  @After
  fun cleanup() {
    directory.deleteRecursively()
    target.deleteSharedPreferences(name)
  }

  private fun repository(load: suspend () -> List<AndroidDistribution>) = CachedAndroidDistributionRepository(
    context,
    object : AndroidDistributionRequest {
      override suspend fun requestDistribution() = load()
    },
    preferences
  )

  @Test
  fun expiredCacheSurvivesInterruptedWriteAndOfflineRefreshWithOriginalDate() = runBlocking {
    assertEquals(published, repository { published }.getDistribution())
    preferences.edit().putLong(timestampKey, 1L).commit()
    // Simulate termination after startWrite, before finishWrite or failWrite.
    AtomicFile(file).startWrite().use { it.write("[".encodeToByteArray()) }

    val offline = repository { throw IOException("offline") }
    val distribution = GetAndroidDistributionUseCase(offline)()
    withContext(Dispatchers.Main) {
      val chart = BarChart(ContextThemeWrapper(target, R.style.AppTheme))
      chart.showBarData(distribution)
      val data = requireNotNull(chart.data)
      assertEquals(1, data.entryCount)
      assertEquals(published.single().distributionPercentage.toFloat(), data.yMax, 0f)
    }
    assertEquals(published, distribution.distributions)
    assertEquals("2025-01-01", distribution.lastUpdateTime)
    assertEquals(1L, preferences.getLong(timestampKey, 0))
    assertEquals(published, repository { emptyList() }.getDistribution())
    assertEquals(1L, preferences.getLong(timestampKey, 0))
  }

  @Test
  fun corruptCurrentCacheGetsFetchedAgainAndSurvivesReopen() = runBlocking {
    assertTrue(file.parentFile!!.mkdirs())
    preferences.edit().putLong(timestampKey, System.currentTimeMillis()).commit()
    val calls = AtomicInteger()
    val repo = repository {
      calls.incrementAndGet()
      published
    }
    val badBlocks = """[{"name":"X","version":"1","apiLevel":1,"distributionPercentage":1,"url":"","descriptionBlocks":[null]}]"""
    val damagedFiles = listOf("{truncated", "[null]", "[]", badBlocks)
    for (damaged in damagedFiles) {
      file.writeText(damaged)
      assertEquals(published, repo.getDistribution())
    }
    val reopened = repository {
      calls.incrementAndGet()
      throw IOException("offline")
    }
    assertEquals(published, reopened.getDistribution())
    assertEquals(damagedFiles.size, calls.get())
  }

  @Test
  fun failedCacheWriteDoesNotMarkRefreshSuccessful() = runBlocking {
    assertTrue(directory.mkdirs())
    file.parentFile!!.writeText("blocks cache writes")
    val calls = AtomicInteger()
    val repo = repository {
      calls.incrementAndGet()
      published
    }
    assertEquals(published, repo.getDistribution())
    assertEquals(0L, preferences.getLong(timestampKey, 0))
    assertTrue(file.parentFile!!.delete())
    assertEquals(published, repo.getDistribution())
    assertEquals(2, calls.get())
    assertTrue(preferences.getLong(timestampKey, 0) > 1)
  }

  private fun concurrentReadTest(block: suspend CoroutineScope.() -> Unit) = runBlocking {
    withTimeout(15_000, block)
  }

  @Test
  fun waitingReadersShareOfflineFallbackAndNextOpenRetries() = concurrentReadTest {
    assertEquals(published, repository { published }.getDistribution())
    preferences.edit().putLong(timestampKey, 1L).commit()
    val updated = listOf(published.single().copy(version = "18"))
    val calls = AtomicInteger()
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val repo = repository {
      if (calls.incrementAndGet() == 1) {
        started.complete(Unit)
        release.await()
        throw IOException("offline")
      }
      updated
    }
    withContext(Dispatchers.IO) {
      val first = async { repo.getDistribution() }
      started.await()
      val second = async(start = CoroutineStart.UNDISPATCHED) { repo.getDistribution() }
      release.complete(Unit)
      assertEquals(published, first.await())
      assertEquals(published, second.await())
    }
    assertEquals(1, calls.get())
    assertEquals(1L, preferences.getLong(timestampKey, 0))
    assertEquals(updated, repo.getDistribution())
    assertEquals(2, calls.get())
    assertTrue(preferences.getLong(timestampKey, 0) > 1)
  }

  @Test
  fun waitingReaderCanRefreshAfterFirstReaderIsCancelled() = concurrentReadTest {
    val started = CompletableDeferred<Unit>()
    val calls = AtomicInteger()
    val repo = repository {
      if (calls.incrementAndGet() == 1) {
        started.complete(Unit)
        awaitCancellation()
      }
      published
    }
    val first = async { repo.getDistribution() }
    started.await()
    val waiting = async(start = CoroutineStart.UNDISPATCHED) { repo.getDistribution() }
    first.cancelAndJoin()
    assertEquals(published, waiting.await())
    assertEquals(2, calls.get())
  }

  @Test
  fun concurrentReadersFetchOnceAndCancelledFetchLeavesNoTimestamp() = concurrentReadTest {
    assertNull(repository { throw IOException("offline") }.getDistribution())
    val started = CompletableDeferred<Unit>()
    val cancel = async {
      repository {
        started.complete(Unit)
        awaitCancellation()
      }.getDistribution()
    }
    started.await()
    cancel.cancelAndJoin()
    assertEquals(0L, preferences.getLong(timestampKey, 0))

    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val calls = AtomicInteger()
    val repo = repository {
      calls.incrementAndGet()
      entered.complete(Unit)
      release.await()
      published
    }
    val first = async { repo.getDistribution() }
    entered.await()
    val second = async(start = CoroutineStart.UNDISPATCHED) { repo.getDistribution() }
    release.complete(Unit)
    assertEquals(published, first.await())
    assertEquals(published, second.await())
    assertEquals(1, calls.get())
    assertTrue(preferences.getLong(timestampKey, 0) > 1)
  }
}
