package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class SdkEvidenceTest {
  @Test
  fun missingCompetingElfCannotTurnRepeatedJniIntoOwnership() {
    fun native(name: String, label: String?) = LibStringItemChip(LibStringItem(name), label?.let { RuleInfo(name, NATIVE, it) })
    val plugin = native("libplugin.so", null)
    val rows = listOf(native("libfirst.so", "Camera"), native("libsecond.so", "Camera"), plugin)
    val dependencies = rows.associate { it.item.name to emptySet<String>() }
    fun resolve(input: List<LibStringItemChip>): LibStringItemChip {
      val detector = NativeSdkDetector(input, emptyMap(), dependencies)
      return detector.detect(input, emptySet(), { names -> names.associateWith { setOf("jni:org_example_imaging") } })
        .single { it.item.name == plugin.item.name }
    }

    val matched = resolve(rows)
    assertEquals(SdkEvidence.ELF_MULTIPLE, matched.suggestion?.evidence)
    assertNull(matched.rule)
    assertNull(resolve(rows + native("libunreadable.so", "Another SDK")).suggestion)
    assertNull(plugin.suggestion)
  }

  @Test
  fun translatedOwnersWithIdenticalDisplayNamesStaySeparateAcrossTabs() {
    val service = RuleInfo("org.example.imaging.CameraService", SERVICE, "Camera")
    val activity = RuleInfo("org.example.imaging.CameraActivity", ACTIVITY, "Camera")
    val first = LibStringItemChip(LibStringItem(service.libName), service)
    val second = LibStringItemChip(LibStringItem(activity.libName), activity)
    val unknown = LibStringItemChip(LibStringItem("org.example.imaging.Internal"), null)
    val rows = mapOf(SERVICE to listOf(unknown, first), ACTIVITY to listOf(second))
    fun detect(labels: Map<RuleInfo, String>) = ComponentSdkDetector.detect(rows, "com.host", emptyMap(), otherLabels = labels).getValue(SERVICE)

    val distinct = mapOf(service to "甲", activity to "乙")
    assertNull(detect(distinct).first().suggestion)
    val same = distinct + (activity to "甲")
    val grouped = detect(same).groupBySdk(same)
    assertEquals(listOf(first.item, unknown.item), grouped.map { it.item })
    assertSame(service, grouped.first().rule)
    assertNull(grouped.last().rule)
    assertEquals(SdkEvidence.MULTIPLE_MATCHES, grouped.last().suggestion?.evidence)
    assertEquals(listOf(0, 1), grouped.map { it.group?.index })
    assertNull(unknown.suggestion)
  }

  @Test
  fun incompleteNativeRowCannotMasqueradeAsACompletedDisplay() {
    val row = LibStringItemChip(LibStringItem("libcamera.so"), null)
    assertFailsWith<IllegalStateException> { LibStringNativeItemDisplay.create(row, 0) }
  }
}
