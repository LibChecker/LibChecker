package com.absinthe.libchecker.domain.settings.presentation

import android.content.Intent
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.api.bean.GetAppUpdateInfo
import com.absinthe.libchecker.domain.app.update.AppUpdateChannel
import com.absinthe.libchecker.domain.app.update.AppUpdateInstallResult
import com.absinthe.libchecker.domain.rules.CloudRulesChecks
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.settings.model.GetUpdatesDialogState
import com.absinthe.libchecker.domain.settings.model.LocalePreferenceDisplayData
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.utils.ShizukuManager
import java.util.Locale
import kotlin.time.Clock
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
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
  private val credentials: GitHubCredentialsRepository
) : ViewModel() {
  val monitorPermissionGranted = MutableStateFlow(false)

  fun requestMonitorPermission(code: Int) {
    lateinit var listener: ShizukuManager.ListenerHandle
    listener = ShizukuManager.registerRequestPermissionResultListener { request, grant ->
      if (request != code) return@registerRequestPermissionResultListener
      listener.close()
      monitorPermissionGranted.value = grant == PackageManager.PERMISSION_GRANTED
    }
    addCloseable("monitorPermission", AutoCloseable { listener.close() })
    ShizukuManager.requestPermission(code)
  }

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
  internal val ruleChecks = currentChecks.asStateFlow()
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
    return settingsWorkflow.setApkAnalysisEnabled(enabled)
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

  fun selectDarkMode(darkMode: String): Int {
    return settingsWorkflow.selectDarkMode(darkMode)
  }

  fun selectLocale(localeTag: String): Locale {
    return settingsWorkflow.selectLocale(localeTag)
  }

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

  fun buildLocalePreferenceData(
    entries: List<CharSequence>,
    entryValues: List<CharSequence>,
    selectedTag: String?
  ): LocalePreferenceDisplayData {
    return settingsWorkflow.buildLocalePreferenceData(
      entries = entries,
      entryValues = entryValues,
      selectedTag = selectedTag
    )
  }

  suspend fun buildLogShareIntent(): Result<Intent?> {
    return settingsWorkflow.buildLogShareIntent()
  }

  fun buildInstalledAppsExportFileName(timestampMillis: Long = Clock.System.now().toEpochMilliseconds()): String {
    return settingsWorkflow.buildInstalledAppsExportFileName(timestampMillis)
  }
}

data class AppUpdateInfoResult(
  val channel: AppUpdateChannel,
  val updateInfo: GetAppUpdateInfo?
)
