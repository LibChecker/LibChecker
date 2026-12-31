package com.absinthe.libchecker.compat

import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.rulesbundle.Rule

internal fun Rule.toRuleInfo() = RuleInfo(libName, libType, label, AndroidRuleIcon(iconRes, isSimpleColorIcon), descriptionUrl, regexName)
