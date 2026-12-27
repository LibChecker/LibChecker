package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry

// Full metadata and instruction scans historically accept nested DEX names.
// Streaming class and snapshot scans intentionally consider only root entries.
private val dexSuffix = Regex("""(?<=classes)\d*\.dex$""")

internal fun IZipFile.bufferedDexNames(checkCancelled: () -> Unit): List<String> = buildList {
  checkCancelled()
  for (entry in getZipEntries()) {
    checkCancelled()
    val name = entry.name
    if (name.contains(".dex") && dexSuffix.containsMatchIn(name)) add(name)
  }
}

// The caller owns the ZIP. Keep the reservation until the visitor releases the dexlib buffer.
internal fun IZipFile.visitBufferedDexFiles(
  checkCancelled: () -> Unit,
  shouldStop: () -> Boolean = { false },
  // Metadata may skip a disappeared entry. Statistics must report it as incomplete.
  shouldRead: (ZipEntry?) -> Boolean = { true },
  onFailure: (String, Exception) -> Unit,
  onEntryFinished: (Int, Int) -> Unit = { _, _ -> },
  visit: (DexBackedDexFile, Int, Int) -> Unit
) {
  val names = bufferedDexNames(checkCancelled)
  val opcodes = Opcodes.getDefault()
  for ((index, name) in names.withIndex()) {
    checkCancelled()
    if (shouldStop()) break
    runCatching {
      val entry = getEntry(name)
      if (!shouldRead(entry)) return@runCatching
      val size = checkNotNull(entry).size
      sharedDexReadBudget.withEntry(size, checkCancelled) {
        val bytes = getInputStream(entry).use { input ->
          val data = ByteArray(size.toInt())
          input.readDexFully(data, checkCancelled)
          checkCancelled()
          if (input.read() != -1) throw IOException("DEX entry exceeds its declared size")
          data
        }
        visit(DexBackedDexFile(opcodes, bytes), index, names.size)
      }
    }.getOrElseRecoverable { onFailure(name, it) }
    onEntryFinished(index, names.size)
  }
}

internal fun InputStream.readDexFully(bytes: ByteArray, checkCancelled: () -> Unit, start: Int = 0) {
  var offset = start
  while (offset < bytes.size) {
    checkCancelled()
    val n = read(bytes, offset, minOf(DEFAULT_BUFFER_SIZE, bytes.size - offset))
    when {
      n < 0 -> throw EOFException("Unexpected end of DEX")

      n > 0 -> offset += n

      else -> {
        val byte = read()
        if (byte < 0) throw EOFException("Unexpected end of DEX")
        bytes[offset++] = byte.toByte()
      }
    }
  }
}
