package com.absinthe.libchecker.domain.statistics.reference.model

import com.absinthe.libchecker.annotation.PACKAGE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SHARED_UID
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver

/** The renderer supplies the icon. Matching and search need only the package identity and UID. */
interface ReferenceAppIcon {
  val packageName: String
  val uid: Int?
}

data class ReferenceRow(
  val libName: String,
  val rule: RuleInfo?,
  val referredList: Set<String>,
  val type: Int,
  val iconPackages: List<ReferenceAppIcon> = emptyList(),
  val resolvedLabel: String? = null
) {
  val showsAppIcons: Boolean get() = usesAppIcons(type)

  internal fun sharedUidLabel(prefix: String): String {
    val uid = iconPackages.firstNotNullOfOrNull { it.uid }
    return if (uid == null) prefix else "$prefix $uid"
  }

  companion object {
    private fun usesAppIcons(type: Int) = type == PACKAGE || type == SHARED_UID

    internal fun from(
      item: LibReferenceItem,
      icons: (Set<String>) -> List<ReferenceAppIcon>,
      labels: PermissionLabelResolver
    ) = ReferenceRow(
      item.libName,
      item.rule,
      item.referredList,
      item.type,
      iconPackages = if (usesAppIcons(item.type)) icons(item.referredList) else emptyList(),
      resolvedLabel = if (item.type == PERMISSION) labels.resolve(item.libName) else null
    )
  }
}
