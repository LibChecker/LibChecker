package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.DialogInterface
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailBottomSheetState
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailHeaderDisplay
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryInsightViewModel
import com.absinthe.libchecker.domain.app.detail.ui.view.LibDetailBottomSheetView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libchecker.utils.showToast
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

const val EXTRA_LIB_NAME = "EXTRA_LIB_NAME"
const val EXTRA_LIB_TYPE = "EXTRA_LIB_TYPE"
const val EXTRA_REGEX_NAME = "EXTRA_REGEX_NAME"
const val EXTRA_IS_VALID_LIB = "EXTRA_IS_VALID_LIB"
const val EXTRA_ENABLE_LIBRARY_INSIGHT = "EXTRA_ENABLE_LIBRARY_INSIGHT"

class LibDetailDialogFragment : BaseBottomSheetViewDialogFragment<LibDetailBottomSheetView>() {

  private val libName by lazy { arguments?.getString(EXTRA_LIB_NAME).orEmpty() }
  private val type by lazy { arguments?.getInt(EXTRA_LIB_TYPE) ?: NATIVE }
  private val regexName by lazy { arguments?.getString(EXTRA_REGEX_NAME) }
  private val isValidLib by lazy { arguments?.getBoolean(EXTRA_IS_VALID_LIB) != false }
  private val isLibraryInsightEnabled by lazy {
    arguments?.getBoolean(EXTRA_ENABLE_LIBRARY_INSIGHT) == true
  }
  private val viewModel: DetailViewModel by activityViewModel()
  private val insightViewModel: LibraryInsightViewModel by viewModel()
  private var contentJob: Job? = null
  private val dialogTitle by lazy {
    if (type == ACTION) "< $libName >" else libName
  }

  override fun initRootView(): LibDetailBottomSheetView {
    return LibDetailBottomSheetView(
      context = requireContext(),
      onLocaleSelected = { locale ->
        viewModel.selectRuleLanguage(locale)
      },
      onInsightExpansionAnimationStateChange = ::setExternalHeightAnimationRunning
    )
  }

  override fun init() {
    maxPeekHeightPercentage = 0.8f
    root.bind(LibraryDetailBottomSheetState.Loading(dialogTitle))
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        insightViewModel.state.collect { state ->
          root.renderLibraryInsight(state, insightViewModel::retry)
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    if (!isValidLib) {
      root.bind(
        LibraryDetailBottomSheetState.NotFound(
          title = dialogTitle,
          header = fallbackHeader
        )
      )
      loadNativeInsightIfEnabled()
      return
    }
    if (shouldLoadLibraryInsight(isLibraryInsightEnabled, viewModel.isPackageInfoAvailable())) {
      insightViewModel.preload()
    }
    contentJob?.cancel()
    val analysisId = viewModel.analysisId
    contentJob = lifecycleScope.launch {
      runCatching {
        coroutineScope {
          val headerDeferred = async {
            viewModel.getLibraryDetailDialogHeader(
              libName = libName,
              type = type,
              isValidLib = isValidLib
            )
          }
          val contentDeferred = async {
            viewModel.getLibraryDetailDialogData(
              libName = libName,
              type = type,
              regexName = regexName,
              isValidLib = isValidLib,
              preferredLocale = viewModel.preferredRuleLanguage
            )
          }
          val header = headerDeferred.await()
          root.bind(LibraryDetailBottomSheetState.Loading(dialogTitle, header))
          header to contentDeferred.await()
        }
      }.onSuccess { (header, result) ->
        when (result) {
          is DetailItemResolver.Result.Found -> {
            root.bind(
              LibraryDetailBottomSheetState.Content(
                title = dialogTitle,
                header = header,
                content = result.content
              )
            )
            if (
              viewModel.analysisId == analysisId && shouldLoadLibraryInsight(
                isEnabled = isLibraryInsightEnabled,
                isPackageInfoAvailable = viewModel.isPackageInfoAvailable()
              )
            ) {
              insightViewModel.load(result.libraryUuid, viewModel, Locale.getDefault().toLanguageTag(), nativeLibrary = false)
            }
          }

          DetailItemResolver.Result.NotFound -> {
            root.bind(LibraryDetailBottomSheetState.NotFound(dialogTitle, header))
            if (viewModel.analysisId == analysisId) loadNativeInsightIfEnabled()
          }
        }
      }.onFailure {
        if (it is CancellationException) throw it
        Timber.e(it)
        context?.showToast(it.message.toString())
      }.also {
        Telemetry.recordEvent(
          Constants.Event.LIB_DETAIL_DIALOG,
          mapOf(
            Telemetry.Param.CONTENT to libName,
            Telemetry.Param.CONTENT_TYPE to type,
            Telemetry.Param.SUCCESS to (it.isSuccess && isValidLib)
          )
        )
      }
    }
  }

  private fun loadNativeInsightIfEnabled() {
    if (type == NATIVE && shouldLoadLibraryInsight(isLibraryInsightEnabled, viewModel.isPackageInfoAvailable())) {
      insightViewModel.load(libName, viewModel, Locale.getDefault().toLanguageTag(), nativeLibrary = true)
    }
  }

  override fun show(manager: FragmentManager, tag: String?) {
    if (!isShowing) {
      isShowing = true
      super.show(manager, tag)
    }
  }

  override fun onDismiss(dialog: DialogInterface) {
    super.onDismiss(dialog)
    isShowing = false
  }

  companion object {
    private val fallbackHeader = LibraryDetailHeaderDisplay(
      iconRes = com.absinthe.lc.rulesbundle.R.drawable.ic_sdk_placeholder,
      isSimpleColorIcon = false
    )

    fun newInstance(
      libName: String,
      @LibType type: Int,
      regexName: String? = null,
      isValidLib: Boolean = true,
      enableLibraryInsight: Boolean = false
    ): LibDetailDialogFragment {
      return LibDetailDialogFragment().putArguments(
        EXTRA_LIB_NAME to libName,
        EXTRA_LIB_TYPE to type,
        EXTRA_REGEX_NAME to regexName,
        EXTRA_IS_VALID_LIB to isValidLib,
        EXTRA_ENABLE_LIBRARY_INSIGHT to enableLibraryInsight
      )
    }

    var isShowing = false
  }
}

internal fun shouldLoadLibraryInsight(
  isEnabled: Boolean,
  isPackageInfoAvailable: Boolean
): Boolean = isEnabled && isPackageInfoAvailable
