/*
 * Copyright 2015 - 2016 KeepSafe Software, Inc.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
@file:JvmName("ElfHeaderQueries")

package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_NOT_ELF
import java.io.IOException
import java.util.concurrent.CancellationException
import timber.log.Timber

internal fun readType(parser: ElfParser): Int = runCatching {
  parser.cachedHeader().type
}.getOrElse { error ->
  if (error !is IOException) throw error
  Timber.d("IOException: %s", error.message)
  ET_NOT_ELF
}

internal fun minimumPageSize(parser: ElfParser, checkCancellation: Runnable): Int {
  val header = runCatching { parser.cachedHeader() }.getOrElse { error ->
    if (error !is IOException) throw error
    return 0
  }
  var minimum = Long.MAX_VALUE
  for (index in 0L until header.phnum.toLong()) {
    checkCancellation.run()
    val program = runCatching { header.getProgramHeader(index) }.getOrElse { error ->
      if (error !is IOException) throw error
      null
    } ?: continue
    if (program.type == Elf.ProgramHeader.PT_LOAD.toLong()) minimum = minOf(minimum, program.align)
  }
  return if (minimum == Long.MAX_VALUE) -1 else minimum.toInt()
}

@Throws(IOException::class)
internal fun offsetFromVma(header: Elf.Header, count: Long, address: Long, checkCancellation: Runnable): Long? = runCatching {
  for (index in 0L until count) {
    checkCancellation.run()
    val program = header.getProgramHeader(index)
    // Use memsz instead of filesz to tolerate addresses beyond the file-backed segment.
    if (program.type == Elf.ProgramHeader.PT_LOAD.toLong() && address in program.vaddr..(program.vaddr + program.memsz)) {
      return@runCatching program.offset + (address - program.vaddr)
    }
  }
  error("Could not map vma to file offset!")
}.getOrElse { error ->
  if (error is CancellationException || error !is IllegalStateException) throw error
  Timber.w(error, "Could not map ELF string table to file offset")
  null
}
