package com.absinthe.libchecker.domain.about.ui

import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.FragmentAboutBinding
import com.absinthe.libchecker.databinding.LayoutAboutHeaderBinding
import com.absinthe.libchecker.databinding.PreferenceM3eBinding
import com.absinthe.libchecker.domain.settings.ui.bindSettingsListAppBar
import com.absinthe.libchecker.ui.adapter.addSpacingDecoration
import com.absinthe.libchecker.ui.base.BaseFragment
import com.absinthe.libchecker.ui.preference.model.PreferenceItemGroupPosition
import com.absinthe.libchecker.ui.preference.model.PreferenceItemRenderState
import com.chad.library.adapter.base.BaseQuickAdapter
import com.chad.library.adapter.base.viewholder.BaseViewHolder
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.util.withJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.fastscroll.FastScrollerBuilder

class AboutFragment : BaseFragment<FragmentAboutBinding>() {
  override fun inflateBinding(inflater: LayoutInflater) = FragmentAboutBinding.inflate(inflater)

  private var selectedLibraryId: String? = null
  private var aboutDialog: AlertDialog? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    selectedLibraryId = savedInstanceState?.getString(SELECTED_LIBRARY)
  }

  override fun init() {
    val list = binding.root
    bindSettingsListAppBar(list)
    val header = LayoutAboutHeaderBinding.inflate(layoutInflater, list, false)
    header.version.text = getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    header.devs.setOnClickListener {
      DevelopersDialogFragment().show(childFragmentManager, DevelopersDialogFragment::class.java.name)
    }
    header.contribs.setOnClickListener { trackDialog(requireContext().showContributors()) }
    header.credits.setOnClickListener { trackDialog(requireContext().showCredits()) }
    header.librariesTitle.root.setText(R.string.about_libraries)
    ViewCompat.setAccessibilityHeading(header.librariesTitle.root, true)

    val adapter = LicenseAdapter(::openLibrary)
    adapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
    list.adapter = adapter
    list.addSpacingDecoration(resources.getDimensionPixelSize(R.dimen.normal_padding), RecyclerView.HORIZONTAL, ratio = 0f)
    FastScrollerBuilder(list).useMd2Style().build()
    adapter.addHeaderView(header.root)

    val application = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      val libraries = withContext(Dispatchers.IO) {
        Libs.Builder().withJson(application, R.raw.aboutlibraries).build().libraries
      }
      adapter.setList(libraries)
      header.status.isVisible = libraries.isEmpty()
      header.status.setText(R.string.about_libraries_unavailable)
      libraries.firstOrNull { it.uniqueId == selectedLibraryId }?.let(::openLibrary)
    }
  }

  override fun onDestroyView() {
    aboutDialog?.setOnDismissListener(null)
    aboutDialog?.dismiss()
    aboutDialog = null
    super.onDestroyView()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(SELECTED_LIBRARY, selectedLibraryId)
  }

  private fun openLibrary(library: Library) {
    selectedLibraryId = library.uniqueId
    trackDialog(requireContext().showLibraryDetails(library))
  }

  private fun trackDialog(dialog: AlertDialog) {
    aboutDialog = dialog
    dialog.setOnDismissListener {
      selectedLibraryId = null
      aboutDialog = null
    }
  }

  private companion object {
    const val SELECTED_LIBRARY = "selectedLibrary"
  }
}

private class LicenseAdapter(
  private val openLibrary: (Library) -> Unit
) : BaseQuickAdapter<Library, BaseViewHolder>(R.layout.preference_m3e) {
  override fun convert(holder: BaseViewHolder, item: Library) {
    val authors = item.developers.mapNotNull { it.name }.filter(String::isNotBlank).joinToString(", ")
      .ifBlank { item.organization?.name.orEmpty() }
    val metadata = listOfNotNull(item.artifactVersion, authors, item.licenses.joinToString { it.spdxId ?: it.name })
      .filter(String::isNotBlank).joinToString(" · ")
    with(PreferenceM3eBinding.bind(holder.itemView)) {
      iconFrame.isVisible = false
      root.isFocusable = true
      title.maxLines = 1
      summary.maxLines = 2
      summary.ellipsize = TextUtils.TruncateAt.END
      title.text = item.name
      summary.text = metadata
      summary.isVisible = metadata.isNotEmpty()
      root.bind(
        PreferenceItemRenderState(
          preferenceKey = item.uniqueId,
          title = item.name,
          summary = metadata,
          toggleChecked = null,
          showChevron = true,
          badgeDescription = null,
          groupPosition = PreferenceItemGroupPosition.from(item !== items.first(), item !== items.last())
        )
      )
      root.setOnClickListener { openLibrary(item) }
    }
  }
}
