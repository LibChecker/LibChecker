package com.absinthe.libchecker.domain.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.api.bean.GetAppUpdateInfo
import com.absinthe.libchecker.domain.app.update.AppUpdateChannel
import com.absinthe.libchecker.domain.app.update.AppUpdateInstallResult
import com.absinthe.libchecker.domain.rules.CloudRulesChecks
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.settings.model.GetUpdatesDialogState
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.domain.settings.repository.SettingsPlatform
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SettingsViewModel(
  private val settingsWorkflow: SettingsWorkflow,
  private val credentials: GitHubCredentialsRepository,
  private val platform: SettingsPlatform
) : ViewModel() {
  private val monitorGrant = MutableStateFlow(false)
  val monitorPermissionGranted = monitorGrant.asStateFlow()

  fun requestMonitorPermission() {
    addCloseable("monitorPermission", platform.requestMonitorPermission { monitorGrant.value = it })
  }

  fun consumeMonitorGrant() = monitorGrant.compareAndSet(true, false)

  var githubApiToken: String
    get() = credentials.token
    set(value) {
      credentials.token = value
    }

  val appearance get() = settingsWorkflow.appearance
  val appearanceValues = settingsWorkflow.appearanceValues
  val legacySnapshotDetail get() = settingsWorkflow.legacySnapshotDetail

  fun setLegacySnapshotDetail(enabled: Boolean) = settingsWorkflow.setLegacySnapshotDetail(enabled)

  fun setAmoledTheme(enabled: Boolean) = settingsWorkflow.setAmoledTheme(enabled)
  fun setBlurDesign(enabled: Boolean) = settingsWorkflow.setBlurDesign(enabled)
  fun setFloatingNavBar(enabled: Boolean) = settingsWorkflow.setFloatingNavBar(enabled)
  fun setColorfulRuleIcon(enabled: Boolean) = settingsWorkflow.setColorfulRuleIcon(enabled)

  private val _respStateFlow: MutableSharedFlow<AppUpdateInfoResult> = MutableSharedFlow()
  val respStateFlow: SharedFlow<AppUpdateInfoResult> = _respStateFlow.asSharedFlow()
  private val _updateBadgeVisible = MutableStateFlow(false)
  val updateBadgeVisible: StateFlow<Boolean> = _updateBadgeVisible.asStateFlow()
  private val currentChecks = MutableStateFlow(newRuleChecks())
  val ruleChecks = currentChecks.asStateFlow()
  private var requestUpdateJob: Job? = null
  private var checkUpdateJob: Job? = null

  fun requestUpdate(channel: AppUpdateChannel) {
    requestUpdateJob?.cancel()
    requestUpdateJob = viewModelScope.launch(Dispatchers.IO) {
      _respStateFlow.emit(
        AppUpdateInfoResult(
          channel = channel,
          updateInfo = settingsWorkflow.requestUpdateInfo(channel)
        )
      )
    }
  }

  private fun newRuleChecks() = CloudRulesChecks(
    viewModelScope,
    settingsWorkflow.activeRuleVersion,
    settingsWorkflow::getCloudRulesVersionInfo
  )

  fun checkForUpdates() {
    if (checkUpdateJob?.isActive == true) {
      return
    }
    checkUpdateJob = viewModelScope.launch(Dispatchers.IO) {
      _updateBadgeVisible.value = settingsWorkflow.hasAvailableAppUpdate()
    }
  }

  suspend fun installUpdate(url: String): AppUpdateInstallResult {
    return settingsWorkflow.installUpdate(url)
  }

  fun setApkAnalysisEnabled(enabled: Boolean): Result<Unit> {
    return platform.setApkAnalysisEnabled(enabled)
  }

  fun selectRemoteRulesRepository(repository: String) {
    settingsWorkflow.selectRemoteRulesRepository(repository)
    currentChecks.value = newRuleChecks()
  }

  suspend fun getCloudRulesLocalVersion(): Int {
    return settingsWorkflow.getCloudRulesLocalVersion()
  }

  private var pendingRulesUpdate: Deferred<Result<Int>>? = null

  fun updateCloudRules(plan: CloudRulesUpdatePlan) {
    if (pendingRulesUpdate != null) return
    pendingRulesUpdate = viewModelScope.async {
      runCatching { settingsWorkflow.updateCloudRules(plan) }
    }
  }

  suspend fun awaitRulesUpdate(): Result<Int>? {
    val update = pendingRulesUpdate ?: return null
    val result = update.await()
    if (pendingRulesUpdate === update) pendingRulesUpdate = null
    return result
  }

  fun selectDarkMode(darkMode: String) = settingsWorkflow.selectDarkMode(darkMode)

  fun selectLocale(localeTag: String) = settingsWorkflow.selectLocale(localeTag)

  fun setSnapshotKeepRule(rule: String) {
    settingsWorkflow.setSnapshotKeepRule(rule)
  }

  fun buildGetUpdatesDialogState(): GetUpdatesDialogState {
    return settingsWorkflow.buildGetUpdatesDialogState()
  }

  fun getLibReferenceThreshold(): Int {
    return settingsWorkflow.getLibReferenceThreshold()
  }

  fun setLibReferenceThreshold(threshold: Int) = viewModelScope.launch {
    settingsWorkflow.setLibReferenceThreshold(threshold)
  }

  suspend fun logShareUri(): Result<String?> = platform.logShareUri()
}

data class AppUpdateInfoResult(
  val channel: AppUpdateChannel,
  val updateInfo: GetAppUpdateInfo?
)
