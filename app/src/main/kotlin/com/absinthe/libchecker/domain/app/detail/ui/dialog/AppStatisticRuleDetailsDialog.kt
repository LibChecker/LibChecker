package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.statistics.AppStatisticRuleAnalysis
import com.absinthe.libchecker.domain.statistics.chart.usecase.ResolveStatisticIconFileUseCase
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.statistics.resolve
import com.absinthe.libchecker.ui.statistics.resolveDrawable
import com.absinthe.libchecker.utils.extensions.openUrlInBrowser
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

object AppStatisticRuleDetailsDialog {

  fun show(
    context: Context,
    analysis: AppStatisticRuleAnalysis,
    scope: CoroutineScope,
    resolveStatisticIconFile: ResolveStatisticIconFileUseCase
  ) {
    scope.launch {
      val details = analysis.definition.details ?: return@launch
      val message = buildList {
        add(details.description.resolve(context))
        analysis.resolveMatchedFacetTitles(context).takeIf(List<String>::isNotEmpty)?.let { titles ->
          add(
            buildString {
              append(context.getString(R.string.app_detail_online_rules_detected_features))
              append("\n")
              titles.forEach { title ->
                append("\n • ")
                append(title)
              }
            }
          )
        }
      }.joinToString("\n\n")

      val dialog = BaseAlertDialogBuilder(context)
        .setIcon(analysis.definition.icon.resolveDrawable(context, resolveStatisticIconFile))
        .setTitle(analysis.definition.title.resolve(context))
        .setMessage(message)
        .setPositiveButton(android.R.string.ok, null)
        .setNeutralButton(R.string.lib_detail_app_props_tip) { _, _ ->
          context.openUrlInBrowser(details.referenceUrl)
        }
        .show()
      // A rule description can include matches from the old installation.
      try {
        suspendCancellableCoroutine<Unit> { continuation ->
          dialog.setOnDismissListener { continuation.resume(Unit) }
        }
      } finally {
        dialog.dismiss()
      }
    }
  }

  private fun AppStatisticRuleAnalysis.resolveMatchedFacetTitles(context: Context): List<String> {
    if (!matched) return emptyList()
    val matchedIds = matchedFacetIds.toSet()
    return definition.calculation.facets?.items
      ?.filter { facet -> facet.id in matchedIds }
      ?.map { facet -> facet.title.resolve(context) }
      .orEmpty()
  }
}
