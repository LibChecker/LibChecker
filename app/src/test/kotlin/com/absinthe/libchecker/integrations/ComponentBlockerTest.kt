package com.absinthe.libchecker.integrations

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.integrations.monkeyking.ShareCmpInfo
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.toJson
import org.junit.Assert.assertEquals
import org.junit.Test

class ComponentBlockerTest {
  @Test
  fun relativeNamesMatchProviderMenuConventions() {
    assertEquals("app.Main", ComponentBlocker.BLOCKER.menuName(".Main", "app.Main"))
    assertEquals(".Main", ComponentBlocker.MONKEY_KING.menuName(".Main", "app.Main"))
  }

  @Test
  fun changesKeepTheSharedProviderWireFormat() {
    val types = mapOf(ACTIVITY to "activity", SERVICE to "service", RECEIVER to "receiver", PROVIDER to "provider")
    for ((type, name) in types) {
      for (block in listOf(true, false)) {
        val json = """{"pkg":"app","components":[{"type":"$name","name":"app.Main","block":$block}]}"""
        val change = ShareCmpInfo.change("app", "app.Main", type, block)
        assertEquals(json.fromJson<ShareCmpInfo>(), change)
        assertEquals(json.fromJson<Any>(), change.toJson()!!.fromJson<Any>())
      }
    }
  }
}
