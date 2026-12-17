package com.absinthe.libchecker.domain.snapshot.backup.ui

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.net.toUri
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.backup.presentation.SnapshotBackupViewModel
import com.absinthe.libchecker.domain.snapshot.backup.presentation.SnapshotBackupViewModel.BackupState
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotArchiveBackupResult
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotRestorePlan
import com.absinthe.libchecker.domain.snapshot.backup.usecase.buildSnapshotBackupFileName
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.ui.preference.model.PreferenceItemGroupPosition
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.utils.extensions.launchDocument
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.view.app.PreferenceActionSheetView
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class SnapshotBackupBottomSheetDialogFragment : BaseBottomSheetViewDialogFragment<PreferenceActionSheetView>() {

  private val viewModel: SnapshotBackupViewModel by viewModel()
  private var displayedConfirmation: SnapshotBackupViewModel.RestoreConfirmation? = null
  private var confirmationDialog: AlertDialog? = null
  private var backupChoice: AlertDialog? = null
  private var loadingDialog: AlertDialog? = null
  private val pickedUris = mutableSetOf<Uri>()
  private val pendingRestoreUris = ArrayDeque<Uri>()
  private var activeRestoreUri: Uri? = null

  private val backupResultLauncher =
    registerForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
      if (uri == null) viewModel.cancelBackupRequest(BackupState.Picking) else viewModel.backup(uri)
    }

  private val databaseBackupResultLauncher =
    registerForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
      if (uri == null) viewModel.cancelBackupRequest(BackupState.Picking) else viewModel.createDatabaseBackup(uri)
    }

  private val restoreResultLauncher =
    registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
      uri?.let { enqueueRestoreUri(it, requireLaunchUri = false) }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val savedRestoreUris = savedInstanceState?.getStringArrayList(STATE_RESTORE_URIS)
    if (savedRestoreUris == null) {
      arguments?.getString(ARG_RESTORE_URI)?.toUri()?.let {
        enqueueRestoreUri(it, requireLaunchUri = true)
      }
    } else {
      savedInstanceState.getStringArrayList(STATE_PICKED_URIS)?.mapTo(pickedUris, String::toUri)
      savedRestoreUris
        .asSequence()
        .map(String::toUri)
        .take(MAX_PENDING_RESTORE_URIS)
        .forEach(pendingRestoreUris::addLast)
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    val restoreUris = ArrayList<String>(pendingRestoreUris.size)
    pendingRestoreUris.mapTo(restoreUris, Uri::toString)
    outState.putStringArrayList(STATE_RESTORE_URIS, restoreUris)
    outState.putStringArrayList(STATE_PICKED_URIS, pickedUris.mapTo(ArrayList(), Uri::toString))
    super.onSaveInstanceState(outState)
  }

  override fun initRootView(): PreferenceActionSheetView {
    return PreferenceActionSheetView(requireContext(), R.string.album_item_backup_restore_title).apply {
      addAction(
        key = "snapshot_backup",
        iconRes = R.drawable.ic_backup_two_tone,
        titleRes = R.string.album_backup_summary,
        summaryRes = R.string.album_backup_sheet_backup_description,
        groupPosition = PreferenceItemGroupPosition.FIRST
      ) {
        requestBackup()
      }

      addAction(
        key = "snapshot_restore",
        iconRes = R.drawable.ic_restore,
        titleRes = R.string.album_restore_from_file,
        summaryRes = R.string.album_restore_auto_detect_summary,
        groupPosition = PreferenceItemGroupPosition.LAST
      ) {
        launchRestorePicker()
      }
    }
  }

  override fun init() {
    maxPeekHeightPercentage = 0.82f
    isInitialLandscapeExpansionEnabled = false
    activeRestoreUri = when (val restore = viewModel.uiState.value.restore) {
      is SnapshotBackupViewModel.RestoreState.Running -> restore.uri
      is SnapshotBackupViewModel.RestoreState.Completed -> restore.uri
      SnapshotBackupViewModel.RestoreState.Idle -> null
    }
    consumePendingRestoreUri()
  }

  fun restoreFromLaunchUri(uri: Uri) {
    enqueueRestoreUri(uri, requireLaunchUri = true)
  }

  private fun enqueueRestoreUri(uri: Uri, requireLaunchUri: Boolean) {
    if (requireLaunchUri && !viewModel.shouldRestoreFromLaunchUri(uri)) {
      Timber.w("Ignoring unsupported snapshot restore URI")
      return
    }
    if (
      uri == activeRestoreUri ||
      pendingRestoreUris.contains(uri) ||
      pendingRestoreUris.size >= MAX_PENDING_RESTORE_URIS
    ) {
      Timber.w("Ignoring duplicate or excess snapshot restore URI")
      return
    }
    if (!requireLaunchUri) pickedUris.add(uri)
    pendingRestoreUris.addLast(uri)
    if (view != null && activeRestoreUri == null) {
      consumePendingRestoreUri()
    }
  }

  private fun consumePendingRestoreUri() {
    if (!viewModel.uiState.value.idle) return
    val uri = takeNextPendingSnapshotRestoreRequest(
      pendingRestoreUris = pendingRestoreUris,
      activeRestoreUri = activeRestoreUri
    ) ?: return
    activeRestoreUri = uri
    viewModel.restoreBackup(uri, fromPicker = pickedUris.remove(uri))
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.uiState.collect(::renderOperation)
      }
    }
  }

  private fun renderOperation(state: SnapshotBackupViewModel.UiState) {
    if (state.loading) showLoadingDialog() else dismissLoadingDialog()
    if (state.backup == BackupState.Choosing) {
      if (backupChoice == null) showBackupChoice()
    } else {
      backupChoice?.dismiss()
      backupChoice = null
    }
    if (state.backup is BackupState.CreateArchive) {
      launchBackupPicker(state.backup, state.backup.fileName)
    }
    if (displayedConfirmation !== state.confirmation) {
      confirmationDialog?.dismiss()
      confirmationDialog = null
      displayedConfirmation = state.confirmation
      state.confirmation?.let { request ->
        val database = request.plan == SnapshotRestorePlan.DatabaseBackup
        val action = if (database) R.string.album_replace_database else R.string.album_merge_archive
        val message = if (database) R.string.album_replace_database_message else R.string.album_merge_archive_message
        confirmationDialog = BaseAlertDialogBuilder(requireContext())
          .setMessage(message)
          .setPositiveButton(action) { _, _ -> request.respond(true) }
          .setNegativeButton(android.R.string.cancel) { _, _ -> request.respond(false) }
          .setOnCancelListener { request.respond(false) }
          .show()
      }
    }
    (state.backup as? BackupState.Completed)?.let { completed ->
      viewModel.consumeBackupResult(completed)
      showBackupResult(completed.result)
    }
    (state.restore as? SnapshotBackupViewModel.RestoreState.Completed)?.let { completed ->
      activeRestoreUri = null
      viewModel.consumeRestoreResult(completed)
      showRestoreResult(completed.result)
    }
    if (state.idle) consumePendingRestoreUri()
  }

  private fun showBackupChoice() {
    fun cancel() = viewModel.cancelBackupRequest(BackupState.Choosing)
    backupChoice = BaseAlertDialogBuilder(requireContext())
      .setTitle(R.string.album_backup)
      .setMessage(R.string.album_backup_scope_message)
      .setPositiveButton(R.string.album_backup_scope_database) { _, _ ->
        launchBackupPicker(BackupState.Choosing, buildSnapshotBackupFileName("sqlite3"), database = true)
      }
      .setNeutralButton(R.string.album_backup_scope_archive) { _, _ ->
        launchBackupPicker(BackupState.Choosing, buildSnapshotBackupFileName("lcss"))
      }
      .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
      .setOnCancelListener { cancel() }
      .show()
  }

  override fun onDestroyView() {
    backupChoice?.dismiss()
    backupChoice = null
    confirmationDialog?.dismiss()
    confirmationDialog = null
    displayedConfirmation = null
    loadingDialog?.dismiss()
    loadingDialog = null
    super.onDestroyView()
  }

  private fun requestBackup() {
    if (Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) {
      viewModel.onLocalBackupRequested()
    } else {
      context?.showToast("External storage is not writable")
    }
  }

  private fun launchBackupPicker(expected: BackupState, fileName: String, database: Boolean = false) {
    if (!viewModel.beginBackupPicker(expected)) return
    val launcher = if (database) databaseBackupResultLauncher else backupResultLauncher
    val launched = runCatching { launcher.launchDocument(requireContext(), fileName) }.getOrElse {
      Timber.e(it)
      context?.showToast("Document API not working")
      false
    }
    if (!launched) viewModel.cancelBackupRequest(BackupState.Picking)
  }

  private fun launchRestorePicker() {
    if (!viewModel.uiState.value.idle) return
    runCatching {
      restoreResultLauncher.launchDocument(requireContext(), "*/*")
    }.onFailure {
      Timber.e(it)
      context?.showToast("Document API not working")
    }
  }

  private fun showBackupResult(result: SnapshotBackupViewModel.BackupResult) {
    when (result) {
      is SnapshotBackupViewModel.BackupResult.Database -> {
        Timber.d("success: ${result.result.success}, message: ${result.result.message}, exitCode: ${result.result.exitCode}")
        if (result.result.success) {
          showBackupResultDialog(getString(R.string.album_backup_database_detail))
        } else {
          context?.showToast("Backup file error")
        }
      }

      is SnapshotBackupViewModel.BackupResult.Archive -> when (val archive = result.result) {
        is SnapshotArchiveBackupResult.Success ->
          showBackupResultDialog(getString(R.string.album_backup_detail, archive.itemCount))

        SnapshotArchiveBackupResult.Empty -> context?.showToast(R.string.snapshot_no_snapshot)

        SnapshotArchiveBackupResult.Failed -> context?.showToast("Backup file error")
      }

      SnapshotBackupViewModel.BackupResult.Failed -> context?.showToast("Backup file error")
    }
  }

  private fun showRestoreResult(result: SnapshotBackupViewModel.RestoreBackupResult) {
    when (result) {
      SnapshotBackupViewModel.RestoreBackupResult.Cancelled -> Unit

      SnapshotBackupViewModel.RestoreBackupResult.Failed -> showRestoreFailure()

      is SnapshotBackupViewModel.RestoreBackupResult.DatabaseBackup -> {
        if (result.success) {
          context?.let { it.showToast(it.getString(R.string.album_database_restored)) }
        } else {
          showRestoreFailure()
        }
      }

      is SnapshotBackupViewModel.RestoreBackupResult.ArchiveBackup -> {
        val summary = result.summary
        if (summary == null) showRestoreFailure() else showRestoreResultDialog(summary)
      }
    }
  }

  private fun showRestoreFailure() {
    context?.let { it.showToast(it.getString(R.string.album_restore_failed)) }
  }

  private fun showLoadingDialog() {
    if (loadingDialog?.isShowing == true) return
    loadingDialog?.dismiss()
    loadingDialog = activity?.let(UiUtils::createLoadingDialog)?.also { it.show() }
  }

  private fun dismissLoadingDialog() {
    loadingDialog?.dismiss()
    loadingDialog = null
  }

  private fun showRestoreResultDialog(
    summary: SnapshotBackupViewModel.ArchiveRestoreSummary
  ) {
    val fragmentContext = context ?: return
    BaseAlertDialogBuilder(fragmentContext)
      .setTitle(R.string.album_restore)
      .setView(buildRestoreResultView(fragmentContext, summary))
      .setPositiveButton(android.R.string.ok) { _, _ -> }
      .setCancelable(true)
      .show()
  }

  private fun buildRestoreResultView(
    context: Context,
    summary: SnapshotBackupViewModel.ArchiveRestoreSummary
  ): View {
    val totalCount = summary.items.sumOf { it.count }
    val onSurfaceVariant =
      context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
    val bodyMedium =
      context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceBodyMedium)
    val titleSmall =
      context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceTitleSmall)
    val labelLarge =
      context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceLabelLarge)

    return ScrollView(context).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      addView(
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(24.dp, 4.dp, 24.dp, 0)
          addView(
            AppCompatTextView(context).apply {
              setTextAppearance(bodyMedium)
              setTextColor(onSurfaceVariant)
              text = context.getString(
                R.string.album_restore_result_summary,
                totalCount,
                summary.items.size
              )
            }
          )
          summary.items.forEachIndexed { index, item ->
            addView(
              buildRestoreResultRow(
                context = context,
                item = item,
                titleTextAppearance = titleSmall,
                countTextAppearance = labelLarge,
                countTextColor = onSurfaceVariant
              ).apply {
                updateLayoutParams<LinearLayout.LayoutParams> {
                  topMargin = if (index == 0) 16.dp else 12.dp
                }
              }
            )
          }
        }
      )
    }
  }

  private fun buildRestoreResultRow(
    context: Context,
    item: SnapshotBackupViewModel.ArchiveRestoreSummaryItem,
    titleTextAppearance: Int,
    countTextAppearance: Int,
    countTextColor: Int
  ): View {
    return LinearLayout(context).apply {
      gravity = Gravity.CENTER_VERTICAL
      orientation = LinearLayout.HORIZONTAL
      layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
      )
      addView(
        AppCompatTextView(context).apply {
          layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f
          )
          ellipsize = TextUtils.TruncateAt.END
          maxLines = 1
          setTextAppearance(titleTextAppearance)
          text = item.formattedTimestamp
        }
      )
      addView(
        AppCompatTextView(context).apply {
          layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
          ).also {
            it.marginStart = 16.dp
          }
          gravity = Gravity.END
          setTextAppearance(countTextAppearance)
          setTextColor(countTextColor)
          setTypeface(typeface, Typeface.BOLD)
          text = context.getString(R.string.album_restore_result_item_count, item.count)
        }
      )
    }
  }

  private fun showBackupResultDialog(message: CharSequence) {
    val fragmentContext = context ?: return
    BaseAlertDialogBuilder(fragmentContext)
      .setTitle(R.string.album_backup)
      .setMessage(message)
      .setPositiveButton(android.R.string.ok) { _, _ -> }
      .setCancelable(true)
      .show()
  }

  companion object {
    private const val ARG_RESTORE_URI = "restore_uri"
    private const val STATE_PICKED_URIS = "picked_restore_uris"
    private const val STATE_RESTORE_URIS = "restore_uri_states"
    private const val MAX_PENDING_RESTORE_URIS = 1

    fun newInstance(restoreUri: Uri? = null): SnapshotBackupBottomSheetDialogFragment {
      return SnapshotBackupBottomSheetDialogFragment().apply {
        arguments = Bundle().apply {
          restoreUri?.let { putString(ARG_RESTORE_URI, it.toString()) }
        }
      }
    }
  }
}

internal fun <T> takeNextPendingSnapshotRestoreRequest(
  pendingRestoreUris: ArrayDeque<T>,
  activeRestoreUri: T?
): T? {
  if (activeRestoreUri != null) {
    return null
  }
  return pendingRestoreUris.removeFirstOrNull()
}
