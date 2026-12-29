package com.absinthe.libchecker.domain.statistics.reference.model

import com.absinthe.libchecker.domain.rules.RuleInfo

data class LibReferenceItem(
  val libName: String,
  val rule: RuleInfo?,
  val referredList: Set<String>,
  val type: Int
)
