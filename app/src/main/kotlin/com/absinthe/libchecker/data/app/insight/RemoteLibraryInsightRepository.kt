package com.absinthe.libchecker.data.app.insight

import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.api.request.RulesDocumentRequest
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightCatalog
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightDefinition
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightRepository
import com.absinthe.libchecker.domain.app.detail.insight.RemoteDocumentResult
import com.absinthe.libchecker.domain.app.detail.insight.isSafeLibraryInsightRemotePath
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.requireBoundedJsonDepth
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

class RemoteLibraryInsightRepository(
  private val request: RulesDocumentRequest,
  private val rulesRoots: () -> List<String>
) : LibraryInsightRepository {

  override suspend fun getCatalog(): RemoteDocumentResult<LibraryInsightCatalog> = fetch(CATALOG_PATH, MAX_CATALOG_BYTES)

  override suspend fun getDefinition(path: String): RemoteDocumentResult<LibraryInsightDefinition> {
    if (!isSafePath(path)) return RemoteDocumentResult.Failure
    return fetch(path, MAX_DEFINITION_BYTES)
  }

  override suspend fun getLookup(path: String): RemoteDocumentResult<JsonObject> {
    if (!isSafePath(path)) return RemoteDocumentResult.Failure
    return fetch(path, MAX_LOOKUP_BYTES)
  }

  private suspend inline fun <reified T> fetch(
    path: String,
    maxBytes: Int
  ): RemoteDocumentResult<T> = withContext(Dispatchers.IO) {
    if (!isSafePath(path)) return@withContext RemoteDocumentResult.Failure
    var foundFailure = false
    for (root in rulesRoots()) {
      val bytes = try {
        request.get(root + path, maxBytes)
      } catch (failure: NetworkFailure) {
        if (failure !is NetworkFailure.Http || failure.status != 404) foundFailure = true
        continue
      } ?: return@withContext RemoteDocumentResult.Failure
      coroutineContext.ensureActive()
      val value = runCatching {
        val text = bytes.decodeToString()
        requireBoundedJsonDepth(text)
        JsonUtil.json.decodeFromString<T>(text)
      }.getOrNull()
      if (value != null) return@withContext RemoteDocumentResult.Success(value)
      foundFailure = true
    }
    if (foundFailure) RemoteDocumentResult.Failure else RemoteDocumentResult.NotFound
  }

  private fun isSafePath(path: String): Boolean {
    return isSafeLibraryInsightRemotePath(path)
  }

  private companion object {
    const val CATALOG_PATH = "sdk-details/catalog.json"
    const val MAX_CATALOG_BYTES = 64 * 1024
    const val MAX_DEFINITION_BYTES = 128 * 1024
    const val MAX_LOOKUP_BYTES = 1024 * 1024
  }
}
