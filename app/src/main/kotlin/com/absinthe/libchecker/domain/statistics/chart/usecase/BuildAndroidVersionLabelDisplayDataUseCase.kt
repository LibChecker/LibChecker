package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.constant.AndroidVersions
import com.absinthe.libchecker.domain.statistics.chart.model.AndroidVersionLabelDisplayData
import com.absinthe.libchecker.domain.statistics.chart.presentation.AndroidVersionLabels
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BuildAndroidVersionLabelDisplayDataUseCase(
  private val formatReleaseDate: (Date) -> String = { date ->
    SimpleDateFormat(RELEASE_DATE_PATTERN, Locale.getDefault()).format(date)
  }
) : AndroidVersionLabels {

  override fun forApi(api: Int?) = invoke(AndroidVersions.versions.find { it.version == api })

  operator fun invoke(node: AndroidVersions.Node?): AndroidVersionLabelDisplayData? {
    node ?: return null
    val text = buildString {
      append(node.codeName ?: "Android ${node.versionName}")
      if (node.codeName != null && node.versionName.isNotEmpty()) {
        append(", ").append(node.versionName)
      }
      node.releaseDate?.let { append(", ").append(formatReleaseDate(it)) }
    }
    return AndroidVersionLabelDisplayData(
      apiLevel = node.version,
      text = text
    )
  }

  private companion object {
    const val RELEASE_DATE_PATTERN = "yyyy-MM"
  }
}
