package com.absinthe.libchecker.domain.app.detail.insight

import kotlinx.serialization.json.JsonObject

interface LibraryInsightRepository {
  suspend fun getCatalog(): RemoteDocumentResult<LibraryInsightCatalog>

  suspend fun getDefinition(path: String): RemoteDocumentResult<LibraryInsightDefinition>

  suspend fun getLookup(path: String): RemoteDocumentResult<JsonObject>
}
