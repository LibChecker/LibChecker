package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.utils.toJson
import org.junit.Assert.assertEquals
import org.junit.Test

class SnapshotJsonListsTest {
  @Test
  fun reusePreservesTheSerializedRepresentationForUnusualNames() {
    for (name in listOf("", "plain", "中文", "emoji 😀", "question?", "\\", "\"quoted\"", "\uD800", "\uFFFD")) {
      val names = listOf(name)
      val json = SnapshotJsonLists.names.write(names)
      assertEquals(names.toJson(), json)
      assertEquals(json, SnapshotJsonLists.writeNames(names))
      assertEquals(SnapshotJsonLists.names.read(json), SnapshotJsonLists.names.readCurrent(json, names))
    }
  }

  @Test
  fun encodingPreservesEmptyListsAndEveryAsciiCharacter() {
    assertEquals("[]", SnapshotJsonLists.writeNames(emptyList()))
    for (code in 0..127) {
      val names = listOf("com.example.First", code.toChar().toString(), "")
      assertEquals(names.toJson(), SnapshotJsonLists.writeNames(names))
    }
  }
}
