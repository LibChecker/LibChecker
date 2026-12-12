package com.absinthe.libchecker.domain.app.detail.action

import android.content.pm.PackageInfo
import com.absinthe.lc.rulesbundle.R
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceAction
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemContent
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceRequesterAccess
import com.absinthe.libchecker.domain.app.detail.related.RelatedAppDisplayData
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.utils.dex.DexOptimizationReader.DexFileOptimizationInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AppInstallSourceDisplayTest {

  @Test
  fun `builds related requester and unknown installer rows`() {
    val item = testItem("requester.package")
    val relatedApp = RelatedAppDisplayData(
      item = item,
      packageInfo = null,
      packageName = item.packageName,
      label = "Requester app",
      versionInfo = "1.0 (1)",
      abiInfo = "arm64-v8a",
      abiBadgeRes = null,
      isHarmony = false
    )
    val installedTime = AppInstalledTimeDisplayData("First", "Last")
    val dexoptInfo = DexFileOptimizationInfo(status = "speed", reason = "install")

    val display = buildDisplay(
      details = AppInstallSourceDetails(
        installSource = AppInstallSource(
          initiatingPackageName = null,
          originatingPackageName = item.packageName,
          installingPackageName = null
        ),
        installedTime = installedTime,
        dexoptInfo = dexoptInfo
      ),
      originatingApp = relatedApp,
      requesterAccess = AppInstallSourceRequesterAccess.Available
    )

    val requester = checkNotNull(display.originatingApp)
    assertEquals(AppInstallSourceItemContent.RelatedApp(relatedApp), requester.content)
    assertEquals(AppInstallSourceAction.OpenApp(item), requester.action)
    assertEquals(
      "Requester, Requester app, requester.package, 1.0 (1), arm64-v8a",
      requester.contentDescription
    )

    val installer = checkNotNull(display.installingApp)
    val status = installer.content as AppInstallSourceItemContent.Status
    assertNull(status.iconRes)
    assertEquals("Unknown", status.label)
    assertEquals("Shell or removed app", status.description)
    assertEquals("Installer, Unknown, Shell or removed app", installer.contentDescription)
    assertNull(installer.action)
    assertSame(installedTime, display.installedTime)
    assertSame(dexoptInfo, display.dexoptInfo)
  }

  @Test
  fun `both unknown roles share one visual status but announce their own title`() {
    val display = buildDisplay(
      details = AppInstallSourceDetails(AppInstallSource(null, null, null), null, null),
      requesterAccess = AppInstallSourceRequesterAccess.Available
    )
    val requester = checkNotNull(display.originatingApp)
    val installer = checkNotNull(display.installingApp)
    assertEquals(AppInstallSourceItemContent.Status(null, "Unknown", "Shell or removed app"), requester.content)
    assertEquals(requester.content, installer.content)
    assertEquals("Requester, Unknown, Shell or removed app", requester.contentDescription)
    assertEquals("Installer, Unknown, Shell or removed app", installer.contentDescription)
    assertNull(requester.action)
    assertNull(installer.action)
  }

  @Test
  fun `maps every unavailable requester state to its prompt action`() {
    val expectedActions = mapOf(
      AppInstallSourceRequesterAccess.ShizukuNotRunning to null,
      AppInstallSourceRequesterAccess.ShizukuLowVersion to null,
      AppInstallSourceRequesterAccess.ShizukuPermissionDenied to
        AppInstallSourceAction.RequestShizukuPermission
    )

    expectedActions.forEach { (access, expectedAction) ->
      val display = buildDisplay(
        details = AppInstallSourceDetails(
          installSource = AppInstallSource(
            initiatingPackageName = null,
            originatingPackageName = "requester.package",
            installingPackageName = "installer.package"
          ),
          installedTime = null,
          dexoptInfo = null
        ),
        requesterAccess = access
      )

      val requester = checkNotNull(display.originatingApp)
      val message = requester.content as AppInstallSourceItemContent.ShizukuPrompt
      assertEquals("Requester $access", message.name)
      assertEquals("Shizuku usage", message.usage)
      assertEquals("Detail $access", message.detail)
      assertEquals(expectedAction, requester.action)
    }
  }

  @Test
  fun `retains installer package as a non interactive label when related app data is unavailable`() {
    val display = buildDisplay(
      details = AppInstallSourceDetails(
        installSource = AppInstallSource(
          initiatingPackageName = null,
          originatingPackageName = "requester.package",
          installingPackageName = "installer.package"
        ),
        installedTime = null,
        dexoptInfo = null,
        isPreinstalled = true
      ),
      requesterAccess = AppInstallSourceRequesterAccess.Available
    )

    assertNull(display.originatingApp)
    val installer = checkNotNull(display.installingApp)
    val status = installer.content as AppInstallSourceItemContent.Status
    assertEquals("installer.package", status.label)
    assertNull(status.description)
    assertEquals("Installer, installer.package", installer.contentDescription)
    assertNull(installer.action)
  }

  @Test
  fun `only an unknown installer on a factory app is preinstalled, never its requester`() {
    val details = AppInstallSourceDetails(
      installSource = AppInstallSource(null, null, null),
      installedTime = null,
      dexoptInfo = null,
      isPreinstalled = true
    )
    val display = buildDisplay(details, requesterAccess = AppInstallSourceRequesterAccess.Available)
    val installer = checkNotNull(display.installingApp)
    val status = installer.content as AppInstallSourceItemContent.Status
    assertEquals(R.drawable.ic_lib_android, status.iconRes)
    assertEquals("Preinstalled app", status.label)
    assertEquals("Included in the system image", status.description)
    assertEquals("Installer, Preinstalled app, Included in the system image", installer.contentDescription)
    assertNull(installer.action)
    assertEquals("Requester, Unknown, Shell or removed app", display.originatingApp?.contentDescription)
    val unavailable = buildDisplay(details.copy(installSource = null), requesterAccess = AppInstallSourceRequesterAccess.Available)
    assertNull(unavailable.installingApp)
  }

  @Test
  fun `resolved installer always takes precedence over the factory label`() {
    val item = testItem("store.package")
    val store = RelatedAppDisplayData(
      item = item,
      packageInfo = PackageInfo().apply { packageName = item.packageName },
      packageName = item.packageName,
      label = "Store",
      versionInfo = "1",
      abiInfo = "arm64-v8a",
      abiBadgeRes = null,
      isHarmony = false
    )
    val details = AppInstallSourceDetails(AppInstallSource(null, null, item.packageName), null, null, isPreinstalled = true)
    val display = buildDisplay(details, installingApp = store, requesterAccess = AppInstallSourceRequesterAccess.Unsupported)
    assertEquals(AppInstallSourceItemContent.RelatedApp(store), display.installingApp?.content)
    assertEquals(AppInstallSourceAction.OpenApp(item), display.installingApp?.action)
    assertNull(display.originatingApp)
  }

  @Test
  fun `legacy Android never prompts for a requester and preserves independent sections`() {
    val time = AppInstalledTimeDisplayData("First", "Last")
    val dex = DexFileOptimizationInfo("speed", "install")
    val details = AppInstallSourceDetails(AppInstallSource(null, null, null), time, dex)
    val display = buildDisplay(details, requesterAccess = AppInstallSourceRequesterAccess.Unsupported)
    assertNull(display.originatingApp)
    assertEquals("Installer, Unknown, Shell or removed app", display.installingApp?.contentDescription)
    assertSame(time, display.installedTime)
    assertSame(dex, display.dexoptInfo)
    val oreo = buildDisplay(
      details.copy(dexoptInfo = null, isPreinstalled = true),
      requesterAccess = AppInstallSourceRequesterAccess.Unsupported
    )
    assertNull(oreo.originatingApp)
    assertEquals("Installer, Preinstalled app, Included in the system image", oreo.installingApp?.contentDescription)
    assertSame(time, oreo.installedTime)
    assertNull(oreo.dexoptInfo)
  }

  @Test
  fun `hides requester and installer when install source is unavailable`() {
    val display = buildDisplay(
      details = AppInstallSourceDetails(
        installSource = null,
        installedTime = null,
        dexoptInfo = null
      ),
      requesterAccess = AppInstallSourceRequesterAccess.ShizukuNotRunning
    )

    assertNull(display.originatingApp)
    assertNull(display.installingApp)
  }

  private fun buildDisplay(
    details: AppInstallSourceDetails,
    originatingApp: RelatedAppDisplayData? = null,
    installingApp: RelatedAppDisplayData? = null,
    requesterAccess: AppInstallSourceRequesterAccess
  ) = buildAppInstallSourceBottomSheetDisplay(
    request = AppInstallSourceDisplayRequest(
      details = details,
      originatingApp = originatingApp,
      installingApp = installingApp,
      requesterAccess = requesterAccess
    ),
    strings = strings
  )

  private fun testItem(packageName: String): LCItem {
    return LCItem(
      packageName = packageName,
      label = "Requester app",
      versionName = "1.0",
      versionCode = 1,
      installedTime = 0,
      lastUpdatedTime = 0,
      isSystem = false,
      abi = 0,
      features = 0,
      targetApi = 35,
      variant = 0
    )
  }

  private companion object {
    val promptAccesses = listOf(
      AppInstallSourceRequesterAccess.ShizukuNotRunning,
      AppInstallSourceRequesterAccess.ShizukuLowVersion,
      AppInstallSourceRequesterAccess.ShizukuPermissionDenied
    )

    val strings = AppInstallSourceDisplayStrings(
      originatingTitle = "Requester",
      installingTitle = "Installer",
      preinstalledAppName = "Preinstalled app",
      preinstalledDescription = "Included in the system image",
      unknownAppName = "Unknown",
      unknownPackageDescription = "Shell or removed app",
      shizukuUsage = "Shizuku usage",
      shizukuPrompts = promptAccesses.associateWith {
        ShizukuPromptStrings(
          appName = "Requester $it",
          detail = "Detail $it"
        )
      }
    )
  }
}
