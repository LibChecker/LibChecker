package com.absinthe.libchecker.domain.rules

interface CloudRulesRepository {
  suspend fun getLocalVersion(): Int

  suspend fun getVersionInfo(): CloudRulesUpdatePlan?

  suspend fun update(plan: CloudRulesUpdatePlan): Int
}

data class CloudRulesUpdatePlan(
  val localVersion: Int,
  val url: String,
  val manifest: RuleBundleManifest
) {
  val remoteVersion: Int get() = manifest.dataVersion
}
