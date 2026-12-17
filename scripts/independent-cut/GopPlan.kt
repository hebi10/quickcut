package com.hebi.quickcut.media

/**
 * Presentation-frame boundaries for one source, including the exclusive end.
 * The caller must first establish that these groups decode independently.
 */
internal class GopPlan(boundaries: List<Int>, private val safeEnds: java.util.BitSet = java.util.BitSet()) {
    val boundaries: List<Int> = java.util.Collections.unmodifiableList(ArrayList(boundaries))

    init {
        require(this.boundaries.size >= 2 && this.boundaries.first() == 0)
        for (i in 1 until this.boundaries.size) {
            require(this.boundaries[i - 1] < this.boundaries[i])
        }
    }

    data class Segment(val left: Int, val right: Int, val copy: Boolean)

    private fun validate(start: Int, end: Int) {
        require(start >= 0 && start < end && end <= boundaries.last())
    }

    private fun floorIndex(frame: Int): Int {
        val index = boundaries.binarySearch(frame)
        return if (index >= 0) index else -index - 2
    }

    /** Partition [start, end) exactly, copying only complete groups or verified prefixes. */
    fun segments(start: Int, end: Int): List<Segment> {
        validate(start, end)
        val result = mutableListOf<Segment>()
        var index = floorIndex(start)
        while (boundaries[index] < end) {
            val first = boundaries[index]
            val next = boundaries[index + 1]
            result.add(Segment(maxOf(start, first), minOf(end, next), first >= start && (next <= end || safeEnds[end])))
            index++
        }
        return result
    }

    /** Offer an optional, narrower cut. Never include a frame outside the selection. */
    fun recommend(start: Int, end: Int): IntRange? {
        validate(start, end)
        val index = floorIndex(start)
        val left = if (boundaries[index] == start) start else boundaries[index + 1]
        val right = boundaries[floorIndex(end)]
        return if (left < right) left until right else null
    }

    /** One source, in edit order. No omitted, merged or reordered clips. */
    fun recommend(ranges: List<IntRange>): List<IntRange>? {
        require(ranges.isNotEmpty())
        val result = ranges.map { range ->
            require(!range.isEmpty() && range.last < boundaries.last())
            recommend(range.first, range.last + 1)
        }
        return if (result.any { it == null }) null else result.requireNoNulls()
    }
}
