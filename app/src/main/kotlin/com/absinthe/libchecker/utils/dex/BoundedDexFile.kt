package com.absinthe.libchecker.utils.dex

import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile

// Even a length that fits the entry must not grow a worker's decoder cache to the size of the DEX.
private const val MAX_DECODED_STRING_LENGTH = 1024 * 1024

/**
 * Borrow the verified entry's buffer once. dexlib resolves types, method names and
 * instruction references through getStringSection(), so guard only the strings it visits.
 */
internal class BoundedDexFile(source: DexBackedDexFile) : DexBackedDexFile(source.opcodes, source.buffer) {
  private val checkedStrings = object : OptionalIndexedSection<String>() {
    override val size: Int get() = source.stringSection.size

    override fun getOffset(index: Int): Int = source.stringSection.getOffset(index)

    override fun getOptional(index: Int): String? = if (index == -1) null else get(index)

    override fun get(index: Int): String = requireNotNull(source.readBoundedString(index, MAX_DECODED_STRING_LENGTH)) {
      "DEX string exceeds the decoder limit"
    }
  }

  override fun getStringSection(): OptionalIndexedSection<String> = checkedStrings
}

internal fun DexBackedDexFile.readBoundedString(index: Int, maxLength: Int, prefixOnly: Boolean = false): String? {
  val offset = buffer.readSmallUint(stringSection.getOffset(index))
  val reader = dataBuffer.readerAt(offset)
  val length = reader.readSmallUleb128()
  // dexlib allocates a thread-local char array from this untrusted length before decoding.
  val remaining = dataBuffer.buf.size.toLong() - dataBuffer.baseOffset - reader.offset
  require(length.toLong() < remaining) { "DEX string length exceeds available data" }
  if (!prefixOnly && length > maxLength) return null
  val value = reader.readString(minOf(length, maxLength))
  if (!prefixOnly) require(reader.readUbyte() == 0) { "Unterminated DEX string" }
  return value
}
