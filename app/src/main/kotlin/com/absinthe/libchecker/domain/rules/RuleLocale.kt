package com.absinthe.libchecker.domain.rules

import java.util.Locale

internal fun defaultRuleLanguage(locale: Locale): String = defaultRuleLanguage(locale.language, locale.country)
