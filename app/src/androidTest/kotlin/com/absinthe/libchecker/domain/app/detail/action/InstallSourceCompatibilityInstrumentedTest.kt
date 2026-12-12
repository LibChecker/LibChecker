package com.absinthe.libchecker.domain.app.detail.action

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.descendants
import androidx.core.view.drawToBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.entity.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.detail.feature.GetAppDetailFeaturesUseCase
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInstallSourceBSDFragment
import com.absinthe.libchecker.domain.app.detail.ui.view.FeatureLabelView
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.view.app.AppItemView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class InstallSourceCompatibilityInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun entryRequiresCurrentUserInstallationButNotAnEnabledApp() = runBlocking {
    val readFeatures = GlobalContext.get().get<GetAppDetailFeaturesUseCase>()
    val app = ApplicationInfo(context.packageManager.getApplicationInfo("android", 0))
    val info = PackageInfo().apply {
      packageName = app.packageName
      applicationInfo = app
    }
    assertNotNull(app.sourceDir)
    suspend fun hasEntry(): Boolean {
      val result = readFeatures(info, cachedFeatures = CURRENT_FEATURE_SCAN, isApk = false)
      return result.features.any { it.featureType == Features.Ext.APPLICATION_INSTALL_SOURCE }
    }
    app.flags = app.flags and ApplicationInfo.FLAG_INSTALLED.inv()
    assertFalse("System image alone is not an installation", hasEntry())
    app.flags = app.flags or ApplicationInfo.FLAG_INSTALLED
    app.enabled = false
    assertTrue("Disabling a package must not hide installation details", hasEntry())
  }

  @Test
  fun opensInstallationSourceForFactorySystemAppWithoutInstaller() {
    val pm = context.packageManager
    val target = listOf("com.android.settings", "com.android.systemui", "android").firstOrNull { name ->
      runCatching {
        val flags = pm.getApplicationInfo(name, 0).flags

        @Suppress("DEPRECATION")
        val installer = pm.getInstallerPackageName(name)
        flags and ApplicationInfo.FLAG_SYSTEM != 0 && flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0 && installer == null
      }.getOrDefault(false)
    }
    assumeTrue("No factory system package without an installer", target != null)
    assertInstallerStatus(
      checkNotNull(target),
      R.string.snapshot_preinstalled_app,
      R.string.lib_detail_app_install_source_preinstalled_detail
    )
  }

  @Test
  fun opensInstallationSourceForOrdinaryAppWithoutInstaller() {
    val target = context.packageName

    @Suppress("DEPRECATION")
    val installer = context.packageManager.getInstallerPackageName(target)
    assumeTrue(
      "Test app must be a regular package without an installer",
      context.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0 && installer == null
    )
    assertInstallerStatus(
      target,
      R.string.lib_detail_app_install_source_empty,
      R.string.lib_detail_app_install_source_empty_detail
    )
  }

  @Test
  fun sourceSheetSurvivesRecreationButClosesOnInPlaceReferenceReturn() {
    val origin = context.packageName
    val target = "com.android.settings"
    val tag = AppInstallSourceBSDFragment::class.java.name
    ActivityScenario.launch<AppDetailActivity>(detailIntent(origin)).use { scenario ->
      scenario.awaitUi("Origin detail must be loaded") { it.loadedSource() == origin }
      scenario.onActivity { it.startActivity(detailIntent(target).putExtra(EXTRA_REFERENCE_ORIGIN, origin)) }
      scenario.openSource(target)
      fun awaitSheet() = scenario.awaitUi("Expected the installation sheet for $target") { activity ->
        val sheet = activity.supportFragmentManager.findFragmentByTag(tag) as? AppInstallSourceBSDFragment ?: return@awaitUi false
        if (activity.loadedSource() != target || sheet.arguments?.getString(EXTRA_PACKAGE_NAME) != target) return@awaitUi false
        val root = sheet.view as? ViewGroup ?: return@awaitUi false
        val title = activity.getString(R.string.lib_detail_app_install_source_installing_package)
        val cards = root.descendants.filterIsInstance<AppItemView>().filter { it.isShown }.toList()
        if (cards.none { it.contentDescription?.startsWith(title) == true && it.getGlobalVisibleRect(Rect()) }) return@awaitUi false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) assertEquals("No requester or Shizuku prompt before R", 1, cards.size)
        true
      }
      awaitSheet()
      scenario.recreate()
      awaitSheet()
      // Package removal invokes the host's reference-back callback without pausing the dialog.
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      scenario.awaitUi("Reference return must restore the original app") { it.loadedSource() == origin }
      scenario.onActivity {
        it.supportFragmentManager.executePendingTransactions()
        assertNull("The previous app's installation sheet must be removed", it.supportFragmentManager.findFragmentByTag(tag))
      }
    }
  }

  private fun detailIntent(target: String) = Intent(context, AppDetailActivity::class.java).putExtra(EXTRA_PACKAGE_NAME, target)

  private fun AppDetailActivity.loadedSource() = ViewModelProvider(this)[DetailViewModel::class.java].loadedPackageSource

  private fun ActivityScenario<AppDetailActivity>.openSource(target: String) {
    awaitUi("Installation source entry not clickable for $target") { activity ->
      if (activity.loadedSource() != target) return@awaitUi false
      val label = activity.getString(R.string.lib_detail_app_install_source_title)
      val entry = (activity.window.decorView as ViewGroup).descendants.filterIsInstance<FeatureLabelView>()
        .firstOrNull { it.contentDescription == label && it.isShown && it.getGlobalVisibleRect(Rect()) }
      entry?.performClick() == true
    }
  }

  private fun assertInstallerStatus(target: String, @StringRes labelRes: Int, @StringRes descriptionRes: Int) {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(target)).use { scenario ->
      scenario.openSource(target)
      scenario.awaitUi("Expected a visible installer status card for $target") { activity ->
        val sheet = activity.supportFragmentManager.fragments.filterIsInstance<AppInstallSourceBSDFragment>().singleOrNull()
          ?: return@awaitUi false
        val root = sheet.view as? ViewGroup ?: return@awaitUi false
        val title = activity.getString(R.string.lib_detail_app_install_source_installing_package)
        val label = activity.getString(labelRes)
        val description = activity.getString(descriptionRes)
        val cards = root.descendants.filterIsInstance<AppItemView>().filter { it.isShown }.toList()
        val card = cards.singleOrNull { it.contentDescription == "$title, $label, $description" }
          ?: return@awaitUi false
        if (card.isLayoutRequested || !card.getGlobalVisibleRect(Rect())) return@awaitUi false
        assertStatusCard(card, label, description)
        val requester = activity.getString(R.string.lib_detail_app_install_source_originating_package)
        val unknown = activity.getString(R.string.lib_detail_app_install_source_empty)
        val unknownDetail = activity.getString(R.string.lib_detail_app_install_source_empty_detail)
        cards.singleOrNull { it.contentDescription == "$requester, $unknown, $unknownDetail" }?.let {
          assertStatusCard(it, unknown, unknownDetail)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) assertEquals(1, cards.size)
        true
      }
    }
  }

  private fun assertStatusCard(card: AppItemView, label: String, description: String) {
    val icon = checkNotNull(card.findViewById<ImageView>(R.id.install_source_icon))
    val heading = checkNotNull(card.findViewById<TextView>(R.id.install_source_label))
    val body = checkNotNull(card.findViewById<TextView>(R.id.install_source_description))
    assertTrue(listOf(icon, heading, body).all { it.isShown && it.width > 0 && it.height > 0 })
    assertNotNull(icon.drawable)
    assertEquals(label, heading.text.toString())
    assertEquals(description, body.text.toString())
    assertFalse(card.hasOnClickListeners())
    assertFalse(card.isClickable)
    assertFalse(card.container.isShown)
    if (label == card.context.getString(R.string.lib_detail_app_install_source_empty)) {
      assertNull(icon.imageTintList)
      // Compare the actual rendered size; resizing an attached adaptive icon changes its mask.
      val reference = AppItemView(card.context).container.icon
      reference.measure(
        View.MeasureSpec.makeMeasureSpec(icon.width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(icon.height, View.MeasureSpec.EXACTLY)
      )
      reference.layout(0, 0, icon.width, icon.height)
      assertTrue("Unknown source must use the default app icon", reference.drawToBitmap().sameAs(icon.drawToBitmap()))
    }
  }

  private fun ActivityScenario<AppDetailActivity>.awaitUi(message: String, condition: (AppDetailActivity) -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 30_000
    var ready = false
    while (!ready && SystemClock.uptimeMillis() < deadline) {
      onActivity { ready = condition(it) }
      if (!ready) SystemClock.sleep(20)
    }
    assertTrue(message, ready)
  }

  @Test
  fun distinguishesSystemImageFromInstalledDebugAppAndMissingTarget() = runBlocking {
    val resolver = GlobalContext.get().get<DetailAppInfoResolver>()
    val framework = checkNotNull(resolver.getAppInstallSourceDetails("android"))
    val app = checkNotNull(resolver.getAppInstallSourceDetails(context.packageName))
    assertTrue(framework.isPreinstalled)
    assertFalse(app.isPreinstalled)
    assertNotNull(app.installedTime)
    assertNull(resolver.getAppInstallSourceDetails("${context.packageName}.missing"))
  }

  @Test
  @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.Q)
  fun legacyLookupExposesOnlyTheInstallerAndDistinguishesMissingTargets() {
    val installed = GlobalContext.get().get<InstalledAppRepository>()
    for (target in listOf("android", context.packageName)) {
      @Suppress("DEPRECATION")
      val installer = context.packageManager.getInstallerPackageName(target)
      assertEquals(AppInstallSource(null, null, installer), installed.getInstallSource(target))
    }
    assertNull(installed.getInstallSource("${context.packageName}.missing"))
  }

  @Test
  @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.O_MR1)
  fun oreoRetainsInstallationInformationWithoutDexopt() = runBlocking {
    val resolver = GlobalContext.get().get<DetailAppInfoResolver>()
    val app = checkNotNull(resolver.getAppInstallSourceDetails(context.packageName))
    assertNotNull(app.installSource)
    assertNotNull(app.installedTime)
    assertNull(app.dexoptInfo)
  }
}
