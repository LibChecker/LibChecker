package com.absinthe.libchecker.compat

import android.os.Parcel
import androidx.core.os.ParcelCompat
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.iconRes
import com.absinthe.rulesbundle.Rule
import kotlinx.parcelize.Parceler

internal fun Rule.toRuleInfo() = RuleInfo(libName, libType, label, AndroidRuleIcon(iconRes, isSimpleColorIcon), descriptionUrl, regexName)

internal fun RuleInfo.toBundleRule() = Rule(libName, libType, label, iconRes, descriptionUrl, regexName, isSimpleColorIcon)

// Older LibReference parcels contain a nullable Rules Bundle Parcelable in this slot.
internal object ReferenceRuleParceler : Parceler<RuleInfo?> {
  override fun create(parcel: Parcel): RuleInfo? = ParcelCompat.readParcelable(parcel, Rule::class.java.classLoader, Rule::class.java)?.toRuleInfo()

  override fun RuleInfo?.write(parcel: Parcel, flags: Int) {
    parcel.writeParcelable(this?.toBundleRule(), flags)
  }
}
