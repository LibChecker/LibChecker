package com.absinthe.libchecker.data.snapshot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class SnapshotTrackRevisionTest {
  @Test fun concurrentWritesRemainVisibleToIndependentReaders() {
    val changes = GlobalSnapshotTrackChangeRepository()
    val firstReader = changes.revisions
    runBlocking {
      repeat(8) {
        launch(Dispatchers.Default) {
          repeat(100) { changes.markChanged() }
        }
      }
    }
    assertEquals(800L, firstReader.value)
    assertEquals(800L, runBlocking { changes.revisions.first() })
  }
}
