package com.absinthe.libchecker.domain.statistics.reference.ui.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TreemapPartitionTest {
  @Test
  fun oversizedOtherLeavesNinetyPercentForLibrariesInTheirOriginalRatio() {
    val entries = listOf(
      TreemapLayout.Entry("other", 900.0, sortLast = true),
      TreemapLayout.Entry("small", 30.0),
      TreemapLayout.Entry("large", 60.0)
    )
    for ((width, height) in listOf(400.0 to 800.0, 800.0 to 400.0)) {
      val partition = TreemapPartition(entries, width, height)
      val tiles = partition.layout(width, height, null, null, 1f)
      assertEquals(listOf("large", "small", "other"), tiles.map { it.id })
      assertEquals(0.10, tiles.last().area / (width * height), 1e-8)
      assertEquals(0.60, tiles.first().area / (width * height), 1e-8)
      assertEquals(0.30, tiles[1].area / (width * height), 1e-8)
      for (tile in tiles.take(2)) {
        val ratio = (tile.right - tile.left) / (tile.bottom - tile.top)
        assertTrue(ratio in 0.5..2.0, message = "Library tiles should remain compact")
      }
    }
  }

  @Test
  fun smallOtherKeepsItsShareUntilZoomWouldMakeItTooLarge() {
    val entries = listOf(
      TreemapLayout.Entry("large", 80.0),
      TreemapLayout.Entry("small", 15.0),
      TreemapLayout.Entry("other", 5.0, sortLast = true)
    )
    val partition = TreemapPartition(entries, 100.0, 100.0)
    val region = setOf("small", "other")
    val zoomIn = partition.prepareTransition(null, region)
    val zoomOut = partition.prepareTransition(region, null)
    assertEquals(500.0, zoomIn.tiles(100.0, 100.0, 0f).last().area, 1e-6)
    assertEquals(1000.0, zoomIn.tiles(100.0, 100.0, 1f).last().area, 1e-6)
    for (step in 0..10) {
      val progress = step / 10f
      val tiles = zoomIn.tiles(100.0, 100.0, progress)
      val other = tiles.single { it.id == "other" }
      assertTrue(other.area <= 1000.0 + 1e-6)
      assertEquals(10000.0, tiles.sumOf { it.area }, 1e-6)
      assertEquals(other.area, zoomOut.tiles(100.0, 100.0, 1f - progress).last().area, 0.001)
    }
    assertEquals(10000.0, partition.layout(100.0, 100.0, null, setOf("other"), 1f).single().area, 1e-6)
    assertEquals(10000.0, partition.layout(100.0, 100.0, null, setOf("large"), 1f).single().area, 1e-6)
  }

  private val TreemapLayout.Tile.area: Double
    get() = (right - left) * (bottom - top)

  @Test
  fun zoomingToOtherAloneTracksProgressRegardlessOfTheAggregatedCount() {
    val otherOnly = setOf("other")
    for (count in listOf(30.0, 300.0, 3000.0)) {
      val entries = listOf(TreemapLayout.Entry("lib", 30.0), TreemapLayout.Entry("other", count, sortLast = true))
      val partition = TreemapPartition(entries, 600.0, 900.0)
      val zoomIn = partition.prepareTransition(null, otherOnly)
      val zoomOut = partition.prepareTransition(otherOnly, null)
      for (step in 0..100) {
        val progress = step / 100f
        for ((transition, fraction) in listOf(zoomIn to progress, zoomOut to (1f - progress))) {
          val tiles = transition.tiles(600.0, 900.0, fraction)
          val share = tiles.single { it.id == "other" }.area / 540000
          assertEquals(0.10 + 0.90 * progress, share, 1e-6, message = "count=$count, step=$step")
          assertEquals(540000.0, tiles.sumOf { it.area }, 1e-6)
        }
      }
    }
  }

  @Test
  fun preparedTransitionsKeepWeightedAreasWhenReusedAndInterleaved() {
    val entries = (1..30).map { TreemapLayout.Entry("$it", it.toDouble()) }
    val partition = TreemapPartition(entries, 400.0, 800.0)
    val selected = setOf("4", "13", "22")
    val zoomIn = partition.prepareTransition(null, selected)
    val zoomOut = partition.prepareTransition(selected, null)
    for (step in 0..100) {
      val progress = step / 100f
      val weights = entries.associate { it.id to it.weight * if (it.id in selected) 1.0 else 1 - progress.toDouble() }
      for ((transition, p) in listOf(zoomIn to progress, zoomOut to (1f - progress))) {
        val tiles = transition.tiles(400.0, 800.0, p)
        assertEquals(weights.filterValues { it > 0 }.keys, tiles.map { it.id }.toSet())
        for (tile in tiles) {
          val area = (tile.right - tile.left) * (tile.bottom - tile.top)
          assertEquals(weights.getValue(tile.id) / weights.values.sum() * 320000, area, 0.02)
        }
      }
    }
  }

  @Test
  fun preparedTransitionPreservesIntermediateCutAndCanChangeViewport() {
    val partition = TreemapPartition(listOf(TreemapLayout.Entry("large", 3.0), TreemapLayout.Entry("small", 1.0)), 100.0, 100.0)
    val transition = partition.prepareTransition(null, setOf("small"))
    assertEquals(
      listOf(TreemapLayout.Tile("large", 0.0, 0.0, 60.0, 100.0), TreemapLayout.Tile("small", 60.0, 0.0, 100.0, 100.0)),
      transition.tiles(100.0, 100.0, 0.5f)
    )
    assertEquals(listOf(TreemapLayout.Tile("small", 0.0, 0.0, 200.0, 50.0)), transition.tiles(200.0, 50.0, 1f))
    assertTrue(transition.tiles(0.0, 50.0, 0.5f).isEmpty())
    assertTrue(partition.prepareTransition(emptySet(), emptySet()).tiles(100.0, 100.0, 0.5f).isEmpty())
    assertTrue(TreemapPartition(emptyList(), 100.0, 100.0).prepareTransition(null, null).tiles(100.0, 100.0, 0.5f).isEmpty())
  }

  private fun TreemapPartition.Transition.tiles(width: Double, height: Double, progress: Float): List<TreemapLayout.Tile> {
    val tiles = mutableListOf<TreemapLayout.Tile>()
    layout(width, height, progress) { id, left, top, right, bottom ->
      tiles += TreemapLayout.Tile(id, left, top, right, bottom)
    }
    return tiles
  }

  @Test
  fun similarWeightsDoNotBecomeThinStrips() {
    val entries = listOf(102.0, 101.0, 100.0).mapIndexed { index, weight -> TreemapLayout.Entry("$index", weight) }
    for ((width, height) in listOf(200.0 to 300.0, 300.0 to 200.0)) {
      val tiles = TreemapPartition(entries, width, height).layout(width, height, null, null, 1f)
      tiles.forEach { tile ->
        val w = tile.right - tile.left
        val h = tile.bottom - tile.top
        assertTrue(maxOf(w / h, h / w) < 2.1, message = "Similar weights should remain compact: $w x $h")
      }
      assertEquals(width * height, tiles.sumOf { (it.right - it.left) * (it.bottom - it.top) }, 0.001)
    }
  }

  @Test
  fun changingRegionKeepsEveryFrameTiledWithoutOverlap() {
    val entries = (1..30).map { TreemapLayout.Entry("$it", it.toDouble()) }
    val partition = TreemapPartition(entries, 400.0, 800.0)
    val baseline = partition.layout(400.0, 800.0, null, null, 1f)
    val compact = TreemapLayout.layout(entries, 400.0, 800.0)
    baseline.zip(compact).forEach { (actual, expected) ->
      assertEquals(expected.id, actual.id)
      assertEquals(expected.left, actual.left, 0.000001)
      assertEquals(expected.top, actual.top, 0.000001)
      assertEquals(expected.right, actual.right, 0.000001)
      assertEquals(expected.bottom, actual.bottom, 0.000001)
    }
    val selected = setOf("4", "13", "22")
    for (step in 0..100) {
      val tiles = partition.layout(400.0, 800.0, null, selected, step / 100f)
      assertEquals(320000.0, tiles.sumOf { (it.right - it.left) * (it.bottom - it.top) }, 0.001)
      tiles.forEachIndexed { index, tile ->
        assertTrue(tile.left >= 0 && tile.top >= 0 && tile.right <= 400 && tile.bottom <= 800)
        tiles.drop(index + 1).forEach { other ->
          val overlapWidth = minOf(tile.right, other.right) - maxOf(tile.left, other.left)
          val overlapHeight = minOf(tile.bottom, other.bottom) - maxOf(tile.top, other.top)
          assertTrue(overlapWidth <= 0.000001 || overlapHeight <= 0.000001)
        }
      }
    }
    assertEquals(selected, partition.layout(400.0, 800.0, null, selected, 1f).map { it.id }.toSet())
    assertEquals(partition.layout(400.0, 800.0, null, selected, 0.3f), partition.layout(400.0, 800.0, selected, null, 0.7f))
  }
}
