package com.absinthe.libchecker.domain.settings.presentation

import com.absinthe.libchecker.api.bean.GetAppUpdateInfo
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import com.absinthe.libchecker.domain.app.update.AppSelfUpdatePolicy
import com.absinthe.libchecker.domain.app.update.AppUpdateChannel
import com.absinthe.libchecker.domain.app.update.AppUpdateInstallResult
import com.absinthe.libchecker.domain.app.update.AppUpdateRepository
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.settings.model.GetUpdatesDialogState
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

class SettingsWorkflow(
  private val isDevVersion: Boolean,
  private val isFoss: Boolean,
  private val versionCode: Int,
  private val appUpdateRepository: AppUpdateRepository,
  private val appearanceSettingsRepository: AppearanceSettingsRepository,
  private val cloudRulesRepository: CloudRulesRepository,
  private val ruleSettingsRepository: RuleSettingsRepository,
  private val snapshotSettingsRepository: SnapshotSettingsRepository,
  private val libReferenceSettingsRepository: LibReferenceSettingsRepository
) {

  val appearance get() = appearanceSettingsRepository.appearance
  val appearanceValues get() = appearanceSettingsRepository.appearanceValues
  val legacySnapshotDetail get() = snapshotSettingsRepository.legacyDetail

  fun setLegacySnapshotDetail(enabled: Boolean) {
    snapshotSettingsRepository.setLegacyDetail(enabled)
  }

  fun setAmoledTheme(enabled: Boolean) {
    appearanceSettingsRepository.isAmoledTheme = enabled
  }

  fun setBlurDesign(enabled: Boolean) {
    appearanceSettingsRepository.isBlurDesign = enabled
  }

  fun setFloatingNavBar(enabled: Boolean) {
    appearanceSettingsRepository.isFloatingNavBar = enabled
  }

  fun setColorfulRuleIcon(enabled: Boolean) {
    appearanceSettingsRepository.colorfulRuleIcon = enabled
  }

  suspend fun requestUpdateInfo(channel: AppUpdateChannel): GetAppUpdateInfo? {
    return runCatching {
      appUpdateRepository.requestUpdateInfo(channel)
        .also { SharedDiagnostics.sink?.debug("requestUpdateSuccess: %s", it) }
    }.getOrElse { e ->
      if (e is CancellationException) throw e
      SharedDiagnostics.sink?.error(e, "requestUpdateFail")
      null
    }
  }

  suspend fun installUpdate(url: String): AppUpdateInstallResult {
    return appUpdateRepository.installUpdate(url)
  }

  suspend fun hasAvailableAppUpdate(): Boolean {
    if (!AppSelfUpdatePolicy.isSelfUpdateEnabled(isDevVersion)) {
      return false
    }
    return requestUpdateInfo(AppSelfUpdatePolicy.defaultUpdateChannel(isDevVersion))
      ?.appForFlavor(isFoss)?.versionCode
      ?.let { it > versionCode } == true
  }

  val activeRuleVersion get() = ruleSettingsRepository.activeRuleVersion

  fun selectRemoteRulesRepository(repository: String) {
    ruleSettingsRepository.selectRemoteRepository(repository)
  }

  suspend fun getCloudRulesVersionInfo(): CloudRulesUpdatePlan? = withContext(Dispatchers.IO) {
    cloudRulesRepository.getVersionInfo()
  }

  suspend fun getCloudRulesLocalVersion(): Int = withContext(Dispatchers.IO) {
    cloudRulesRepository.getLocalVersion()
  }

  suspend fun updateCloudRules(plan: CloudRulesUpdatePlan): Int = cloudRulesRepository.update(plan)

  fun selectDarkMode(darkMode: String) {
    appearanceSettingsRepository.darkMode = darkMode
  }

  fun selectLocale(localeTag: String) {
    appearanceSettingsRepository.localeTag = localeTag
  }

  fun setSnapshotKeepRule(rule: String) {
    snapshotSettingsRepository.keepRule = rule
  }

  fun buildGetUpdatesDialogState() = GetUpdatesDialogState.create(AppSelfUpdatePolicy.isSelfUpdateEnabled(isDevVersion))

  fun getLibReferenceThreshold(): Int {
    return libReferenceSettingsRepository.threshold
  }

  suspend fun setLibReferenceThreshold(threshold: Int) {
    libReferenceSettingsRepository.setThreshold(threshold.coerceIn(MIN_REFERENCE_THRESHOLD, MAX_REFERENCE_THRESHOLD))
  }

  private companion object {
    const val MIN_REFERENCE_THRESHOLD = 1
    const val MAX_REFERENCE_THRESHOLD = 50
  }
}
