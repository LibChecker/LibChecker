package com.absinthe.libchecker.domain.app.detail.presentation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class DetailSessionOwnershipTest {
  private class Archive : DetailArchive {
    var leases = 0
    var releases = 0

    override fun retain(): AutoCloseable {
      leases++
      return AutoCloseable { leases-- }
    }

    override fun close() {
      releases++
    }
  }

  @Test fun transferringTheBundleDoesNotReleaseAnExternalReadersInput() = runBlocking {
    val target = DetailAnalysisTarget.Archive("same")
    val archive = Archive()
    val owner = DetailAnalysisSession<Archive>(this, 1, target)
    val parent = DetailAnalysisSession<Archive>(this, 2, target)
    val entered = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    try {
      owner.ownArchive(archive)
      val read = async {
        owner.read {
          entered.complete(Unit)
          finish.await()
          "old page"
        }
      }
      entered.await()
      assertEquals(2, archive.leases)
      parent.ownArchive(owner.detachArchive())
      owner.close()
      assertSame(archive, parent.archive)
      assertEquals(0, archive.releases)
      parent.close()
      assertEquals(1, archive.releases)
      assertEquals(1, archive.leases)
      finish.complete(Unit)
      assertFailsWith<CancellationException> { read.await() }
      assertEquals(0, archive.leases)
    } finally {
      finish.complete(Unit)
      owner.close()
      parent.close()
    }
    assertEquals(1, archive.releases)
  }

  @Test fun reattachmentRequiresAnActiveSessionOfTheSameKind() = runBlocking {
    val target = DetailAnalysisTarget.Installed("same")
    val session = DetailAnalysisSession<Archive>(this, 1, target)
    try {
      assertTrue(session.canAttach(target.copy()))
      assertFalse(session.canAttach(DetailAnalysisTarget.Archive(target.source)))
      assertFalse(session.canAttach(DetailAnalysisTarget.Preview(target.source)))
      assertFalse(session.canAttach(DetailAnalysisTarget.Installed("other")))
      session.refreshRequired = true
      assertFalse(session.canAttach(target))
      session.refreshRequired = false
    } finally {
      session.close()
    }
    assertFalse(session.canAttach(target))
  }
}
