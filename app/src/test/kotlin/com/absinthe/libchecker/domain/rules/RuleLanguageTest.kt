package com.absinthe.libchecker.domain.rules

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class RuleLanguageTest {
  @Test fun chineseLanguageOrRegionUsesChinese() {
    for (tag in listOf("zh-CN", "zh-TW", "zh-HK", "zh-Hans", "zh-Hant", "zh-US", "en-CN", "en-HK", "en-MO", "en-TW")) {
      assertEquals("zh-Hans", defaultRuleLanguage(Locale.forLanguageTag(tag)), message = tag)
    }
  }

  @Test fun otherLocalesUseEnglish() {
    for (tag in listOf("en-US", "en-GB", "ja-JP", "de-DE", "en-SG", "und")) {
      assertEquals("en", defaultRuleLanguage(Locale.forLanguageTag(tag)), message = tag)
    }
  }
}
