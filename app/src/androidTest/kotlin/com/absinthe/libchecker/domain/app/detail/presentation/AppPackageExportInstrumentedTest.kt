package com.absinthe.libchecker.domain.app.detail.presentation

import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.detail.action.ExtractNativeLibraryUseCase
import com.absinthe.libchecker.domain.app.detail.presentation.DetailOperationState.State
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AppPackageExportInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun interruptedLibraryCopyPreservesExistingFile() {
    val cache = File(context.cacheDir, "elf-test-${Uuid.random()}").apply { mkdir() }
    try {
      val directory = File(cache, "libs").apply { mkdir() }
      val previous = File(directory, "lib.so").apply { writeText("previous") }
      val interrupted = object : InputStream() {
        override fun read(): Int = throw IOException("interrupted")
      }
      val result = runCatching {
        GlobalContext.get().get<ExtractNativeLibraryUseCase>().writeElfToDownloads("libs", previous.name, interrupted, cache)
      }
      assertTrue(result.exceptionOrNull() is IOException)
      assertEquals("previous", previous.readText())
      assertEquals(listOf(previous), directory.listFiles()!!.toList())
    } finally {
      cache.deleteRecursively()
    }
  }

  @Test
  fun restoredPickerWritesOriginalFileOnceAndMissingSourcePreservesDestination() = runBlocking {
    val cache = File(context.cacheDir, "export-test-${Uuid.random()}").apply { mkdir() }
    val loader = GlobalContext.get().get<DetailActionLoader>()
    val first = DetailOperationState(this, loader)
    val restored = DetailOperationState(this, loader)
    val missing = DetailOperationState(this, loader)
    try {
      first.restore(cache, null)
      assertTrue(first.prepare(cache, context.packageName, export = true))
      val ready = withTimeout(60_000) { first.state.first { it !is State.Preparing } } as State.Ready
      assertTrue(first.claim(ready))
      assertFalse(first.claim(ready))
      first.cancelPreparation()
      assertFalse(first.prepare(cache, context.packageName, export = true))
      val saved = Bundle().also(first::save)
      first.close()
      restored.restore(cache, saved)
      val target = File(cache, "destination.apk")
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
      restored.destination(uri)
      restored.destination(null)
      assertEquals(State.Exported, withTimeout(60_000) { restored.state.first { it != State.Writing } })
      assertTrue(restored.acknowledge(State.Exported))
      restored.restore(cache, saved)
      assertEquals(State.Idle, restored.state.value)
      val original = ready.action.shareFile.file
      original.source().buffer().use { expected ->
        target.source().buffer().use { actual ->
          while (!expected.exhausted()) {
            expected.request(8192)
            val bytes = expected.readByteString(minOf(8192L, expected.buffer.size))
            assertEquals(bytes, actual.readByteString(bytes.size.toLong()))
          }
          assertTrue(actual.exhausted())
        }
      }
      assertTrue(original.delete())
      target.writeText("previous")
      missing.restore(cache, saved)
      missing.destination(uri)
      assertEquals(State.Failed, withTimeout(60_000) { missing.state.first { it != State.Writing } })
      assertEquals("previous", target.readText())
    } finally {
      first.close()
      restored.close()
      missing.close()
      cache.deleteRecursively()
    }
  }
}
