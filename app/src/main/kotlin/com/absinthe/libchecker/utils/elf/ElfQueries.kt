package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.domain.app.detail.action.AppElfDetail
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.Elf
import io.github.libchecker.kapk.ElfDetails
import io.github.libchecker.kapk.ElfLayoutEvidence
import io.github.libchecker.kapk.ElfSymbol
import io.github.libchecker.kapk.ElfSymbolTable
import io.github.libchecker.kapk.ElfSymbolVisitor
import io.github.libchecker.kapk.ElfTableAction
import io.github.libchecker.kapk.ParseResult
import io.github.libchecker.kapk.flatMap
import io.github.libchecker.kapk.map
import io.github.libchecker.kapk.withDetails
import java.io.File
import java.io.IOException

// A damaged segment can still declare p_align. Preserve it for display, but
// tell compatibility checks and caches that this is incomplete evidence.
internal inline fun ParseResult<ElfLayoutEvidence>.toElfInfo(onPartial: () -> Unit): ElfInfo? {
  val evidence = valueOrNull() ?: return null
  if (isPartial) onPartial()
  return ElfInfo(
    evidence.type,
    evidence.minDeclaredLoadAlignment?.toInt() ?: -1,
    evidence.storedDataOffset?.takeLowestOneBit() ?: -1L
  )
}

internal suspend fun File.readElfLayout(checkCancelled: () -> Unit, onPartial: () -> Unit = {}): ElfInfo {
  checkCancelled()
  val layout = runCatching { Elf.withDetails(this, checkCancelled = checkCancelled) { it.layoutEvidence() } }.getOrElseRecoverable { null }
  checkCancelled()
  return layout?.toElfInfo(onPartial) ?: ElfInfo(ET_NOT_ELF)
}

private val jniPrefixes = listOf("Java_", "JNI_")

internal suspend fun ElfDetails.readAppDetail(checkCancelled: () -> Unit): ParseResult<AppElfDetail> = recoverNeeded().flatMap { names ->
  checkCancelled()
  val functions = mutableListOf<String>()
  val visitor = object : ElfSymbolVisitor {
    private var first = true

    override fun namePrefixes() = jniPrefixes

    override fun table(table: ElfSymbolTable): ElfTableAction {
      checkCancelled()
      // Skip subsequent symbols, but keep looking for a static table.
      if (!first) return ElfTableAction.SKIP
      first = false
      return ElfTableAction.VISIT
    }

    override fun symbol(symbol: ElfSymbol): Boolean {
      checkCancelled()
      if (symbol.defined && symbol.binding == 1 && symbol.type == 2) functions.add(symbol.name)
      return true
    }
  }
  recoverSymbols(visitor = visitor).map { summary ->
    checkCancelled()
    AppElfDetail(
      deps = names.map { it.toString(Charsets.ISO_8859_1) },
      entryPoints = functions,
      isStripped = !checkNotNull(summary.hasStaticTable)
    )
  }
}

internal suspend fun File.readElfDetail(checkCancelled: () -> Unit): AppElfDetail {
  checkCancelled()
  val result = Elf.withDetails(this, checkCancelled = checkCancelled) { it.readAppDetail(checkCancelled) }
  checkCancelled()
  return result.requireDetail()
}

// A failed query is different from a missing archive member. Do not continue
// searching other splits, or publish symbols collected before a failed read.
internal fun ParseResult<AppElfDetail>.requireDetail(): AppElfDetail = valueOrNull() ?: throw IOException(issues.first().message)
