package com.absinthe.libchecker.domain.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import java.io.File
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnalysisSourceTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun sharesSuccessfulIdentitiesOnlyWithinOneRevisionAndSession() {
    val files = listOf("base.apk", "feature.apk").map { folder.newFile(it) }
    val info = PackageInfo().apply {
      packageName = "sample.app"
      applicationInfo = ApplicationInfo().apply {
        sourceDir = files.first().path
        splitSourceDirs = arrayOf(files.last().path, files.last().path)
      }
    }
    val reads = mutableListOf<File>()
    var broken = true
    fun identity(file: File): Map<String, String> {
      reads += file
      val fields = mutableMapOf("package" to info.packageName)
      if (file == files.last()) {
        if (broken) error("transient failure")
        fields["split"] = "feature"
      }
      return fields
    }
    val source = AnalysisSource.Archive(info)
    assertThrows(CancellationException::class.java) {
      source.resolveApks({ if (reads.isNotEmpty()) throw CancellationException() }, ::identity)
    }
    assertEquals(files.take(1), reads)
    reads.clear()
    assertFalse(source.resolveApks({}, ::identity).complete)
    assertEquals(files, reads)
    broken = false
    reads.clear()
    repeat(4) {
      val resolved = source.resolveApks({}, ::identity)
      assertTrue(resolved.complete)
      assertEquals(files, resolved.files)
    }
    assertEquals(files, reads)
    files.last().writeText("replacement")
    assertTrue(source.resolveApks({}, ::identity).complete)
    assertEquals(files + files, reads)
    AnalysisSource.Archive(info).resolveApks({}, ::identity)
    assertEquals(files + files + files, reads)
  }
}
