package com.absinthe.libchecker.data.about

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.about.repository.AboutLibrariesRepository
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.util.withJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidAboutLibrariesRepository(private val context: Context) : AboutLibrariesRepository {
  override suspend fun libraries(): List<Library> = withContext(Dispatchers.IO) {
    Libs.Builder().withJson(context, R.raw.aboutlibraries).build().libraries
  }
}
