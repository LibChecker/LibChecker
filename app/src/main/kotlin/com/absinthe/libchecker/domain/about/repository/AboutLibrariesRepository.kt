package com.absinthe.libchecker.domain.about.repository

import com.mikepenz.aboutlibraries.entity.Library

interface AboutLibrariesRepository {
  suspend fun libraries(): List<Library>
}
