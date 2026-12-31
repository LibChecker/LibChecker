package com.absinthe.libchecker.domain.statistics.reference

import android.content.pm.PackageInfo
import androidx.annotation.DrawableRes
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceAppIcon
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceFallbackIcon
import com.absinthe.libchecker.domain.statistics.reference.model.referenceIcon

// Keep the exact installation used by Coil, including frozen apps and fallback reads.
internal class AndroidReferenceAppIcon(val info: PackageInfo) : ReferenceAppIcon {
  override val packageName: String = info.packageName
  override val uid: Int? = info.applicationInfo?.uid
}

@get:DrawableRes
internal val RuleIcon?.drawableRes: Int
  get() = when (this) {
    ReferenceFallbackIcon.ANDROID -> com.absinthe.lc.rulesbundle.R.drawable.ic_lib_android
    ReferenceFallbackIcon.UNKNOWN -> R.drawable.ic_question
    is AndroidRuleIcon -> resource
    else -> 0
  }

@DrawableRes
internal fun resolveReferenceIcon(name: String, type: Int, rule: RuleInfo?): Int = referenceIcon(name, type, rule).drawableRes
