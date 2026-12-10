package com.absinthe.libchecker.data.statistics

import android.content.Context
import android.content.SharedPreferences
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.api.request.AndroidDistributionRequest
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.statistics.chart.repository.AndroidDistributionRepository
import com.absinthe.libchecker.utils.DateUtils
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.toJson
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

class CachedAndroidDistributionRepository(
  context: Context,
  private val request: AndroidDistributionRequest = ApiManager.create(),
  preferences: SharedPreferences = SPUtils.sp
) : AndroidDistributionRepository {
  private var updateTimestamp: Long by SPDelegates(Constants.PREF_DISTRIBUTION_UPDATE_TIMESTAMP, 0L, preferences)
  private val localFile = File(File(context.filesDir, "rules"), DISTRIBUTION_FILE_NAME)

  override suspend fun getDistribution(): List<AndroidDistribution>? = withContext(Dispatchers.IO) {
    runCatching {
      if (!localFile.exists() || !DateUtils.isTimestampThisMonth(updateTimestamp)) {
        val response = request.requestDistribution()
        localFile.parentFile?.mkdirs()
        localFile.writeText(response.toJson().orEmpty())
        updateTimestamp = System.currentTimeMillis()
        return@withContext response
      }

      localFile.readText().fromJson<List<AndroidDistribution>>(
        List::class.java,
        AndroidDistribution::class.java
      )
    }.onFailure {
      if (it is CancellationException) throw it
      Timber.w(it)
    }.getOrNull()
  }

  private companion object {
    const val DISTRIBUTION_FILE_NAME = "android_distribution.json"
  }
}
