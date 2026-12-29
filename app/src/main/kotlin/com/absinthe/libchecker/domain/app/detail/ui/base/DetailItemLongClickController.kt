package com.absinthe.libchecker.domain.app.detail.ui.base

import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.domain.app.detail.action.DetailItemLongClickActions
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.presentation.DetailDialogActions
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.domain.app.detail.ui.dialog.ELFDetailDialogFragment
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.integrations.ComponentBlocker
import com.absinthe.libchecker.integrations.anywhere.AnywhereManager
import com.absinthe.libchecker.integrations.monkeyking.ShareCmpInfo
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.navigation.launchLibReferencePage
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.reverseStrikeThroughAnimation
import com.absinthe.libchecker.utils.extensions.startStrikeThroughAnimation
import com.absinthe.libchecker.utils.showToast
import java.util.EnumMap
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

class DetailItemLongClickController(
  private val fragment: Fragment,
  private val viewModel: DetailDialogActions,
  private val adapter: LibStringAdapter,
  private val packageName: String,
  private val type: Int,
  private val detailItemResolver: DetailItemResolver
) {
  private val blockedComponents by lazy(LazyThreadSafetyMode.NONE) {
    EnumMap<ComponentBlocker, List<ShareCmpInfo.Component>>(ComponentBlocker::class.java)
  }

  fun onLongClick(item: LibStringItemChip, position: Int) {
    val context = fragment.requireContext()
    val owner = viewModel.analysisId
    val actionMap = mutableMapOf<Int, () -> Unit>()
    val arrayAdapter = ArrayAdapter<String>(context, android.R.layout.simple_list_item_1)
    val actions = viewModel.buildDetailItemLongClickActions(
      item = item,
      packageName = packageName,
      detailType = type
    )

    addCopyAction(arrayAdapter, actionMap, actions)
    addElfActions(arrayAdapter, actionMap, item, actions)
    addReferenceAction(arrayAdapter, actionMap, actions)
    addProviderPermissionAction(arrayAdapter, actionMap, actions)
    addIntegrationActions(arrayAdapter, actionMap, actions, position)

    BaseAlertDialogBuilder(context)
      .setAdapter(arrayAdapter) { _, which ->
        if (owner == viewModel.analysisId) actionMap[which]?.invoke()
      }
      .show()
  }

  private fun addCopyAction(
    arrayAdapter: ArrayAdapter<String>,
    actionMap: MutableMap<Int, () -> Unit>,
    actions: DetailItemLongClickActions
  ) {
    val context = fragment.requireContext()
    arrayAdapter.add(fragment.getString(android.R.string.copy))
    actionMap[arrayAdapter.count - 1] = {
      context.copyToClipboard(actions.copyText)
    }
  }

  private fun addElfActions(
    arrayAdapter: ArrayAdapter<String>,
    actionMap: MutableMap<Int, () -> Unit>,
    item: LibStringItemChip,
    actions: DetailItemLongClickActions
  ) {
    if (!actions.elfExtractAvailable) {
      return
    }

    arrayAdapter.add(fragment.getString(com.absinthe.libchecker.R.string.lib_detail_elf_extract))
    actionMap[arrayAdapter.count - 1] = {
      if (!viewModel.extractNativeLibrary(item.item)) fragment.context?.showToast(R.string.package_operation_busy)
    }

    actions.elfInfo?.let { elfInfo ->
      arrayAdapter.add(fragment.getString(com.absinthe.libchecker.R.string.lib_detail_elf_info))
      actionMap[arrayAdapter.count - 1] = {
        ELFDetailDialogFragment.newInstance(
          packageName = elfInfo.packageName,
          elfPath = elfInfo.elfPath,
          apkName = elfInfo.apkName,
          ruleIcon = elfInfo.ruleIcon
        ).show(fragment.childFragmentManager, ELFDetailDialogFragment::class.java.name)
      }
    }
  }

  private fun addReferenceAction(
    arrayAdapter: ArrayAdapter<String>,
    actionMap: MutableMap<Int, () -> Unit>,
    actions: DetailItemLongClickActions
  ) {
    val reference = actions.reference ?: return

    arrayAdapter.add(fragment.getString(com.absinthe.libchecker.R.string.tab_lib_reference_statistics))
    actionMap[arrayAdapter.count - 1] = {
      fragment.activity?.launchLibReferencePage(reference.refName, reference.label, reference.type, null)
    }
  }

  private fun addProviderPermissionAction(
    arrayAdapter: ArrayAdapter<String>,
    actionMap: MutableMap<Int, () -> Unit>,
    actions: DetailItemLongClickActions
  ) {
    if (!actions.providerPermissionAvailable) {
      return
    }

    arrayAdapter.add(fragment.getString(R.string.lib_detail_permission_providers))
    actionMap[arrayAdapter.count - 1] = {
      fragment.showPermissionProviders(actions.componentName, detailItemResolver)
    }
  }

  private fun addIntegrationActions(
    arrayAdapter: ArrayAdapter<String>,
    actionMap: MutableMap<Int, () -> Unit>,
    actions: DetailItemLongClickActions,
    position: Int
  ) {
    if (!actions.integrationsAvailable) {
      return
    }

    for (blocker in ComponentBlocker.entries) {
      if (!blocker.supported) continue

      val context = fragment.requireContext()
      val components = blockedComponents.getOrPut(blocker) { blocker.query(context, actions.packageName) }
      // MonkeyKing compares the original name for the menu. Both providers expect full names on write.
      val menuName = blocker.menuName(actions.componentName, actions.fullComponentName)
      val shouldBlock = components.none { it.name == menuName }
      arrayAdapter.add(fragment.getString(if (shouldBlock) blocker.blockTitle else blocker.unblockTitle))
      actionMap[arrayAdapter.count - 1] = {
        blocker.setBlocked(context, actions.packageName, actions.fullComponentName, type, shouldBlock)
        val updated = blocker.query(context, actions.packageName)
        blockedComponents[blocker] = updated
        animateTvTitle(position, shouldBlock && updated.any { it.name == actions.fullComponentName })
      }
    }
    addAnywhereAction(arrayAdapter, actionMap, actions)
  }

  private fun addAnywhereAction(
    arrayAdapter: ArrayAdapter<String>,
    actionMap: MutableMap<Int, () -> Unit>,
    actions: DetailItemLongClickActions
  ) {
    if (type != ACTIVITY || !AnywhereManager.isSupportInteraction) {
      return
    }

    arrayAdapter.add(fragment.getString(com.absinthe.libchecker.R.string.integration_anywhere_menu_editor))
    actionMap[arrayAdapter.count - 1] = {
      AnywhereManager.launchActivityEditor(
        fragment.requireContext(),
        actions.packageName,
        actions.fullComponentName
      )
    }
  }

  private fun animateTvTitle(position: Int, shouldTurnToDisable: Boolean) {
    (adapter.getViewByPosition(position, android.R.id.title) as? TextView)?.run {
      if (shouldTurnToDisable) startStrikeThroughAnimation() else reverseStrikeThroughAnimation()
    }
  }
}

internal fun Fragment.showPermissionProviders(permissionName: String, resolver: DetailItemResolver) = viewLifecycleOwner.lifecycleScope.launch {
  val context = requireContext()
  val scan = coroutineContext.job
  val loading = UiUtils.createLoadingDialog(requireActivity()).apply {
    setCancelable(true)
    setCanceledOnTouchOutside(false)
    setOnCancelListener { scan.cancel() }
    show()
  }
  val items = try {
    resolver.getPermissionProviders(permissionName).also { if (!loading.isShowing) return@launch }
  } catch (_: PackageListLoadException) {
    if (loading.isShowing) context.showToast(R.string.package_list_load_failed)
    return@launch
  } finally {
    loading.dismiss()
  }
  if (items.isEmpty()) {
    context.showToast(R.string.lib_detail_permission_providers_empty)
  } else {
    activity?.launchLibReferencePage(
      refName = permissionName,
      refLabel = getString(R.string.lib_detail_permission_providers),
      refType = com.absinthe.libchecker.annotation.PROVIDER,
      refList = items.map { "${it.packageName}|${it.providerName}" }.toTypedArray()
    )
  }
}
