package com.absinthe.libchecker.utils.dex

import com.android.tools.smali.dexlib2.Format
import com.android.tools.smali.dexlib2.ReferenceType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethod
import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethodImplementation
import com.android.tools.smali.dexlib2.dexbacked.instruction.DexBackedInstruction
import com.android.tools.smali.dexlib2.dexbacked.raw.MethodIdItem
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.Reference
import kotlinx.coroutines.CancellationException

// Even a length that fits the entry must not grow a worker's decoder cache to the size of the DEX.
private const val STRING_SLOTS = 1024
private const val MAX_DECODED_STRING_LENGTH = 1024 * 1024

/**
 * Borrow the verified entry's buffer once. dexlib resolves types, method names and
 * instruction references through getStringSection(), so guard only the strings it visits.
 */
internal class BoundedDexFile(source: DexBackedDexFile) : DexBackedDexFile(source.opcodes, source.buffer) {
  // The entry is confined to one visitor. A speculative read of unused IDs
  // must not amplify a long string shared by many malformed table entries.
  private var stringLimit = MAX_DECODED_STRING_LENGTH

  // dexlib resolves the same owner, return type and parameter names when enumerating
  // consecutive methods. Keep only short strings, local to this immutable DEX.
  private val stringIds = IntArray(STRING_SLOTS) { -1 }
  private val values = arrayOfNulls<String>(STRING_SLOTS)
  private val checkedStrings = object : OptionalIndexedSection<String>() {
    override val size: Int get() = source.stringSection.size

    override fun getOffset(index: Int): Int = source.stringSection.getOffset(index)

    override fun getOptional(index: Int): String? = if (index == -1) null else get(index)

    override fun get(index: Int): String {
      val slot = index and (STRING_SLOTS - 1)
      if (index >= 0 && stringIds[slot] == index) return checkNotNull(values[slot])
      val value = requireNotNull(source.readBoundedString(index, stringLimit)) {
        "DEX string exceeds the decoder limit"
      }
      if (value.length <= 128) {
        values[slot] = value
        stringIds[slot] = index
      }
      return value
    }
  }

  override fun getStringSection(): OptionalIndexedSection<String> = checkedStrings

  // Zero keeps payloads, unusual references and unknown opcodes on dexlib's path.
  internal val referenceTypes = IntArray(256)
  internal val widths = IntArray(256) { value ->
    val opcode = opcodes.getOpcodeByValue(value)
    if (value == 0 || opcode == null || opcode.format == Format.Format20bc) {
      0
    } else {
      referenceTypes[value] = opcode.referenceType
      when (opcode.referenceType) {
        ReferenceType.NONE, ReferenceType.FIELD, ReferenceType.TYPE, ReferenceType.METHOD, ReferenceType.STRING -> opcode.format.size
        else -> 0
      }
    }
  }

  override fun createMethodImplementation(dexFile: DexBackedDexFile, method: DexBackedMethod, codeOffset: Int) = IndexedMethodCode(this, method, codeOffset)

  // Grouped by declaring type in method_ids. Decode each owner once, and only
  // inspect signatures for requested owners. An unreadable *unused* ID must not
  // affect the result: abandon this optimization and inspect actual references.
  fun methodCandidates(
    owners: Set<String>,
    checkCancellation: () -> Unit,
    matches: (String, MethodReference) -> Boolean
  ): BooleanArray? {
    if (owners.isEmpty() || methodSection.size !in 1..65536) return null
    stringLimit = 1024
    return try {
      var previous = -1
      var owner: String? = null
      BooleanArray(methodSection.size) { index ->
        if (index % 64 == 0) checkCancellation()
        val type = buffer.readUshort(methodSection.getOffset(index) + MethodIdItem.CLASS_OFFSET)
        if (type != previous) {
          previous = type
          owner = typeSection[type].takeIf(owners::contains)
        }
        owner?.let { matches(it, methodSection[index]) } == true
      }
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      null
    } finally {
      stringLimit = MAX_DECODED_STRING_LENGTH
    }
  }
}

// A missing method ID cannot prove that the code itself is readable. Walk all
// instruction boundaries, but only materialize relevant operands. Let dexlib
// handle variable widths and unusual references, and the caller replay a damaged
// class in its original query order.
internal class IndexedMethodCode(private val dex: BoundedDexFile, method: DexBackedMethod, offset: Int) : DexBackedMethodImplementation(dex, method, offset) {
  fun visitReferences(
    candidates: BooleanArray,
    checkCancellation: () -> Unit,
    strings: StringOperand,
    visit: (Reference) -> Boolean
  ): Boolean {
    val data = dex.dataBuffer
    val start = instructionsStartOffset
    val count = instructionsSize
    require(start >= 0 && count <= (data.buf.size - data.baseOffset - start) / 2)
    val end = start + count * 2
    val bytes = data.buf
    val base = data.baseOffset
    val widths = dex.widths
    val types = dex.referenceTypes
    var offset = start
    var index = 0
    while (offset < end) {
      if (index++ % 64 == 0) checkCancellation()
      val value = bytes[base + offset].toInt() and 255
      val width = widths[value]
      if (width > 0) {
        require(width <= end - offset)
        when (types[value]) {
          ReferenceType.METHOD -> {
            if (candidates.isNotEmpty()) {
              val id = data.readUshort(offset + 2)
              if (candidates[id] && visit(dex.methodSection[id])) return true
            }
          }

          ReferenceType.STRING -> {
            val id = if (width == 4) data.readUshort(offset + 2) else data.readSmallUint(offset + 2)
            if (strings.visit(dex, id)) return true
          }
        }
        offset += width
        continue
      }
      val reader = data.readerAt(offset)
      val instruction = DexBackedInstruction.readFrom(dex, reader)
      require(reader.offset > offset && reader.offset <= end)
      if (instruction is ReferenceInstruction && visit(instruction.reference)) return true
      offset = reader.offset
    }
    return false
  }

  fun interface StringOperand {
    fun visit(dex: BoundedDexFile, id: Int): Boolean
  }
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
