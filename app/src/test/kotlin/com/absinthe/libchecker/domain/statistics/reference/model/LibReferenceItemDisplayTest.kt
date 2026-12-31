package com.absinthe.libchecker.domain.statistics.reference.model

import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PACKAGE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SHARED_UID
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.statistics.reference.drawableRes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibReferenceItemDisplayTest {
  private val searchLabels = LibReferenceSearchLabels(
    notMarkedLabel = "Not marked",
    permissionFallbackLabel = "Permission",
    metadataLabel = "Metadata",
    packageLabel = "Package"
  )

  @Test
  fun buildsMarkedReferenceDisplay() {
    val rule = RuleInfo("libsample.so", NATIVE, "Sample SDK", AndroidRuleIcon(42, false))

    val display = LibReferenceItemDisplay.create(
      reference = ReferenceRow(
        libName = "libsample.so",
        rule = rule,
        referredList = setOf("one", "two"),
        type = NATIVE
      ),
      colorfulRuleIcon = false,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "2"
    )

    assertEquals("Sample SDK", display.label)
    assertFalse(display.italicLabel)
    assertEquals("libsample.so", display.libName)
    assertEquals("2", display.count)
    assertEquals(42, display.icon.drawableRes)
    assertEquals("Sample SDK", display.iconContentDescription)
    assertEquals(!rule.isSimpleColorIcon, display.desaturateIcon)
    assertTrue(display.canOpenDetail)
    assertEquals("Sample SDK, libsample.so, 2", display.contentDescription)
  }

  @Test
  fun disablesDetailActionForNonInteractiveDemoDisplay() {
    val reference = ReferenceRow(
      libName = "libsample.so",
      rule = RuleInfo("libsample.so", NATIVE, "Sample SDK", AndroidRuleIcon(42, false)),
      referredList = setOf("one"),
      type = NATIVE
    )

    val display = LibReferenceItemDisplay.create(
      reference = reference,
      colorfulRuleIcon = true,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "1",
      allowDetailAction = false
    )

    assertFalse(display.canOpenDetail)
    assertFalse(reference.canOpenDetail(allowDetailAction = false))
    assertTrue(reference.canOpenDetail(allowDetailAction = true))
  }

  @Test
  fun appendsLabelSuffixToReferenceDisplay() {
    val display = LibReferenceItemDisplay.create(
      reference = ReferenceRow(
        libName = "libsample.so",
        rule = RuleInfo("libsample.so", NATIVE, "Sample SDK", AndroidRuleIcon(42, false)),
        referredList = setOf("one"),
        type = NATIVE
      ),
      colorfulRuleIcon = true,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "1",
      labelSuffix = "(Example)"
    )

    assertEquals("Sample SDK(Example)", display.label)
    assertEquals("Sample SDK(Example), libsample.so, 1", display.contentDescription)
  }

  @Test
  fun buildsAndroidPermissionDisplayWithPermissionLabel() {
    val display = LibReferenceItemDisplay.create(
      reference = ReferenceRow(
        libName = "android.permission.CAMERA",
        rule = null,
        referredList = setOf("one"),
        type = PERMISSION,
        resolvedLabel = "Camera"
      ),
      colorfulRuleIcon = true,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "1"
    )

    assertEquals("Camera", display.label)
    assertFalse(display.italicLabel)
    assertEquals(com.absinthe.lc.rulesbundle.R.drawable.ic_lib_android, display.icon.drawableRes)
    assertEquals("android.permission.CAMERA", display.iconContentDescription)
    assertFalse(display.desaturateIcon)
    assertFalse(display.canOpenDetail)
    assertEquals(
      "Camera, android.permission.CAMERA, 1",
      display.contentDescription
    )
  }

  @Test
  fun buildsUnknownPermissionDisplayWithPermissionFallbackLabel() {
    val display = LibReferenceItemDisplay.create(
      reference = ReferenceRow(
        libName = "com.example.permission.UNKNOWN",
        rule = null,
        referredList = setOf("one"),
        type = PERMISSION
      ),
      colorfulRuleIcon = true,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "1"
    )

    assertEquals("Permission", display.label)
    assertFalse(display.italicLabel)
    assertEquals(
      "Permission, com.example.permission.UNKNOWN, 1",
      display.contentDescription
    )
  }

  @Test
  fun buildsPermissionDisplayWithFallbackWhenLabelMatchesPermissionName() {
    val permissionName = "android.permission.INTERNET"
    val display = LibReferenceItemDisplay.create(
      reference = ReferenceRow(
        libName = permissionName,
        rule = null,
        referredList = setOf("one"),
        type = PERMISSION,
        resolvedLabel = permissionName
      ),
      colorfulRuleIcon = true,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "1"
    )

    assertEquals("Permission", display.label)
    assertFalse(display.italicLabel)
  }

  @Test
  fun buildsMetadataDisplayWithMetadataLabel() {
    val display = LibReferenceItemDisplay.create(
      reference = ReferenceRow(
        libName = "com.example.feature",
        rule = null,
        referredList = setOf("one"),
        type = METADATA
      ),
      colorfulRuleIcon = true,
      notMarkedLabel = "Not marked",
      permissionFallbackLabel = "Permission",
      metadataLabel = "Metadata",
      countText = "1"
    )

    assertEquals("Metadata", display.label)
    assertFalse(display.italicLabel)
    assertEquals(R.drawable.ic_question, display.icon.drawableRes)
    assertEquals("Metadata, com.example.feature, 1", display.contentDescription)
  }

  @Test
  fun buildsPackageGroupDisplayWithWildcardSuffix() {
    val display = MultipleAppsIconItemDisplay.create(
      reference = ReferenceRow(
        libName = "com.example",
        rule = null,
        referredList = setOf("one", "two"),
        type = PACKAGE
      ),
      notMarkedLabel = "Not marked",
      packageLabel = "Package"
    )

    assertEquals("Package", display.label)
    assertFalse(display.italicLabel)
    assertEquals("com.example.*", display.libName)
    assertEquals("2", display.count)
    assertTrue(display.iconPackages.isEmpty())
    assertEquals("Package, com.example.*, 2", display.contentDescription)
  }

  @Test
  fun appendsLabelSuffixToMultipleAppsDisplay() {
    val display = MultipleAppsIconItemDisplay.create(
      reference = ReferenceRow(
        libName = "com.example",
        rule = null,
        referredList = setOf("one"),
        type = PACKAGE
      ),
      notMarkedLabel = "Not marked",
      packageLabel = "Package",
      labelSuffix = "(Example)"
    )

    assertEquals("Package(Example)", display.label)
    assertEquals("Package(Example), com.example.*, 1", display.contentDescription)
  }

  @Test
  fun buildsSharedUidDisplayWithUidValueInLabel() {
    val display = MultipleAppsIconItemDisplay.create(
      reference = ReferenceRow(
        libName = "android.uid.system",
        rule = null,
        referredList = setOf("one", "two"),
        type = SHARED_UID,
        iconPackages = listOf(object : ReferenceAppIcon {
          override val packageName = "one"
          override val uid = 1000
        })
      ),
      notMarkedLabel = "Not marked",
      packageLabel = "Package"
    )

    assertEquals("UID 1000", display.label)
    assertFalse(display.italicLabel)
    assertEquals("android.uid.system", display.libName)
    assertEquals("2", display.count)
    assertEquals("UID 1000, android.uid.system, 2", display.contentDescription)
  }

  @Test
  fun searchesResolvedPermissionLabel() {
    val reference = ReferenceRow(
      libName = "android.permission.CAMERA",
      rule = null,
      referredList = setOf("one"),
      type = PERMISSION,
      resolvedLabel = "Camera"
    )

    assertTrue(reference.matchesSearchQuery("camera", searchLabels))
  }

  @Test
  fun searchesVisibleCategoryLabels() {
    val metadata = ReferenceRow(
      libName = "com.example.feature",
      rule = null,
      referredList = setOf("one"),
      type = METADATA
    )
    val packageGroup = ReferenceRow(
      libName = "com.example",
      rule = null,
      referredList = setOf("one"),
      type = PACKAGE
    )
    val sharedUid = ReferenceRow(
      libName = "android.uid.system",
      rule = null,
      referredList = setOf("one"),
      type = SHARED_UID
    )

    assertTrue(metadata.matchesSearchQuery("metadata", searchLabels))
    assertTrue(packageGroup.matchesSearchQuery("package", searchLabels))
    assertTrue(sharedUid.matchesSearchQuery("uid", searchLabels))
  }
}
