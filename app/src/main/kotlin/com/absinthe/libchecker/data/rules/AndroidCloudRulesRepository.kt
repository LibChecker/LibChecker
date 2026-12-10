package com.absinthe.libchecker.data.rules

import android.content.Context
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.utils.DownloadUtils
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AndroidCloudRulesRepository(
  context: Context,
  request: CloudRuleBundleRequest? = null,
  private val settings: RuleSettingsRepository = GlobalRuleSettingsRepository()
) : CloudRulesRepository {

  private val appContext = context.applicationContext
  private val request by lazy { request ?: ApiManager.create<CloudRuleBundleRequest>() }

  private val updateMutex = Mutex()

  override suspend fun getLocalVersion(): Int = withContext(Dispatchers.IO) {
    RulesRepository.getLocalVersion(appContext)
  }

  override suspend fun getVersionInfo(): CloudRulesUpdatePlan? {
    val root = ApiManager.rulesV5Root(settings.remoteRepository)
    val manifest = request.requestV5Manifest(root + "manifest.json") ?: return null
    return CloudRulesUpdatePlan(getLocalVersion(), root + manifest.androidArtifact().path, manifest)
  }

  override suspend fun update(plan: CloudRulesUpdatePlan): Int = withContext(Dispatchers.IO) {
    updateMutex.withLock {
      val current = RulesRepository.getLocalVersion(appContext)
      if (current >= plan.remoteVersion) return@withLock current
      val archive = File.createTempFile("rules-v5-", ".zip", appContext.cacheDir)
      try {
        DownloadUtils.download(plan.url, archive, plan.manifest.androidArtifact().size)
        currentCoroutineContext().ensureActive()
        RulesRepository.installBundle(appContext, plan.manifest, archive)
      } finally {
        archive.delete()
      }
    }
  }
}
