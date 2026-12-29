package com.absinthe.libchecker.domain.rules

import androidx.annotation.DrawableRes

data class AndroidRuleIcon(@DrawableRes val resource: Int, override val isSimpleColorIcon: Boolean) : RuleIcon

@get:DrawableRes
val RuleInfo.iconRes: Int get() = (icon as? AndroidRuleIcon)?.resource ?: 0
