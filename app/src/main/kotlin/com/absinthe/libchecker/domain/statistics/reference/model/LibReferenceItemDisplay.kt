package com.absinthe.libchecker.domain.statistics.reference.model

import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PACKAGE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SHARED_UID
import com.absinthe.libchecker.annotation.isComponentType
import com.absinthe.libchecker.domain.rules.RuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo

data class LibReferenceSearchLabels(
  val notMarkedLabel: String = "",
  val permissionFallbackLabel: String = "",
  val metadataLabel: String = "",
  val packageLabel: String = "",
  val sharedUidPrefix: String = "UID"
)

internal fun ReferenceRow.matchesSearchQuery(
  query: String,
  labels: LibReferenceSearchLabels
): Boolean {
  if (libName.contains(query, ignoreCase = true)) {
    return true
  }
  val displayLabel = rule?.label ?: when (type) {
    PERMISSION ->
      resolvedLabel
        ?.takeUnless { it == libName }
        ?: labels.permissionFallbackLabel

    METADATA -> labels.metadataLabel

    PACKAGE -> labels.packageLabel

    SHARED_UID -> sharedUidLabel(labels.sharedUidPrefix)

    else -> labels.notMarkedLabel
  }
  return displayLabel.contains(query, ignoreCase = true)
}

data class LibReferenceItemDisplay(
  val label: String,
  val italicLabel: Boolean,
  val libName: String,
  val count: String,
  val icon: RuleIcon?,
  val iconContentDescription: String,
  val desaturateIcon: Boolean,
  val canOpenDetail: Boolean,
  val contentDescription: String
) {

  companion object {
    fun create(
      reference: ReferenceRow,
      colorfulRuleIcon: Boolean,
      notMarkedLabel: String,
      permissionFallbackLabel: String,
      metadataLabel: String,
      countText: String,
      allowDetailAction: Boolean = true,
      labelSuffix: String = ""
    ): LibReferenceItemDisplay {
      val rule = reference.rule
      val categoryLabel = when (reference.type) {
        PERMISSION ->
          reference.resolvedLabel
            ?.takeUnless { it == reference.libName }
            ?: permissionFallbackLabel

        METADATA -> metadataLabel

        else -> null
      }
      val label = (rule?.label ?: categoryLabel ?: notMarkedLabel) + labelSuffix
      val icon = referenceIcon(reference.libName, reference.type, rule)

      return LibReferenceItemDisplay(
        label = label,
        italicLabel = rule == null && categoryLabel == null,
        libName = reference.libName,
        count = countText,
        icon = icon,
        iconContentDescription = rule?.label ?: reference.libName,
        desaturateIcon = rule != null && !colorfulRuleIcon && !rule.isSimpleColorIcon,
        canOpenDetail = reference.canOpenDetail(allowDetailAction),
        contentDescription = buildReferenceItemDescription(label, reference.libName, countText)
      )
    }
  }
}

enum class ReferenceFallbackIcon : RuleIcon {
  ANDROID,
  UNKNOWN;

  override val isSimpleColorIcon get() = true
}

fun referenceIcon(name: String, type: Int, rule: RuleInfo?): RuleIcon? {
  if (rule != null) return rule.icon
  val android = (type == PERMISSION && name.startsWith("android.permission")) ||
    (type == ACTION && name.startsWith("android.intent.action"))
  return if (android) ReferenceFallbackIcon.ANDROID else ReferenceFallbackIcon.UNKNOWN
}

data class MultipleAppsIconItemDisplay(
  val iconPackages: List<ReferenceAppIcon>,
  val label: String,
  val italicLabel: Boolean,
  val libName: String,
  val count: String,
  val contentDescription: String
) {

  companion object {
    fun create(
      reference: ReferenceRow,
      notMarkedLabel: String,
      packageLabel: String,
      sharedUidPrefix: String = "UID",
      labelSuffix: String = ""
    ): MultipleAppsIconItemDisplay {
      val categoryLabel = when (reference.type) {
        PACKAGE -> packageLabel
        SHARED_UID -> reference.sharedUidLabel(sharedUidPrefix)
        else -> null
      }
      val libName = when (reference.type) {
        PACKAGE -> reference.libName + ".*"
        else -> reference.libName
      }
      val count = reference.referredList.size.toString()
      val label = (categoryLabel ?: notMarkedLabel) + labelSuffix

      return MultipleAppsIconItemDisplay(
        iconPackages = reference.iconPackages,
        label = label,
        italicLabel = categoryLabel == null,
        libName = libName,
        count = count,
        contentDescription = buildReferenceItemDescription(label, libName, count)
      )
    }
  }
}

fun ReferenceRow.canOpenDetail(): Boolean {
  return type == NATIVE || isComponentType(type) || type == ACTION
}

fun ReferenceRow.canOpenDetail(allowDetailAction: Boolean): Boolean {
  return allowDetailAction && canOpenDetail()
}

private fun buildReferenceItemDescription(vararg parts: String): String {
  return parts
    .map(String::trim)
    .filter(String::isNotEmpty)
    .joinToString()
}
