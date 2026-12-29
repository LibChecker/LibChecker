package com.absinthe.libchecker.domain.rules

fun defaultRuleLanguage(language: String, country: String): String = if (language == "zh" || country in setOf("CN", "HK", "MO", "TW")) "zh-Hans" else "en"

fun isChineseRuleLanguage(tag: String): Boolean = tag.substringBefore('-').substringBefore('_').equals("zh", ignoreCase = true)
