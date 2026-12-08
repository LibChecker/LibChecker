package com.absinthe.libchecker.domain.app.detail.action

import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackageShareCacheTest {
  @get:Rule
  val cache = TemporaryFolder()

  @Test
  fun repeatedNamesRemainIndependentAndPendingExportsSurvivePruning() {
    val first = PackageShareCache.publish(cache.root, "app.apks") { it.writeText("first") }
    val second = PackageShareCache.publish(cache.root, "app.apks") { it.writeText("second") }
    assertEquals("first", first.readText())
    assertEquals("second", second.readText())
    val id = checkNotNull(first.parentFile).name
    assertEquals(first, PackageShareCache.resolve(cache.root, id, first.name))
    PackageShareCache.retain(id)
    try {
      PackageShareCache.prune(cache.root, Long.MAX_VALUE)
      assertTrue(first.isFile)
      assertFalse(second.exists())
    } finally {
      PackageShareCache.release(id)
    }
    PackageShareCache.prune(cache.root, Long.MAX_VALUE)
    assertFalse(first.exists())
  }

  @Test
  fun failedOrCancelledCopiesLeaveNoPartialArtifact() {
    val failed = runCatching {
      PackageShareCache.publish(cache.root, "app.apk") {
        it.writeText("partial")
        throw IOException("interrupted")
      }
    }
    assertTrue(failed.exceptionOrNull() is IOException)
    val cancelled = runCatching {
      PackageShareCache.publish(cache.root, "app.apk") { file ->
        file.outputStream().use { output ->
          "bytes".byteInputStream().copyPackageTo(output, Job().apply { cancel() })
        }
      }
    }
    assertTrue(cancelled.exceptionOrNull() is CancellationException)
    assertTrue(File(cache.root, "shared_apk").listFiles()!!.isEmpty())
  }

  @Test
  fun restoredIdentifiersCannotEscapeOrSelectAnUnpublishedFile() {
    val id = UUID.randomUUID().toString()
    for ((directory, name) in listOf("../other" to "app.apk", id to "../app.apk", id to ".partial")) {
      assertTrue(runCatching { PackageShareCache.resolve(cache.root, directory, name) }.isFailure)
    }
  }
}
