package com.absinthe.libchecker.domain.app.detail.ui

import android.graphics.Color
import android.os.ParcelFileDescriptor
import androidx.core.graphics.drawable.toBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisTarget
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPresentationLoader
import com.absinthe.libchecker.domain.app.packageinfo.GetArchivePackageInfoUseCase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ArchiveHeaderIdentityInstrumentedTest {
  @Test
  fun twoVersionsOfTheSameAppUseTheirOwnLabelAndIcon() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val directory = File("/data/local/tmp/lc-archive-header-${UUID.randomUUID()}")
    fun shell(command: String) {
      ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }
    shell("mkdir -m 755 ${directory.path}")
    try {
      val asset = "assets/archive-header-versions.zip"
      shell("unzip -o -d ${directory.path} ${instrumentation.context.applicationInfo.sourceDir} $asset")
      shell("unzip -o -d ${directory.path} ${File(directory, asset).path}")
      shell("chmod 644 ${directory.path}/first.apks ${directory.path}/second.xapk")
      // The two AAPT2 fixtures use the same package, label and drawable IDs. Each has an additional feature-only color.
      for ((name, label, color) in listOf(Triple("first.apks", "Archive Red", Color.RED), Triple("second.xapk", "Archive Blue", Color.BLUE))) {
        val archive = File(directory, name)
        assertTrue("The shell must extract a readable $name", archive.canRead() && archive.length() > 0L)
        val info = checkNotNull(GetArchivePackageInfoUseCase()(archive))
        val app = checkNotNull(info.applicationInfo)
        assertEquals(1, app.splitSourceDirs.orEmpty().size)
        assertArrayEquals(app.splitSourceDirs, app.splitPublicSourceDirs)
        val staged = checkNotNull(File(app.sourceDir).parentFile)
        val root = checkNotNull(staged.parentFile?.parentFile)
        val copies = listOf("apks", "xapk").map { File(File(root, it), staged.name) }.filter { it.isDirectory }
        val bytes = copies.sumOf { it.listFiles().orEmpty().sumOf(File::length) }
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "Archive $name: directories=${copies.size} bytes=$bytes\n") })
        assertEquals("Only the selected parser may stage $name", listOf(staged), copies)
        val pm = instrumentation.targetContext.packageManager
        val resources = pm.getResourcesForApplication(app)
        val featureColor = resources.getIdentifier("from_split", "color", info.packageName)
        assertTrue("The feature split must participate in archive resource loading", featureColor != 0)
        assertEquals(Color.GREEN, resources.getColor(featureColor, null))
        if (name == "first.apks") {
          // Warm the framework's packageName + resource ID caches with version one.
          assertEquals(label, app.loadLabel(pm).toString())
          pm.getDrawable(info.packageName, app.icon, app)
        }
        val loader = GlobalContext.get().get<DetailPresentationLoader>()
        val state = DetailPackageState(DetailAnalysisTarget.Archive(name)).apply {
          archiveIdentity = loader.loadArchiveIdentity(info)
        }
        val title = loader.buildAppDetailHeaderTitleData(state, info, apkAnalyticsMode = true)
        assertEquals(label, title.appName)
        val icon = checkNotNull(title.archiveIdentity?.icon).toBitmap(24, 24)
        assertEquals(color, icon.getPixel(12, 12))
      }
    } finally {
      shell("rm -rf ${directory.path}")
    }
  }
}
