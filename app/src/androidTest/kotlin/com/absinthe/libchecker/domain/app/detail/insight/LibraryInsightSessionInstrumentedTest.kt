package com.absinthe.libchecker.domain.app.detail.insight

import android.content.pm.PackageInfo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.detail.presentation.DetailSessionAccess
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryInsightViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryInsightSessionInstrumentedTest {
  private val uuid = "AAAAAAAA-0000-4000-8000-BBBBBBBBBBBB"
  private val entry = LibraryInsightCatalog.Entry("fixture", listOf(uuid), "sdk-details/sdks/fixture/definition.json")
  private val catalog = LibraryInsightCatalog(1, listOf(entry))

  @Test
  fun failedPreloadIsRetriedWhenTheLibraryOpens() = runBlocking {
    var reads = 0
    val repository = repository(readCatalog = {
      if (++reads == 1) RemoteDocumentResult.Failure else RemoteDocumentResult.Success(catalog)
    }, readDefinition = {
      RemoteDocumentResult.Success(
        LibraryInsightDefinition(
          schemaVersion = 2,
          sdkId = entry.sdkId,
          targetUuids = entry.libraryUuids,
          probes = listOf(
            LibraryInsightDefinition.Probe(
              "asset",
              LibraryInsightDefinition.Source("package_file", "catalog.json", listOf("assets/statistics/v1/catalog.json")),
              LibraryInsightDefinition.Reader("file_sha256", 65536, 65536),
              listOf(LibraryInsightDefinition.Capture("digest", "sha256", maxResults = 1))
            )
          ),
          presentation = LibraryInsightDefinition.Presentation(
            listOf(LibraryInsightDefinition.Field(mapOf("default" to "Digest"), "digest", 1))
          )
        )
      )
    })
    withModel(repository) { model, session, _ ->
      model.preload()
      model.load(uuid, session, "en", nativeLibrary = false)
      val result = model.state.first { it is LibraryInsightUiState.Content } as LibraryInsightUiState.Content
      assertEquals(2, reads)
      assertTrue(result.content.summary.single().values.single().matches(Regex("[0-9a-f]{64}")))
    }
  }

  @Test
  fun destroyingTheDialogOwnerCancelsThePendingPreload() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    val repository = repository(readCatalog = {
      started.complete(Unit)
      try {
        awaitCancellation()
      } finally {
        cancelled.complete(Unit)
      }
    })
    withModel(repository) { model, session, store ->
      model.preload()
      model.load(uuid, session, "en", nativeLibrary = false)
      started.await()
      store.clear()
      cancelled.await()
      assertEquals(LibraryInsightUiState.Hidden, model.state.value)
    }
  }

  @Test
  fun switchingPackageWhileResolvingHidesTheOldRequest() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    val repository = repository(readCatalog = { RemoteDocumentResult.Success(catalog) }, readDefinition = {
      started.complete(Unit)
      try {
        awaitCancellation()
      } finally {
        cancelled.complete(Unit)
      }
    })
    withModel(repository) { model, session, _ ->
      model.preload()
      model.load(uuid, session, "en", nativeLibrary = false)
      started.await()
      assertEquals(LibraryInsightUiState.Loading, model.state.value)
      session.packageInfoStateFlow.value = PackageInfo().apply { packageName = "other.package" }
      cancelled.await()
      model.state.first { it == LibraryInsightUiState.Hidden }
    }
  }

  private class Session(info: PackageInfo) : DetailSessionAccess {
    override val packageInfoStateFlow = MutableStateFlow<PackageInfo?>(info)
    override val analysisId = 1L
    override val isInstalledTarget = true
    override suspend fun <T> readPackage(info: PackageInfo, read: suspend () -> T): T = read()
  }

  private suspend fun withModel(
    repository: LibraryInsightRepository,
    block: suspend (LibraryInsightViewModel, Session, ViewModelStore) -> Unit
  ) = withTimeout(10000) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    withContext(Dispatchers.Main.immediate) {
      val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
      }
      val factory = viewModelFactory {
        initializer { LibraryInsightViewModel(ResolveLibraryInsightUseCase(repository, LibraryInsightDefinitionValidator(), LibraryInsightProbeEngine()), repository) }
      }
      try {
        block(ViewModelProvider(owner, factory)[LibraryInsightViewModel::class.java], Session(info), owner.viewModelStore)
      } finally {
        owner.viewModelStore.clear()
      }
    }
  }

  private fun repository(
    readCatalog: suspend () -> RemoteDocumentResult<LibraryInsightCatalog>,
    readDefinition: suspend () -> RemoteDocumentResult<LibraryInsightDefinition> = { error("Unexpected definition read") }
  ) = object : LibraryInsightRepository {
    override suspend fun getCatalog() = readCatalog()
    override suspend fun getDefinition(path: String) = readDefinition()
    override suspend fun getLookup(path: String): RemoteDocumentResult<JsonObject> = error("Unexpected lookup read")
  }
}
