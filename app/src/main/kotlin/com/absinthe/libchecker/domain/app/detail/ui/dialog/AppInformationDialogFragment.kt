package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.pm.PackageInfo
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreviewSession
import com.absinthe.libchecker.domain.app.detail.resource.AppResourcePreview
import com.absinthe.libchecker.domain.app.detail.resource.ResolveAppResourceValueUseCase
import com.absinthe.libchecker.domain.app.detail.resource.ResolveAppResourceValueUseCase.AppResourceValue
import com.absinthe.libchecker.domain.app.detail.ui.view.AppInformationSheetView
import com.absinthe.libchecker.domain.app.detail.ui.view.AppPropsContentView
import com.absinthe.libchecker.domain.app.detail.ui.view.BundledFontsContentView
import com.absinthe.libchecker.domain.app.detail.ui.view.LanguageResourcesContentView
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageCoverage
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject

class AppInformationDialogFragment : PackageFeatureDialogFragment<AppInformationSheetView>() {
  private data class Page(val title: Int = R.string.lib_detail_app_props_title, val xmlId: Int = 0)

  private val page = MutableStateFlow(Page())
  private val resolveResource: ResolveAppResourceValueUseCase by inject()
  private var pagesJob: Job? = null

  override fun getTheme() = R.style.App_ThemeOverlay_M3E_BottomSheetDialog_AppInformation

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState != null) {
      page.value = Page(savedInstanceState.getInt("page", R.string.lib_detail_app_props_title), savedInstanceState.getInt("xml_id"))
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putInt("page", page.value.title)
    outState.putInt("xml_id", page.value.xmlId)
  }

  override fun initRootView() = AppInformationSheetView(requireContext(), { page.value = Page(it) }, ::goBack, ::setExternalHeightAnimationRunning)

  override fun init() {
    maxPeekHeightPercentage = 0.72f
  }

  private fun goBack() {
    page.value = Page()
  }

  override suspend fun bindPackage(packageInfo: PackageInfo): Boolean {
    pagesJob?.cancel()
    pagesJob = viewLifecycleOwner.lifecycleScope.launch {
      var properties: AppPropsContentView.ReadingState? = null
      var coverage: PackagedLanguageCoverage? = null
      val back = (requireDialog() as ComponentDialog).onBackPressedDispatcher.addCallback(enabled = false) { goBack() }
      try {
        val fonts = viewModel.bundledFontsFor(packageInfo).onEach { entries ->
          root.setBundledFontsAvailable(!entries.isNullOrEmpty())
          if (entries?.isEmpty() == true && page.value.title == R.string.string_bundled_fonts) goBack()
        }
        page.combine(fonts) { requested, entries ->
          when {
            requested.title != R.string.string_bundled_fonts -> requested to emptyList()
            entries.isNullOrEmpty() -> Page() to emptyList()
            else -> requested to entries
          }
        }.distinctUntilChanged().collectLatest { (selected, fontEntries) ->
          val title = selected.title
          back.isEnabled = title == R.string.xml_detail
          fun show(body: View, loading: Boolean = false) {
            root.showPage(title, body, loading)
          }
          when {
            title == R.string.lib_detail_app_props_title -> coroutineScope {
              lateinit var list: AppPropsContentView
              list = AppPropsContentView(requireContext()) { item ->
                val ref = item.resource
                if (item.isTransformed) {
                  list.updateItem(item.restore())
                } else if (ref?.type == "xml") {
                  page.value = Page(R.string.xml_detail, ref.id)
                } else if (ref != null) {
                  launch {
                    val preview = when (val value = resource(packageInfo, ref.id, ref.type)) {
                      is AppResourceValue.Text -> AppResourcePreview.Text(value.value)
                      is AppResourceValue.ColorPreview -> AppResourcePreview.ColorValue(value.color)
                      is AppResourceValue.DrawablePreview -> AppResourcePreview.DrawableValue(value.drawable)
                      else -> null
                    }
                    if (preview != null) list.updateItem(item.copy(preview = preview))
                  }
                }
              }
              show(list, loading = true)
              val saved = properties
              if (saved == null) list.bind(viewModel.getAppManifestProperties(packageInfo)) else list.restore(saved)
              root.contentReady(list)
              try {
                awaitCancellation()
              } finally {
                properties = list.saveReadingState()
              }
            }

            title == R.string.xml_detail -> {
              val xml = resource(packageInfo, selected.xmlId, "xml") as? AppResourceValue.Xml
              if (xml != null) show(textPage(xml.value, selectable = true)) else goBack()
            }

            viewModel.isApkPreview && title == R.string.language_resources ->
              show(textPage(getText(R.string.app_info_preview_unavailable)))

            title == R.string.language_resources -> {
              val list = LanguageResourcesContentView(requireContext())
              list.showLoading()
              show(list, loading = true)
              list.bind(coverage ?: viewModel.loadLanguageResources(packageInfo).also { coverage = it })
              root.contentReady(list)
            }

            title == R.string.string_bundled_fonts -> {
              val list = BundledFontsContentView(requireContext())
              val session = get<BundledFontPreviewSession>()
              try {
                coroutineScope {
                  list.bind(fontEntries, this) { entry -> viewModel.readPackage(packageInfo) { session.load(entry) } }
                  show(list)
                  awaitCancellation()
                }
              } finally {
                session.close()
              }
            }

            else -> page.value = Page()
          }
        }
      } finally {
        back.remove()
      }
    }
    return true
  }

  private suspend fun resource(pkg: PackageInfo, id: Int, type: String) = viewModel.readPackage(pkg) {
    withContext(Dispatchers.IO) {
      resolveResource(ResolveAppResourceValueUseCase.Request(applicationInfo = pkg.applicationInfo, resourceId = id, resourceType = type))
    }
  }

  private fun textPage(value: CharSequence, selectable: Boolean = false) = NestedScrollView(requireContext()).apply {
    setPadding(16.dp, 0, 16.dp, 12.dp)
    clipToPadding = false
    applySystemBarsPadding(bottom = true)
    addView(
      TextView(context).apply {
        text = value
        setTextIsSelectable(selectable)
      }
    )
  }
}
