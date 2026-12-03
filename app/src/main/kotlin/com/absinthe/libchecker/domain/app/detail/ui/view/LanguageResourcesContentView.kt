package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.ItemLanguageCoverageBinding
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageCoverage
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageRow
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.google.android.material.R as MaterialR
import java.text.NumberFormat
import java.util.Locale

internal class LanguageResourcesContentView(context: Context) : AppInformationListView(context) {
  private val defaultOnlyCount = label(MaterialR.attr.textAppearanceLabelLarge).apply {
    setPadding(0, 8.dp, 0, 0)
    isVisible = false
  }
  private val status = label(MaterialR.attr.textAppearanceBodyMedium).apply {
    setPadding(0, 8.dp, 0, 0)
    accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
  }
  private var result: PackagedLanguageCoverage? = null
  private val rows = BindOnlyAdapter<PackagedLanguageRow, LanguageRow>(::LanguageRow) { item ->
    result?.let { bind(item, it) }
  }

  init {
    rows.addHeaderView(
      LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, 0, 0, 12.dp)
        addView(label(MaterialR.attr.textAppearanceTitleMedium).apply { setText(R.string.packaged_string_coverage) })
        addView(
          label(MaterialR.attr.textAppearanceBodySmall).apply {
            setPadding(0, 4.dp, 0, 0)
            setText(R.string.language_coverage_scope)
          }
        )
        addView(defaultOnlyCount)
        addView(status)
      }
    )
    adapter = rows
  }

  internal fun showLoading() {
    result = null
    rows.setList(emptyList())
    defaultOnlyCount.isVisible = false
    status.setText(R.string.loading)
    status.isVisible = true
  }

  internal fun bind(coverage: PackagedLanguageCoverage) {
    result = coverage
    defaultOnlyCount.isVisible = !coverage.incomplete
    if (!coverage.incomplete) {
      val count = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(coverage.defaultOnlyStringCount)
      defaultOnlyCount.text = context.getString(R.string.language_untranslatable_count, count)
    }
    val messages = buildList {
      if (coverage.incomplete) add(R.string.language_resources_partial)
      if (coverage.declarationsIncomplete) add(R.string.language_declarations_partial)
      if (!coverage.incomplete) {
        val hasLanguages = coverage.languages.isNotEmpty() || coverage.defaultLanguageTag != null
        if (!hasLanguages && !coverage.declarationsIncomplete) {
          add(R.string.language_resources_empty)
        } else if (hasLanguages && coverage.coverageStringCount == 0) {
          add(R.string.language_no_default_strings)
        }
      }
    }
    status.text = messages.joinToString("\n") { context.getString(it) }
    status.isVisible = messages.isNotEmpty()
    rows.setList(listOf(PackagedLanguageRow("", coverage.coverageStringCount)) + coverage.languages)
  }

  private fun label(appearance: Int) = TextView(context).apply {
    setTextAppearance(context.getResourceIdByAttr(appearance))
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
  }

  private class LanguageRow(context: Context) : LinearLayout(context) {
    private val binding = ItemLanguageCoverageBinding.inflate(LayoutInflater.from(context), this)
    private val displayLocale = resources.configuration.locales[0]
    private val percent = NumberFormat.getPercentInstance(displayLocale)
    private val integer = NumberFormat.getIntegerInstance(displayLocale)

    init {
      orientation = VERTICAL
      layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
      setPadding(0, 12.dp, 0, 12.dp)
      ViewCompat.setScreenReaderFocusable(this, true)
    }

    fun bind(item: PackagedLanguageRow, result: PackagedLanguageCoverage) = with(binding) {
      languageName.text = if (item.languageTag.isEmpty()) {
        context.getText(R.string.language_default_strings)
      } else {
        Locale.forLanguageTag(item.languageTag).getDisplayName(displayLocale)
      }
      val tag = item.languageTag.ifEmpty { result.defaultLanguageTag.orEmpty() }
      languageTag.text = tag
      languageTag.isVisible = tag.isNotEmpty()
      val covered = item.coveredStringCount
      val total = result.coverageStringCount
      val hasCoverage = !result.incomplete && covered != null && total > 0
      track.isVisible = hasCoverage
      counts.isVisible = hasCoverage
      coverage.setTextColor(context.getColorByAttr(if (hasCoverage) MaterialR.attr.colorOnSurface else MaterialR.attr.colorOnSurfaceVariant))
      if (hasCoverage) {
        percent.maximumFractionDigits = 1
        percent.minimumFractionDigits = if (covered == 0 || covered == total) 0 else 1
        coverage.text = percent.format(covered.toDouble() / total)
        val n = integer.format(covered)
        val d = integer.format(total)
        counts.text = "$n / $d"
        counts.contentDescription = context.getString(R.string.language_coverage_counts, n, d)
        track.max = total
        track.setProgressCompat(covered, false)
      } else {
        coverage.text = if (!result.incomplete && covered == null) context.getText(R.string.language_resources_unavailable) else "—"
      }
    }
  }
}
