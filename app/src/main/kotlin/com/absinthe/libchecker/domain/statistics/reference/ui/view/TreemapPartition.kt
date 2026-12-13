package com.absinthe.libchecker.domain.statistics.reference.ui.view

import kotlin.math.abs

private const val MAX_OTHER_SHARE = 0.10

/** Keeps split directions and membership fixed while weights change during a gesture. */
internal class TreemapPartition(entries: List<TreemapLayout.Entry>, width: Double, height: Double) {
  private class Node(val index: Int, val id: String?, val weight: Double, val vertical: Boolean, val first: Node? = null, val second: Node? = null)
  private var nodeCount = 0

  // The reference view marks its single aggregate as the trailing entry.
  private val other = entries.firstOrNull { it.sortLast && it.weight.isFinite() && it.weight > 0 }

  private fun otherWeight(libraryWeight: Double): Double {
    val count = other?.weight ?: return 0.0
    if (libraryWeight == 0.0) return count
    // The cap is a fraction of the final area, including Other itself.
    return minOf(count, libraryWeight * MAX_OTHER_SHARE / (1.0 - MAX_OTHER_SHARE))
  }

  private fun build(tiles: List<TreemapLayout.Tile>, weights: Map<String, Double>): Node {
    if (tiles.size == 1) return Node(nodeCount++, tiles[0].id, weights.getValue(tiles[0].id), false)
    val right = tiles.maxOf { it.right }
    val bottom = tiles.maxOf { it.bottom }
    var prefixRight = tiles[0].right
    var prefixBottom = tiles[0].bottom
    // Squarified rows form full cuts; retain those cuts while gesture weights change.
    for (split in 1 until tiles.size) {
      val remaining = tiles.subList(split, tiles.size)
      val vertical = abs(prefixBottom - bottom) < 0.000001 && remaining.all { it.left >= prefixRight - 0.000001 }
      val horizontal = abs(prefixRight - right) < 0.000001 && remaining.all { it.top >= prefixBottom - 0.000001 }
      if (vertical || horizontal) {
        val first = build(tiles.subList(0, split), weights)
        val second = build(remaining, weights)
        return Node(nodeCount++, null, first.weight + second.weight, vertical, first, second)
      }
      prefixRight = maxOf(prefixRight, tiles[split].right)
      prefixBottom = maxOf(prefixBottom, tiles[split].bottom)
    }
    error("Squarified layout must have a full row cut")
  }

  private fun displayEntries(entries: List<TreemapLayout.Entry>): List<TreemapLayout.Entry> {
    val aggregate = other ?: return entries
    val total = entries.sumOf { if (!it.sortLast && it.weight.isFinite() && it.weight > 0) it.weight else 0.0 }
    val weight = otherWeight(total)
    if (weight == aggregate.weight) return entries
    return entries.map { if (it === aggregate) it.copy(weight = weight) else it }
  }

  // Choose compact row cuts using the same proportions as the initial frame.
  private val root = TreemapLayout.layout(displayEntries(entries), width, height)
    .takeIf { it.isNotEmpty() }
    ?.let { build(it, entries.associateBy(keySelector = { it.id }, valueTransform = { it.weight })) }

  fun layout(width: Double, height: Double, from: Set<String>?, to: Set<String>?, progress: Float): List<TreemapLayout.Tile> {
    if (width <= 0 || height <= 0) return emptyList()
    val result = mutableListOf<TreemapLayout.Tile>()
    prepareTransition(from, to).layout(width, height, progress) { id, left, top, right, bottom ->
      result += TreemapLayout.Tile(id, left, top, right, bottom)
    }
    return result
  }

  fun interface TileConsumer {
    fun accept(id: String, left: Double, top: Double, right: Double, bottom: Double)
  }

  fun prepareTransition(from: Set<String>?, to: Set<String>?): Transition = Transition(from, to)

  inner class Transition internal constructor(from: Set<String>?, to: Set<String>?) {
    // Subtree sums interpolate linearly too, so frames need no weight map or leaf rescan.
    private val fromWeights = DoubleArray(nodeCount)
    private val toWeights = DoubleArray(nodeCount)

    init {
      var fromLibraries = 0.0
      var toLibraries = 0.0
      fun weigh(node: Node) {
        if (node.id != null) {
          val inFrom = from == null || node.id in from
          val inTo = to == null || node.id in to
          if (node.id == other?.id) {
            // Other is visited last. When it fills one endpoint, match the opposite total
            // so its area follows gesture progress rather than the raw aggregate count.
            val start = if (inFrom) otherWeight(fromLibraries) else 0.0
            val end = if (inTo) otherWeight(toLibraries) else 0.0
            fromWeights[node.index] = if (inFrom && fromLibraries == 0.0 && toLibraries > 0.0) toLibraries + end else start
            toWeights[node.index] = if (inTo && toLibraries == 0.0 && fromLibraries > 0.0) fromLibraries + start else end
          } else {
            fromWeights[node.index] = if (inFrom) node.weight else 0.0
            toWeights[node.index] = if (inTo) node.weight else 0.0
            fromLibraries += fromWeights[node.index]
            toLibraries += toWeights[node.index]
          }
        } else {
          val first = checkNotNull(node.first)
          val second = checkNotNull(node.second)
          weigh(first)
          weigh(second)
          fromWeights[node.index] = fromWeights[first.index] + fromWeights[second.index]
          toWeights[node.index] = toWeights[first.index] + toWeights[second.index]
        }
      }
      root?.let(::weigh)
    }

    fun layout(width: Double, height: Double, progress: Float, consumer: TileConsumer) {
      if (width <= 0 || height <= 0) return
      val tree = root ?: return
      place(tree, 0.0, 0.0, width, height, progress.coerceIn(0f, 1f).toDouble(), consumer)
    }

    private fun weight(node: Node, progress: Double): Double = fromWeights[node.index] * (1 - progress) + toWeights[node.index] * progress

    private fun place(node: Node, left: Double, top: Double, right: Double, bottom: Double, progress: Double, consumer: TileConsumer) {
      val weight = weight(node, progress)
      if (weight <= 0) return
      if (node.id != null) {
        consumer.accept(node.id, left, top, right, bottom)
        return
      }
      val first = checkNotNull(node.first)
      val second = checkNotNull(node.second)
      val fraction = weight(first, progress) / weight
      if (node.vertical) {
        val edge = left + (right - left) * fraction
        place(first, left, top, edge, bottom, progress, consumer)
        place(second, edge, top, right, bottom, progress, consumer)
      } else {
        val edge = top + (bottom - top) * fraction
        place(first, left, top, right, edge, progress, consumer)
        place(second, left, edge, right, bottom, progress, consumer)
      }
    }
  }
}
