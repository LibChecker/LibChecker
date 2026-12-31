package com.absinthe.libchecker.data.rules

import android.content.Context
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.api.InFlight
import com.absinthe.libchecker.api.SourceRace
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.utils.download
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

class AndroidCloudRulesRepository(
  context: Context,
  private val request: CloudRuleBundleRequest,
  private val settings: RuleSettingsRepository = GlobalRuleSettingsRepository(),
  private val race: SourceRace = SourceRace(),
  private val client: OkHttpClient = ApiManager.okHttpClient
) : CloudRulesRepository {

  private val appContext = context.applicationContext

  private val updateMutex = Mutex()

  override suspend fun getLocalVersion(): Int = withContext(Dispatchers.IO) {
    RulesRepository.getLocalVersion(appContext)
  }

  private val checks = InFlight<List<String>, CloudRulesUpdatePlan>()

  override suspend fun getVersionInfo(): CloudRulesUpdatePlan? {
    val roots = ApiUrls.rulesSources(settings.remoteRepository, data = true)
    return checks.get(roots) { checkVersion(roots) }
  }

  private suspend fun checkVersion(roots: List<String>): CloudRulesUpdatePlan {
    val local = getLocalVersion()
    val (url, manifest) = race.fetch<Pair<String, RuleBundleManifest>>(roots, version = { it.second.dataVersion }) { root ->
      val manifest = request.requestV5Manifest(ApiUrls.file(root, "manifest.json")) ?: throw NetworkFailure.InvalidResponse()
      if (manifest.dataVersion < local) throw NetworkFailure.InvalidResponse()
      val artifact = try {
        manifest.androidArtifact()
      } catch (failure: IllegalArgumentException) {
        throw NetworkFailure.InvalidResponse(failure)
      } catch (failure: NoSuchElementException) {
        throw NetworkFailure.InvalidResponse(failure)
      }
      ApiUrls.file(root, artifact.path) to manifest
    }
    return CloudRulesUpdatePlan(getLocalVersion(), url, manifest)
  }

  override suspend fun update(plan: CloudRulesUpdatePlan): Int = withContext(Dispatchers.IO) {
    updateMutex.withLock {
      val current = RulesRepository.getLocalVersion(appContext)
      if (current >= plan.remoteVersion) return@withLock current
      val archive = File.createTempFile("rules-v5-", ".zip", appContext.cacheDir)
      try {
        val artifact = plan.manifest.androidArtifact()
        val urls = ApiUrls.rulesSources(settings.remoteRepository, data = true).map { ApiUrls.file(it, artifact.path) }
        val ordered = if (plan.url == urls[1]) listOf(urls[1], urls[0], urls[2]) else urls
        race.download(client, ordered, archive, artifact.size, artifact.sha256)
        currentCoroutineContext().ensureActive()
        RulesRepository.installBundle(appContext, plan.manifest, archive)
      } finally {
        archive.delete()
      }
    }
  }
}
