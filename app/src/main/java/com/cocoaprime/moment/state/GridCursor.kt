package com.cocoaprime.moment.state

internal enum class GridStep { LEFT, RIGHT, UP, DOWN, PREVIOUS, NEXT }

/** The page is derived from the selected ID, even when a different display takes over. */
internal class GridCursor {
    private var slot = -1
    private var last = -1
    private var width = 0

    fun reset() { last = -1 }

    fun move(index: Int, count: Int, columns: Int, rows: Int, step: GridStep): Int {
        if (index !in 0 until count) return index
        val row = index / columns
        val page = columns * rows
        if (last != index || width != columns) slot = index % page
        width = columns
        val column = slot % columns
        val start = index / page * page
        val target = when (step) {
            GridStep.LEFT -> if (index % columns > 0) index - 1 else index
            GridStep.RIGHT -> if (index % columns < columns - 1 && index + 1 < count) index + 1 else index
            GridStep.UP -> if (row > 0) (row - 1) * columns + column else index
            GridStep.DOWN -> if ((row + 1) * columns < count) (row + 1) * columns + column else index
            GridStep.PREVIOUS -> if (start > 0) start - page + slot else index
            GridStep.NEXT -> if (start + page < count) start + page + slot else index
        }
        if (target != index && step != GridStep.NEXT && step != GridStep.PREVIOUS) slot = target % page
        last = target.coerceAtMost(count - 1)
        return last
    }
}
