package com.absinthe.libchecker.domain

import com.absinthe.libchecker.database.RulesRepository

internal class InvalidDatabaseDependency {
  fun rules() = RulesRepository
}
