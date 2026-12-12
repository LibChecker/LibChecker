package com.absinthe.libchecker.data.statistics

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import com.absinthe.libchecker.utils.dex.MAX_BUFFERED_DEX_BYTES
import com.absinthe.libchecker.utils.dex.ZipDexContainer2
import com.absinthe.libchecker.utils.dex.sharedDexReadBudget
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.File
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PackageEvidenceInstrumentedTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  private fun dexQuery(descriptor: String) = StatisticArtifactQuery.DexClasses(
    listOf(StatisticDexClassQuery(name = StatisticStringPattern(StatisticStringOperator.EQUAL, descriptor)))
  )

  // Use an existing readable APK as the revision; only the archive reader is substituted.
  private class DexFixture(private val files: List<ByteArray>) {
    constructor(count: Int) : this(Collections.nCopies(count, dex("Lsample/Found;")))

    companion object {
      fun dex(descriptor: String) = MemoryDataStore().also {
        val definition = ImmutableClassDef(descriptor, 1, "Ljava/lang/Object;", null, null, null, null, null)
        DexPool.writeTo(it, ImmutableDexFile(Opcodes.getDefault(), listOf(definition)))
      }.data
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    val source = AnalysisSource.Archive(
      PackageInfo().apply {
        packageName = context.packageName
        applicationInfo = ApplicationInfo().apply { sourceDir = context.applicationInfo.sourceDir }
      }
    )
    private val entries = files.mapIndexed { index, dex ->
      ZipEntry(if (index == 0) "classes.dex" else "classes${index + 1}.dex").apply { size = dex.size.toLong() }
    }
    var oversized = false
    var corrupt = false
    var opens = 0
    var closes = 0
    var inputs = 0
    val repository = AndroidStatisticEvidenceRepository(context.packageManager, GlobalContext.get().get()) { open() }

    fun open(): IZipFile {
      opens++
      return object : IZipFile {
        override fun getZipEntries() = Collections.enumeration(entries)

        override fun getEntry(name: String): ZipEntry {
          val entry = entries.first { it.name == name }
          return if (oversized && entry === entries.first()) ZipEntry(entry).apply { size = MAX_BUFFERED_DEX_BYTES + 1 } else entry
        }

        override fun getInputStream(entry: ZipEntry) = run {
          inputs++
          val dex = files[entries.indexOf(entry)]
          if (corrupt && entry === entries.first()) ByteArray(dex.size).inputStream() else dex.inputStream()
        }

        override fun close() {
          closes++
        }
      }
    }
  }

  @Test
  fun scansTwentyDexEntriesWithOneOpenAndStopsAtFirstCompleteMatch() {
    val unshared = DexFixture(20)
    val legacy = object : ZipDexContainer2(File(InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.sourceDir), Opcodes.getDefault()) {
      override fun getZipFile() = unshared.open()
    }
    for (entry in legacy.dexEntryNames) {
      assertEquals("Lsample/Found;", checkNotNull(legacy.getEntry(entry)).dexFile.classes.single().type)
    }
    assertEquals(21, unshared.opens)
    assertEquals(unshared.opens, unshared.closes)
    val fixture = DexFixture(20)
    val absent = dexQuery("Lsample/Missing;")
    val found = dexQuery("Lsample/Found;")
    assertEquals(false, fixture.repository.matchesAll(fixture.source, setOf(absent))[absent])
    assertEquals(20, fixture.inputs)
    assertEquals(unshared.inputs, fixture.inputs)
    assertEquals(1, fixture.opens)
    assertEquals(1, fixture.closes)
    InstrumentationRegistry.getInstrumentation().sendStatus(
      0,
      android.os.Bundle().apply {
        putString("stream", "DEX archive opens: entries=${fixture.inputs} unshared=${unshared.opens} borrowed=${fixture.opens}\n")
      }
    )
    assertEquals(true, fixture.repository.matchesAll(fixture.source, setOf(found))[found])
    assertEquals(21, fixture.inputs)
    assertEquals(2, fixture.opens)
    assertEquals(2, fixture.closes)
    assertEquals(mapOf(found to true, absent to false), fixture.repository.matchesAll(fixture.source, setOf(found, absent)))
    assertEquals(2, fixture.opens)
  }

  @Test
  fun oversizedAndCorruptEntriesKeepLaterHitsAndRetryUnknownResults() {
    val absent = dexQuery("Lsample/Missing;")
    val found = dexQuery("Lsample/Found;")
    for (oversized in listOf(true, false)) {
      val fixture = DexFixture(2)
      fixture.oversized = oversized
      fixture.corrupt = !oversized
      val first = fixture.repository.matchesAll(fixture.source, setOf(found, absent))
      assertEquals(mapOf(found to true), first)
      assertEquals(if (oversized) 1 else 2, fixture.inputs)
      fixture.oversized = false
      fixture.corrupt = false
      assertEquals(true, fixture.repository.matchesAll(fixture.source, setOf(found))[found])
      assertEquals(2, fixture.opens)
      assertEquals(false, fixture.repository.matchesAll(fixture.source, setOf(absent))[absent])
      assertEquals(3, fixture.opens)
      assertEquals(3, fixture.closes)
    }
  }

  @Test
  fun invalidDexStringsKeepEarlierAndLaterHitsAndRetryUnknownResults() {
    val middle = "Lsample/Middle;"
    val original = DexFixture.dex(middle)
    val damaged = original.copyOf()
    val dex = DexBackedDexFile(null, damaged)
    val index = dex.stringSection.indexOf(middle)
    val offset = dex.buffer.readSmallUint(dex.stringSection.getOffset(index))
    // These ASCII descriptors have a one-byte length. Leave the terminator one byte too far away.
    damaged[offset] = (middle.length - 1).toByte()
    val fixture = DexFixture(listOf(DexFixture.dex("Lsample/First;"), damaged, DexFixture.dex("Lsample/Last;")))
    val first = dexQuery("Lsample/First;")
    val repaired = dexQuery(middle)
    val last = dexQuery("Lsample/Last;")
    val missing = dexQuery("Lsample/Missing;")
    val queries = setOf(first, repaired, last, missing)
    assertEquals(mapOf(first to true, last to true), fixture.repository.matchesAll(fixture.source, queries))
    assertEquals(3, fixture.inputs)
    original.copyInto(damaged)
    val complete = mapOf(first to true, repaired to true, last to true, missing to false)
    assertEquals(complete, fixture.repository.matchesAll(fixture.source, queries))
    assertEquals(6, fixture.inputs)
    assertEquals(complete, fixture.repository.matchesAll(fixture.source, queries))
    assertEquals(2, fixture.opens)
    assertEquals(2, fixture.closes)
  }

  @Test(timeout = 10_000)
  fun cancellationReleasesTheBorrowedArchiveAndSharedDexBudget() {
    val fixture = DexFixture(2)
    val query = dexQuery("Lsample/Found;")
    assertThrows(CancellationException::class.java) {
      fixture.repository.matchesAll(fixture.source, setOf(query), checkCancellation = {
        if (fixture.inputs > 0) throw CancellationException()
      })
    }
    assertEquals(1, fixture.inputs)
    assertEquals(1, fixture.closes)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val reader = FutureTask {
      sharedDexReadBudget.withEntry(1, {}) {
        entered.countDown()
        release.await()
      }
    }
    Thread(reader).start()
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      // Release the competing reader only once we have waited. The test timeout
      // catches a leaked permit without assuming how many times the budget polls.
      sharedDexReadBudget.withEntry(MAX_BUFFERED_DEX_BYTES, release::countDown) {
        // With all bytes reserved, a second scan must stop before opening an entry.
        val cancelAt = SystemClock.elapsedRealtime() + 100
        assertThrows(CancellationException::class.java) {
          fixture.repository.matchesAll(fixture.source, setOf(query), checkCancellation = {
            if (fixture.opens == 2 && SystemClock.elapsedRealtime() >= cancelAt) throw CancellationException()
          })
        }
        assertEquals(1, fixture.inputs)
        assertEquals(2, fixture.closes)
      }
    } finally {
      release.countDown()
      reader.get(5, TimeUnit.SECONDS)
    }
    assertEquals(true, fixture.repository.matchesAll(fixture.source, setOf(query))[query])
    assertEquals(3, fixture.opens)
    assertEquals(3, fixture.closes)
  }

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
    assertNull(repository.matchesAll(AnalysisSource.Archive(info), setOf(query))[query])

    file.writeBytes(valid)
    check(file.setLastModified(modified))
    assertEquals(modified, file.lastModified())
    assertEquals(true, repository.matchesAll(AnalysisSource.Archive(info), setOf(query))[query])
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
    val row = LCItem(info.packageName, "app", "1", info.getVersionCode(), info.firstInstallTime, info.lastUpdateTime, false, 0, 0, 35, 0)
    assertEquals(mapOf(explicit to true, missing to false, adaptive to true), repository.matchesAll(row, queries))
    assertEquals(1, lookups)

    val noIcon = PackageInfo().apply {
      packageName = info.packageName
      applicationInfo = ApplicationInfo(checkNotNull(info.applicationInfo)).apply { icon = 0 }
    }
    assertEquals(mapOf(adaptive to false), repository.matchesAll(AnalysisSource.Installed(noIcon), setOf(adaptive)))
    assertEquals(1, lookups)

    val stale = row.copy(installedTime = info.firstInstallTime - 1)
    assertEquals(emptyMap<StatisticArtifactQuery, Boolean>(), repository.matchesAll(stale, queries))
    assertEquals(2, lookups)
  }
}
