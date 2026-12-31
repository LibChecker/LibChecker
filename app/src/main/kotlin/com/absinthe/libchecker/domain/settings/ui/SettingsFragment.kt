package com.absinthe.libchecker.domain.settings.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.TwoStatePreference
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.URLManager
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.settings.repository.MonitorIntroPreferences
import com.absinthe.libchecker.services.BadgeTouch
import com.absinthe.libchecker.services.ComponentMonitorService
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.ShizukuManager
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.isRepeatedClick
import com.absinthe.libchecker.utils.extensions.openUrlInBrowser
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import timber.log.Timber

class SettingsFragment : BaseSettingsFragment() {
  override val preferencesResource = R.xml.settings
  private val appSync: AppListSyncCoordinator by activityViewModel()

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun bindComponentMonitor() {
    val toggle = requireNotNull(findPreference<TwoStatePreference>("componentMonitor"))
    val intro: MonitorIntroPreferences by inject()
    val tag = MonitorIntroDialogFragment::class.java.name
    childFragmentManager.setFragmentResultListener(tag, viewLifecycleOwner) { _, _ ->
      intro.confirmed = true
      runCatching { startMonitor() }.onFailure { Toasty.showShort(requireContext(), R.string.component_monitor_error) }
    }
    toggle.setOnPreferenceChangeListener { _, enabled ->
      runCatching {
        when {
          enabled != true -> requireContext().stopService(monitorIntent())

          intro.confirmed -> startMonitor()

          !childFragmentManager.isStateSaved && childFragmentManager.findFragmentByTag(tag) == null ->
            MonitorIntroDialogFragment().showNow(childFragmentManager, tag)

          else -> Unit
        }
      }.onFailure { Toasty.showShort(requireContext(), R.string.component_monitor_error) }
      false
    }
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          settingsViewModel.monitorPermissionGranted.collect {
            if (!settingsViewModel.consumeMonitorGrant()) return@collect
            runCatching { startMonitor() }.onFailure { Toasty.showShort(requireContext(), R.string.component_monitor_error) }
          }
        }
        ComponentMonitorService.status(requireContext()).collect { status ->
          toggle.isChecked = status != null
          toggle.summary = getText(status ?: R.string.component_monitor_summary)
          rebindVisiblePreference(toggle)
        }
      }
    }
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun monitorIntent() = Intent(requireContext(), ComponentMonitorService::class.java)

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun startMonitor() {
    val context = requireContext()
    when (ShizukuManager.getAvailability(minVersion = 12)) {
      ShizukuManager.Availability.NotRunning -> {
        if (ShizukuManager.isManagerMissing()) {
          BaseAlertDialogBuilder(context)
            .setTitle(R.string.component_monitor)
            .setMessage(R.string.component_monitor_install_shizuku)
            .setPositiveButton(R.string.download_shizuku) { _, _ ->
              context.openUrlInBrowser(URLManager.SHIZUKU_DOWNLOAD)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        } else {
          Toasty.showShort(context, R.string.lib_detail_app_install_source_shizuku_unavailable_detail)
        }
      }

      ShizukuManager.Availability.LowVersion -> Toasty.showShort(context, R.string.lib_detail_app_install_source_shizuku_api_too_old)

      ShizukuManager.Availability.PermissionDenied -> settingsViewModel.requestMonitorPermission()

      ShizukuManager.Availability.Available -> {
        val intent = monitorIntent()
        if (OsUtils.atLeastR()) {
          val token = runCatching { BadgeTouch.hostToken(requireActivity().findViewById(android.R.id.content)) }.getOrNull()
          intent.putExtras(Bundle().apply { putBinder(ComponentMonitorService.HOST, token) })
        }
        context.startForegroundService(intent)
      }
    }
  }

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    findPreference<Preference>(APPEARANCE_PREFERENCE_KEY)?.bindDebouncedClick {
      (parentFragment as SettingsContainerFragment).openAppearance()
    }
    findPreference<TwoStatePreference>(Constants.PREF_APK_ANALYTICS)?.apply {
      setOnPreferenceChangeListener { _, newValue ->
        settingsViewModel.setApkAnalysisEnabled(newValue as Boolean).onFailure { e ->
          Timber.e(e)
          Toasty.showShort(requireContext(), e.toString())
        }
        recordPreferenceEvent(Constants.PREF_APK_ANALYTICS, newValue)
        true
      }
    }
    findPreference<ListPreference>(Constants.PREF_RULES_REPO)?.apply {
      summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
      setOnPreferenceChangeListener { _, newValue ->
        settingsViewModel.selectRemoteRulesRepository(newValue.toString())
        recordPreferenceEvent(Constants.PREF_RULES_REPO, newValue)
        true
      }
    }
    findPreference<ListPreference>(Constants.PREF_SNAPSHOT_KEEP)?.apply {
      summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
      setOnPreferenceChangeListener { _, newValue ->
        settingsViewModel.setSnapshotKeepRule(newValue.toString())
        true
      }
    }
    findPreference<Preference>(Constants.PREF_CLOUD_RULES)?.bindDebouncedClick {
      CloudRulesDialogFragment().show(
        childFragmentManager,
        CloudRulesDialogFragment::class.java.name
      )
      recordPreferenceEvent(Constants.PREF_CLOUD_RULES)
    }
    findPreference<Preference>(Constants.PREF_RELOAD_APPS)?.bindDebouncedClick {
      BaseAlertDialogBuilder(requireContext())
        .setTitle(R.string.dialog_title_reload_apps)
        .setMessage(R.string.dialog_subtitle_reload_apps)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          appSync.reloadApps()
          recordPreferenceEvent(Constants.PREF_RELOAD_APPS)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show()
    }

    findPreference<Preference>(Constants.PREF_EXPORT_LOG)?.bindDebouncedClick {
      lifecycleScope.launch {
        val logUri = settingsViewModel.logShareUri().getOrElse { e ->
          Timber.e(e)
          Toasty.showShort(requireContext(), e.toString())
          recordPreferenceEvent(Constants.PREF_EXPORT_LOG)
          return@launch
        } ?: return@launch

        runCatching {
          startActivity(Intent.createChooser(logShareIntent(logUri), getString(R.string.export_log)))
        }.onFailure { e ->
          Timber.e(e)
          Toasty.showShort(requireContext(), e.toString())
        }
        recordPreferenceEvent(Constants.PREF_EXPORT_LOG)
      }
    }

    findPreference<Preference>(Constants.PREF_EXPORT_APPS)?.bindDebouncedClick {
      ExportAppsDialogFragment().show(
        childFragmentManager,
        ExportAppsDialogFragment::class.java.name
      )
      recordPreferenceEvent(Constants.PREF_EXPORT_APPS)
    }

    findPreference<Preference>(Constants.PREF_ABOUT)?.apply {
      summary = "${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
      bindDebouncedClick { (parentFragment as SettingsContainerFragment).openAbout() }
    }
    findPreference<Preference>(Constants.PREF_GET_UPDATES)?.bindDebouncedClick {
      GetUpdatesDialogFragment().show(
        childFragmentManager,
        GetUpdatesDialogFragment::class.java.name
      )
      recordPreferenceEvent(Constants.PREF_GET_UPDATES)
    }
    findPreference<Preference>(Constants.PREF_GITHUB_API_TOKEN)?.let(::bindGitHubTokenPreference)
    findPreference<Preference>(Constants.PREF_TRANSLATION)?.bindClick {
      requireContext().openUrlInBrowser(URLManager.CROWDIN_PAGE)
    }
    findPreference<Preference>(Constants.PREF_HELP)?.bindClick {
      requireContext().openUrlInBrowser(URLManager.DOCS_PAGE)
    }
    findPreference<Preference>(Constants.PREF_RATE)?.bindClick {
      runCatching {
        startActivity(
          Intent(Intent.ACTION_VIEW).apply {
            data = URLManager.PLAY_STORE_DETAIL_PAGE.toUri()
          }
        )
        recordPreferenceEvent(Constants.PREF_RATE)
      }.getOrElse { e ->
        if (e !is ActivityNotFoundException) throw e
        Timber.e(e)
      }
    }
    findPreference<Preference>(Constants.PREF_TELEGRAM)?.bindClick {
      runCatching {
        startActivity(
          Intent(Intent.ACTION_VIEW, URLManager.TELEGRAM_GROUP.toUri())
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        recordPreferenceEvent(Constants.PREF_TELEGRAM)
      }.getOrElse { e ->
        if (e !is ActivityNotFoundException) throw e
        Timber.e(e)
      }
    }
    findPreference<TwoStatePreference>(Constants.PREF_ANONYMOUS_ANALYTICS)?.isVisible =
      !resources.getBoolean(R.bool.is_foss)

    bindInlinePreferenceClickListeners()
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    if (OsUtils.atLeastQ()) bindComponentMonitor()
    if (savedInstanceState == null) prepareVisiblePreferenceRows()
    settingsViewModel.updateBadgeVisible.onEach { visible ->
      showUpdateBadge(Constants.PREF_GET_UPDATES, visible)
    }.launchIn(viewLifecycleOwner.lifecycleScope)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        settingsViewModel.ruleChecks.collectLatest { checks ->
          checks.badgeVisible.collect { visible -> showUpdateBadge(Constants.PREF_CLOUD_RULES, visible) }
        }
      }
    }
  }

  private fun Preference.bindClick(action: () -> Unit) {
    setOnPreferenceClickListener { dispatchPreferenceClick(false, action) }
  }

  private fun Preference.bindDebouncedClick(action: () -> Unit) {
    setOnPreferenceClickListener {
      dispatchPreferenceClick(prefRecyclerView.isRepeatedClick(), action)
    }
  }

  private fun bindGitHubTokenPreference(preference: Preference) {
    updateGitHubTokenPreference(preference)
    preference.bindDebouncedClick {
      showGitHubTokenDialog(preference)
    }
  }

  private fun showGitHubTokenDialog(preference: Preference) {
    val tokenTextField = GitHubTokenTextFieldView(requireContext()).apply {
      layoutParams = fullWidthParams(FrameLayout::LayoutParams)
      token = settingsViewModel.githubApiToken
    }
    val container = FrameLayout(requireContext()).apply {
      setPadding(24.dp, 8.dp, 24.dp, 0)
      addView(tokenTextField)
    }

    BaseAlertDialogBuilder(requireContext())
      .setTitle(R.string.settings_github_token_dialog_title)
      .setMessage(R.string.settings_github_token_dialog_message)
      .setView(container)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        settingsViewModel.githubApiToken = tokenTextField.token
        updateGitHubTokenPreference(preference)
        recordPreferenceEvent(
          Constants.PREF_GITHUB_API_TOKEN,
          settingsViewModel.githubApiToken.isNotEmpty()
        )
      }
      .setNegativeButton(android.R.string.cancel, null)
      .setNeutralButton(R.string.settings_github_token_clear) { _, _ ->
        settingsViewModel.githubApiToken = String()
        updateGitHubTokenPreference(preference)
        recordPreferenceEvent(Constants.PREF_GITHUB_API_TOKEN, false)
      }
      .create()
      .show()
  }

  private fun updateGitHubTokenPreference(preference: Preference) {
    preference.summary = getString(
      if (settingsViewModel.githubApiToken.isBlank()) {
        R.string.settings_github_token_summary_not_set
      } else {
        R.string.settings_github_token_summary_set
      }
    )
    rebindVisiblePreference(preference)
  }

  override fun onResume() {
    super.onResume()
    settingsViewModel.checkForUpdates()
  }
}

internal fun logShareIntent(uri: String) = Intent(Intent.ACTION_SEND).apply {
  type = "text/plain"
  putExtra(Intent.EXTRA_STREAM, uri.toUri())
  addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
