package com.absinthe.libchecker.domain.app.detail.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IconShareFileTest {
  @Test
  fun preservesSourcePixelsAndAspectRatioWithinBudget() {
    val limit = iconEdgeLimit(512L * 1024 * 1024)
    assertEquals(1024, limit)
    assertEquals(IconSize(640, 432), IconSize(640, 432).fit(limit))
    assertEquals(IconSize(1024, 256), IconSize(8192, 2048).fit(limit))
    assertEquals(IconSize(1, 1024), IconSize(1, Int.MAX_VALUE).fit(limit))
    assertEquals(8, IconSize(8192, 8192).sampleSize(limit))
  }

  @Test
  fun mixedLayersLeaveRoomForVectorButSinglePixelBitmapStaysSmall() {
    val pixel = IconSize(1, 1)
    assertEquals(pixel, pixel.fit(1024))
    assertEquals(512, compositeEdge(pixel, null, 1024))
    assertEquals(512, compositeEdge(null, pixel, 1024))
    assertEquals(432, compositeEdge(pixel, IconSize(432, 432), 1024))
    assertEquals(1024, compositeEdge(IconSize(4096, 4096), null, 1024))
  }

  @Test
  fun boundsBothDecodedLayersAndCompositionOnSmallHeaps() {
    val heap = 128L * 1024 * 1024
    val limit = iconEdgeLimit(heap)
    for (side in listOf(1024, 2047, 4096, 8192, 16383, 65536)) {
      val source = IconSize(side, side)
      val decoded = (side + source.sampleSize(limit) - 1L) / source.sampleSize(limit)
      val canvas = compositeEdge(source, source, limit).toLong()
      assertTrue((2 * decoded * decoded + 4 * canvas * canvas) * 4 <= heap / 6)
    }
  }
}
