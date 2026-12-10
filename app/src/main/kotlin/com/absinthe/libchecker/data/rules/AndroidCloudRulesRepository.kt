package com.absinthe.libchecker.data.rules

import android.content.Context
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesDownloadRequest
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesVersionInfo
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository

class AndroidCloudRulesRepository(
  context: Context,
  request: CloudRuleBundleRequest? = null,
  private val settings: RuleSettingsRepository = GlobalRuleSettingsRepository()
) : CloudRulesRepository {

  private val appContext = context.applicationContext
  private val request by lazy { request ?: ApiManager.create<CloudRuleBundleRequest>() }

  private var manifest: RuleBundleManifest? = null

  override suspend fun getLocalVersion(): Int = RulesRepository.getLocalVersion(appContext)

  override suspend fun getVersionInfo(): CloudRulesVersionInfo? {
    manifest = null
    val remote = request.requestV5Manifest(ApiManager.rulesV5Root(settings.remoteRepository) + "manifest.json")?.also { it.androidArtifact() } ?: return null
    manifest = remote
    return CloudRulesVersionInfo(getLocalVersion(), remote.dataVersion)
  }

  override fun getDownloadRequest(): CloudRulesDownloadRequest {
    val selected = checkNotNull(manifest)
    return CloudRulesDownloadRequest(
      url = ApiManager.rulesV5Root(settings.remoteRepository) + selected.androidArtifact().path,
      destination = RulesRepository.getDownloadFile(appContext),
      manifest = selected
    )
  }

  override fun installDownloadedRules(downloadRequest: CloudRulesDownloadRequest, remoteVersion: Int): Boolean {
    val selected = downloadRequest.manifest
    return selected.dataVersion == remoteVersion && RulesRepository.installBundle(appContext, selected, downloadRequest.destination)
  }

  override fun reinitializeRules() {
    RulesRepository.reinitialize()
  }
}
