package com.absinthe.libchecker.domain.app.detail.ui.base

import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.isComponentType
import com.absinthe.libchecker.domain.app.detail.action.DetailItemDialogRequest
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions.Click
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions.Hold
import com.absinthe.libchecker.domain.app.detail.model.LibStringAction
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.LibStringMetadataItemDisplay
import com.absinthe.libchecker.domain.app.detail.model.LibStringRenderState
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_TEXT
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.resource.AppResourcePreview
import com.absinthe.libchecker.domain.app.detail.resource.ResolveAppResourceValueUseCase
import com.absinthe.libchecker.domain.app.detail.resource.ResolveAppResourceValueUseCase.AppResourceValue
import com.absinthe.libchecker.domain.app.detail.ui.BaseAppDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.PermissionDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.SignatureDetailBSDFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.XmlBSDFragment
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.ui.base.BaseFragment
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/**
 * <pre>
 * author : Absinthe
 * time : 2020/11/27
 * </pre>
 */

const val EXTRA_TYPE = "EXTRA_TYPE"

abstract class BaseDetailFragment<T : ViewBinding> : BaseFragment<T>() {

  protected val viewModel: DetailViewModel by activityViewModel()
  private val appListSettingsRepository: AppListSettingsRepository by inject()
  private val resolveAppResourceValue: ResolveAppResourceValueUseCase by inject()
  private val detailItemResolver: DetailItemResolver by inject()
  private val packageName by lazy { arguments?.getString(EXTRA_PACKAGE_NAME).orEmpty() }
  private val type by lazy { arguments?.getInt(EXTRA_TYPE) ?: NATIVE }
  private var renderer: DetailTabRenderer? = null
  private val adapter get() = checkNotNull(renderer).adapter
  internal var pagerSession: Int? = null
  protected val session by lazy { pagerSession ?: viewModel.tabs.session }
  protected open val ability = false
  private var longClickController: DetailItemLongClickController? = null

  abstract fun getRecyclerView(): RecyclerView

  override fun init() {
    renderer = DetailTabRenderer(
      list = getRecyclerView(),
      adapter = LibStringAdapter(type = type, componentPage = !ability && isComponentType(type), onAction = { action ->
        when (action) {
          is LibStringAction.MetadataResourceClicked -> onMetadataResourceClick(action.item, action.display)
        }
      }),
      state = LibStringRenderState(
        itemDisplayOptions = appListSettingsRepository.itemDisplayOptions,
        colorfulRuleIcon = appListSettingsRepository.colorfulRuleIcon,
        processMode = viewModel.filters.state.value.forTab(type).processMode
      ),
      completeLocation = { request, found -> viewModel.tabs.completeLocation(session, type, request, found) },
      savedAnchor = { viewModel.tabs.anchors[type] },
      saveAnchor = { anchor ->
        if (session == viewModel.tabs.session) {
          if (anchor == null) viewModel.tabs.anchors.remove(type) else viewModel.tabs.anchors[type] = anchor
        }
      },
      canNavigate = { isResumed && isVisible },
      collapseAppBar = { (activity as? BaseAppDetailActivity)?.collapseAppBar() }
    )
    val actions = DetailTabActions.forTab(type, ability)
    if (actions.click != Click.NONE) {
      adapter.setOnItemClickListener { _, view, position ->
        if (session != viewModel.tabs.session) return@setOnItemClickListener
        val item = adapter.data.getOrNull(position) ?: return@setOnItemClickListener
        if (AntiShakeUtils.isInvalidClick(view)) return@setOnItemClickListener
        if (actions.click == Click.SIGNATURE) {
          SignatureDetailBSDFragment.newInstance(item.item.source.orEmpty())
            .show(childFragmentManager, SignatureDetailBSDFragment::class.java.name)
        } else {
          openLibDetailDialog(item)
        }
      }
    }
    adapter.setOnItemLongClickListener { _, _, position ->
      if (session != viewModel.tabs.session) return@setOnItemLongClickListener false
      val item = adapter.data.getOrNull(position) ?: return@setOnItemLongClickListener false
      when (actions.hold) {
        Hold.COPY_NAME -> requireContext().copyToClipboard(item.item.name)
        Hold.COPY_SOURCE -> requireContext().copyToClipboard(item.item.source)
        Hold.MENU -> showItemMenu(item, position)
      }
      true
    }
  }

