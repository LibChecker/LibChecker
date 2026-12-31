package com.absinthe.libchecker.domain.rules

/** The platform supplies the icon. Matching and indexing never need a drawable or a resource ID. */
interface RuleIcon {
  val isSimpleColorIcon: Boolean
}

data class RuleInfo(
  val libName: String,
  val libType: Int,
  val label: String,
  val icon: RuleIcon? = null,
  val descriptionUrl: String? = null,
  val regexName: String? = null
) {
  val isSimpleColorIcon: Boolean get() = icon?.isSimpleColorIcon == true
}
