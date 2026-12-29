package com.absinthe.libchecker.domain.statistics.reference.model

import android.content.pm.PackageInfo
import android.os.Parcelable
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.compat.ReferenceRuleParceler
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.TypeParceler

@Parcelize
@TypeParceler<RuleInfo?, ReferenceRuleParceler>
data class LibReference(
  val libName: String,
  val rule: RuleInfo?,
  val referredList: Set<String>,
  @LibType val type: Int,
  @IgnoredOnParcel
  val iconPackages: List<PackageInfo> = emptyList(),
  val resolvedLabel: String? = null
) : Parcelable
