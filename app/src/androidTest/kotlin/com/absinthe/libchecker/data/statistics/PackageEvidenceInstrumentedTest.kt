package com.absinthe.libchecker.data.statistics

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PackageEvidenceInstrumentedTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun retriesCorruptArchiveEvenWhenRepairPreservesRevision() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val repository = AndroidStatisticEvidenceRepository(context.packageManager, GlobalContext.get().get())
    val file = temporaryFolder.newFile("base.apk")
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("assets/evidence"))
      zip.closeEntry()
    }
    val valid = file.readBytes()
    file.writeBytes(ByteArray(valid.size))
    val modified = file.lastModified()
    val info = PackageInfo().apply {
      packageName = context.packageName
      applicationInfo = ApplicationInfo().apply { sourceDir = file.path }
    }
    val query = StatisticArtifactQuery.ArchiveEntries(listOf("assets/evidence"))
    assertEquals(false, repository.matchesAll(AnalysisSource.Archive(info), setOf(query))[query])

    file.writeBytes(valid)
    check(file.setLastModified(modified))
    assertEquals(modified, file.lastModified())
    assertEquals(true, repository.matchesAll(AnalysisSource.Archive(info), setOf(query))[query])
  }

  @Test
  fun archivePermissionsAndLibrariesNeverComeFromAnInstallationWithTheSameName() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val installed = GlobalContext.get().get<InstalledAppRepository>()
    var lookups = 0
    val counted = object : InstalledAppRepository by installed {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        lookups++
        return PackageInfo().apply { requestedPermissions = arrayOf("installed.only") }
      }
    }
    val file = temporaryFolder.newFile("archive.apk")
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("lib/arm64-v8a/libarchive.so"))
      zip.closeEntry()
    }
    val extracted = temporaryFolder.newFolder()
    extracted.resolve("libinstalled.so").createNewFile()
    val archive = PackageInfo().apply {
      packageName = context.packageName
      requestedPermissions = arrayOf("archive.only", "implicit")
      requestedPermissionsFlags = intArrayOf(0, PackageInfo.REQUESTED_PERMISSION_IMPLICIT)
      applicationInfo = ApplicationInfo().apply {
        sourceDir = file.path
        nativeLibraryDir = extracted.path
      }
    }
    val repository = AndroidStatisticEvidenceRepository(context.packageManager, counted)
    val expected = mapOf(
      StatisticArtifactQuery.RequestedPermissions(listOf("installed.only")) to false,
      StatisticArtifactQuery.RequestedPermissions(listOf("archive.only")) to true,
      StatisticArtifactQuery.RequestedPermissions(listOf("implicit")) to false,
      StatisticArtifactQuery.NativeLibrary("libarchive.so") to true,
      StatisticArtifactQuery.NativeLibrary("libinstalled.so") to false
    )
    assertEquals(expected, repository.matchesAll(AnalysisSource.Archive(archive), expected.keys))
    assertEquals(0, lookups)
    assertEquals(true, repository.matches(archive.packageName, StatisticArtifactQuery.RequestedPermissions(listOf("installed.only"))))
    assertEquals(1, lookups)
  }

  @Test
  fun batchesPermissionLookupsAndResolvesOnlyThePrimaryIcon() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val installed = GlobalContext.get().get<InstalledAppRepository>()
    val info = checkNotNull(installed.getPackageInfo(context.packageName))
    var lookups = 0
    val counted = object : InstalledAppRepository by installed {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
        assertEquals(PackageManager.GET_PERMISSIONS, flags)
        assertEquals(false, resolveFrozenArchiveInfo)
        lookups++
        return checkNotNull(installed.getPackageInfo(packageName, flags, resolveFrozenArchiveInfo)).apply {
          requestedPermissions = arrayOf("example.permission.SPLIT", "example.permission.IMPLICIT")
          requestedPermissionsFlags = intArrayOf(0, PackageInfo.REQUESTED_PERMISSION_IMPLICIT)
        }
      }
    }
    val repository = AndroidStatisticEvidenceRepository(context.packageManager, counted)
    val explicit = StatisticArtifactQuery.RequestedPermissions(listOf("example.permission.SPLIT"))
    val missing = StatisticArtifactQuery.RequestedPermissions(listOf("example.permission.IMPLICIT"))
    val adaptive = StatisticArtifactQuery.ApplicationIconTraits(listOf("adaptive"))
    val queries = setOf(explicit, missing, adaptive)
    assertEquals(mapOf(explicit to true, missing to false, adaptive to true), repository.matchesAll(info.packageName, queries))
    assertEquals(1, lookups)

    val noIcon = PackageInfo().apply {
      packageName = info.packageName
      applicationInfo = ApplicationInfo(checkNotNull(info.applicationInfo)).apply { icon = 0 }
    }
    assertEquals(mapOf(adaptive to false), repository.matchesAll(AnalysisSource.Installed(noIcon), setOf(adaptive)))
    assertEquals(1, lookups)
  }
}
