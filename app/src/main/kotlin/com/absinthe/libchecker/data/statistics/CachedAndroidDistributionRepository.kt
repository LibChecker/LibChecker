package com.absinthe.libchecker.data.statistics

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.api.request.AndroidDistributionRequest
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.statistics.chart.repository.AndroidDistributionRepository
import com.absinthe.libchecker.utils.DateUtils
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.squareup.moshi.Types
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

class CachedAndroidDistributionRepository(
  context: Context,
  private val request: AndroidDistributionRequest = ApiManager.create(),
  preferences: SharedPreferences = SPUtils.sp
) : AndroidDistributionRepository {
  private var updateTimestamp: Long by SPDelegates(Constants.PREF_DISTRIBUTION_UPDATE_TIMESTAMP, 0L, preferences)
  private val localFile = AtomicFile(File(context.filesDir, "rules/android_distribution.json"))

  @Volatile
  private var currentRead = Read()
  private val adapter = JsonUtil.moshi.adapter<List<AndroidDistribution>>(
    Types.newParameterizedType(List::class.java, AndroidDistribution::class.java)
  )

  override suspend fun getDistribution(): List<AndroidDistribution>? {
    val read = currentRead
    return read.mutex.withLock {
      if (currentRead === read) {
        read.result = withContext(Dispatchers.IO) { readDistribution() }
        // Existing waiters keep this result, including an offline fallback. Later opens can retry.
        currentRead = Read()
      }
      read.result
    }
  }

  private suspend fun readDistribution(): List<AndroidDistribution>? {
    val cached = runCatching {
      adapter.fromJson(localFile.readFully().decodeToString())?.validated()
    }.getOrElseRecoverable {
      if (it !is FileNotFoundException) Timber.w(it)
      null
    }
    if (cached != null && DateUtils.isTimestampThisMonth(updateTimestamp)) return cached

    val distributions = runCatching {
      request.requestDistribution().validated()
    }.getOrElseRecoverable {
      Timber.w(it)
      return cached
    }
    currentCoroutineContext().ensureActive()
    runCatching {
      val bytes = adapter.toJson(distributions).encodeToByteArray()
      val stream = localFile.startWrite()
      try {
        stream.write(bytes)
        localFile.finishWrite(stream)
      } catch (failure: Throwable) {
        localFile.failWrite(stream)
        throw failure
      }
      // AtomicFile can log a rename failure without throwing.
      check(localFile.readFully().contentEquals(bytes)) { "Failed to publish Android distribution" }
      updateTimestamp = System.currentTimeMillis()
    }.getOrElseRecoverable { Timber.w(it) }
    return distributions
  }

  private fun List<AndroidDistribution?>.validated(): List<AndroidDistribution> = requireNoNulls().also { rows ->
    require(rows.isNotEmpty()) { "Empty Android distribution" }
    for (row in rows) {
      val blocks: List<AndroidDistribution.DescriptionBlock?> = row.descriptionBlocks
      require(null !in blocks) { "Null Android distribution description block" }
    }
  }

  private class Read {
    val mutex = Mutex()
    var result: List<AndroidDistribution>? = null
  }
}
