package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.isComponentType
import com.absinthe.libchecker.domain.rules.RuleCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

class BuildLibReferenceDetailDialogRequestUseCase(private val ruleCatalog: RuleCatalog) {

  suspend operator fun invoke(
    name: String,
    @LibType type: Int
  ): LibReferenceDetailDialogRequest? = withContext(Dispatchers.IO) {
    if (type != NATIVE && !isComponentType(type) && type != ACTION) {
      return@withContext null
    }

    LibReferenceDetailDialogRequest(
      name = name,
      type = type,
      regexName = ruleCatalog.getReferenceRule(name, type)?.regexName
    )
  }
}

data class LibReferenceDetailDialogRequest(
  val name: String,
  @LibType val type: Int,
  val regexName: String?
)