  private fun showItemMenu(item: LibStringItemChip, position: Int) {
    val controller = longClickController ?: DetailItemLongClickController(
      fragment = this,
      viewModel = viewModel,
      adapter = adapter,
      coroutineScope = viewLifecycleOwner.lifecycleScope,
      packageName = packageName,
      type = type,
      detailItemResolver = detailItemResolver
    ).also { longClickController = it }
    controller.onLongClick(item, position)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    if (session != viewModel.tabs.session) return
    val current = checkNotNull(renderer)
    if (type == PERMISSION && viewModel.tabs.state.value.selectedType == PERMISSION) {
      viewModel.tabs.initialPermissionPage()?.let(current::render)
    }
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.itemDisplayOptions.collect(current::setDisplayOptions)
      }
    }
    val owner = session
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        launch {
          viewModel.tabs.location(type, owner).collect { (request, highlight) -> current.renderLocation(request, highlight) }
        }
        viewModel.tabs.page(type, ability, owner).collect(current::render)
      }
    }
  }

  override fun onHiddenChanged(hidden: Boolean) {
    super.onHiddenChanged(hidden)
    if (!hidden) renderer?.navigateIfReady()
  }

  override fun onDestroyView() {
    longClickController = null
    renderer?.dispose()
    renderer = null
    super.onDestroyView()
  }

  private fun openLibDetailDialog(item: LibStringItemChip) {
    when (val request = viewModel.buildDetailItemDialogRequest(item, type)) {
      is DetailItemDialogRequest.Permission -> {
        PermissionDetailDialogFragment.newInstance(request.permissionName)
          .show(childFragmentManager, PermissionDetailDialogFragment::class.java.name)
      }

      is DetailItemDialogRequest.Library -> {
        LibDetailDialogFragment.newInstance(
          libName = request.name,
          type = request.type,
          regexName = request.regexName,
          isValidLib = request.isValidLib,
          enableLibraryInsight = true
        )
          .show(childFragmentManager, LibDetailDialogFragment::class.java.name)
      }
    }
  }

  private fun onMetadataResourceClick(
    item: LibStringItemChip,
    display: LibStringMetadataItemDisplay
  ) {
    if (display.isTransformed) {
      adapter.setMetadataPreview(item, AppResourcePreview.Original)
      return
    }
    val resource = display.resource ?: return

    viewLifecycleOwner.lifecycleScope.launch {
      val resourceValue = withContext(Dispatchers.IO) {
        resolveAppResourceValue(
          ResolveAppResourceValueUseCase.Request(
            packageName = packageName,
            resourceId = resource.id,
            resourceType = resource.type
          )
        )
      }
      if (session != viewModel.tabs.session) return@launch
      when (resourceValue) {
        is AppResourceValue.Text -> adapter.setMetadataPreview(
          item,
          AppResourcePreview.Text(resourceValue.value)
        )

        is AppResourceValue.Xml -> showXml(resourceValue.value)

        is AppResourceValue.DrawablePreview -> adapter.setMetadataPreview(
          item,
          AppResourcePreview.DrawableValue(resourceValue.drawable)
        )

        is AppResourceValue.ColorPreview -> adapter.setMetadataPreview(
          item,
          AppResourcePreview.ColorValue(resourceValue.color)
        )

        null -> Unit
      }
    }
  }

  private fun showXml(xml: CharSequence) {
    XmlBSDFragment()
      .putArguments(EXTRA_TEXT to xml)
      .show(childFragmentManager, XmlBSDFragment::class.java.name)
  }
}
