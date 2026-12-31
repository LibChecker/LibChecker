package com.absinthe.libchecker.data.app.insight

import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.api.InFlight
import com.absinthe.libchecker.api.SourceRace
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
  private val race: SourceRace = SourceRace(),
  private val rulesRoots: () -> List<String>
) : LibraryInsightRepository {

  private val documents = InFlight<Pair<String, Int>, ByteArray?>()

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
    val roots = rulesRoots()
    if (roots.isEmpty()) return@withContext RemoteDocumentResult.NotFound
    var onlyMissing = true
    try {
      race.fetch(roots, retry = { failure ->
        if (failure !is NetworkFailure.Http || failure.status != 404) onlyMissing = false
        failure is NetworkFailure
      }) { root ->
        val url = ApiUrls.file(root, path)
        val bytes = documents.get(url to maxBytes) { request.get(url, maxBytes) } ?: throw NetworkFailure.InvalidResponse()
        coroutineContext.ensureActive()
        val value = try {
          val text = bytes.decodeToString()
          requireBoundedJsonDepth(text)
          JsonUtil.json.decodeFromString<T>(text)
        } catch (failure: IllegalArgumentException) {
          throw NetworkFailure.InvalidResponse(failure)
        }
        RemoteDocumentResult.Success(value)
      }
    } catch (_: NetworkFailure) {
      if (onlyMissing) RemoteDocumentResult.NotFound else RemoteDocumentResult.Failure
    }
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
