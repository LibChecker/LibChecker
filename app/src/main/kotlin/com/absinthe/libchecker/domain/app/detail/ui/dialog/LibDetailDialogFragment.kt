package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.os.Bundle
import android.view.View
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
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryDetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryInsightViewModel
import com.absinthe.libchecker.domain.app.detail.ui.view.LibDetailBottomSheetView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libchecker.utils.showToast
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

private const val EXTRA_SDK_LABEL = "EXTRA_SDK_LABEL"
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
  private val library: LibraryDetailViewModel by viewModel()
  private val detailViewModel: DetailViewModel by activityViewModel()
  private val insightViewModel: LibraryInsightViewModel by viewModel()
  private var contentJob: Job? = null
  private val dialogTitle by lazy {
    arguments?.getString(EXTRA_SDK_LABEL) ?: if (type == ACTION) "< $libName >" else libName
  }

  override fun initRootView(): LibDetailBottomSheetView {
    return LibDetailBottomSheetView(
      context = requireContext(),
      onLocaleSelected = { locale -> library.selectRuleLanguage(locale) },
      onInsightExpansionAnimationStateChange = ::setExternalHeightAnimationRunning
    )
  }

  override fun init() {
    maxPeekHeightPercentage = 0.8f
    root.bind(LibraryDetailBottomSheetState.Loading(dialogTitle))
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    if (!isLibraryInsightEnabled) return
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        insightViewModel.state.collect { state ->
          root.renderLibraryInsight(state, insightViewModel::retry)
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    val detail = if (isLibraryInsightEnabled) detailViewModel else null
    if (!isValidLib) {
      root.bind(
        LibraryDetailBottomSheetState.NotFound(
          title = dialogTitle,
          header = fallbackHeader
        )
      )
      loadNativeInsightIfEnabled(detail)
      return
    }
    if (shouldLoadLibraryInsight(isLibraryInsightEnabled, detail?.isPackageInfoAvailable() == true)) {
      insightViewModel.preload()
    }
    contentJob?.cancel()
    val analysisId = detail?.analysisId
    contentJob = viewLifecycleOwner.lifecycleScope.launch {
      runCatching {
        library.load(libName, type, regexName) { header ->
          root.bind(LibraryDetailBottomSheetState.Loading(dialogTitle, header))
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
            if (detail != null && detail.analysisId == analysisId && detail.isPackageInfoAvailable()) {
              insightViewModel.load(result.libraryUuid, detail, Locale.getDefault().toLanguageTag(), nativeLibrary = false)
            }
          }

          DetailItemResolver.Result.NotFound -> {
            root.bind(LibraryDetailBottomSheetState.NotFound(dialogTitle, header))
            if (detail != null && detail.analysisId == analysisId) loadNativeInsightIfEnabled(detail)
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

  private fun loadNativeInsightIfEnabled(detail: DetailViewModel?) {
    if (type == NATIVE && detail?.isPackageInfoAvailable() == true) {
      insightViewModel.load(libName, detail, Locale.getDefault().toLanguageTag(), nativeLibrary = true)
    }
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
      enableLibraryInsight: Boolean = false,
      sdkLabel: String? = null
    ): LibDetailDialogFragment {
      return LibDetailDialogFragment().putArguments(
        EXTRA_LIB_NAME to libName,
        EXTRA_SDK_LABEL to sdkLabel,
        EXTRA_LIB_TYPE to type,
        EXTRA_REGEX_NAME to regexName,
        EXTRA_IS_VALID_LIB to isValidLib,
        EXTRA_ENABLE_LIBRARY_INSIGHT to enableLibraryInsight
      )
    }
  }
}

internal fun shouldLoadLibraryInsight(
  isEnabled: Boolean,
  isPackageInfoAvailable: Boolean
): Boolean = isEnabled && isPackageInfoAvailable
