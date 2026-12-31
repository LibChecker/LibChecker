package com.absinthe.libchecker.snapshot

import com.absinthe.libchecker.protocol.Snapshot
import com.absinthe.libchecker.utils.dex.StoredStats
import com.squareup.wire.ProtoReader
import com.squareup.wire.ProtoWriter
import okio.Buffer
import okio.BufferedSink
import okio.EOFException
import okio.IOException
import okio.Source

/** A .lcss payload is a stream of varint-length-prefixed Snapshot records, not a SnapshotList. */
object SnapshotArchive {
  private const val MAX_RECORD_BYTES = 16 * 1024 * 1024

  /** External imports validate DEX and resource payloads independently. */
  fun readValidated(source: Source): Snapshot? = read(source)?.let(StoredStats::validate)

  /** Read a validated row directly into the comparison engine without Android or Room. */
  fun readRecord(source: Source): ArchiveRecord? = readValidated(source)?.let(::ArchiveRecord)

  /** The caller owns the source. Read exactly one frame, even on an unbuffered stream. */
  fun read(source: Source, maxBytes: Int = MAX_RECORD_BYTES): Snapshot? {
    val frame = Buffer()
    do {
      if (source.read(frame, 1) == -1L) {
        if (frame.size == 0L) return null
        throw EOFException()
      }
      if (frame.size == 10L && frame[9] < 0) throw IOException("Malformed snapshot length")
    } while (frame[frame.size - 1] < 0)

    val length = ProtoReader(frame).readVarint32()
    require(length in 0..maxBytes) { "Invalid snapshot length: $length" }
    frame.write(source, length.toLong())
    return try {
      Snapshot.ADAPTER.decode(StrictSnapshotReader(frame))
    } catch (failure: CharacterCodingException) {
      // On the JVM this is already an IOException. Native uses a separate exception hierarchy.
      throw asArchiveError(failure)
    }
  }

  private fun asArchiveError(failure: Exception): IOException = failure as? IOException ?: IOException("Invalid UTF-8 in snapshot", failure)

  /** Does not flush or close the destination. */
  fun write(snapshot: Snapshot, sink: BufferedSink) {
    val writer = ProtoWriter(sink)
    writer.writeVarint32(Snapshot.ADAPTER.encodedSize(snapshot))
    Snapshot.ADAPTER.encode(writer, snapshot)
  }
}

// JavaLite rejected invalid UTF-8 in proto3 string fields. Wire normally
// substitutes replacement characters, which could silently change a package ID.
private class StrictSnapshotReader(frame: Buffer) : ProtoReader(frame) {
  override fun readString(): String = readBytes().toByteArray().decodeToString(throwOnInvalidSequence = true)
}
