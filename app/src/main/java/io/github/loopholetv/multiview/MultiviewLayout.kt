package io.github.loopholetv.multiview

/** A way a key moves on the screen, whatever the language's reading direction is. */
enum class PhysicalDirection { UP, DOWN, LEFT, RIGHT }

/** One cell of the grid in logical order: picture [index] of the grid, or the add tile. */
sealed interface Cell {
    data class Picture(val index: Int) : Cell

    data object Add : Cell
}

/** Where a cell is drawn, in pixels from the top left of the screen. */
data class CellRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

/**
 * The geometry of the grid, with no Android in it. Cells come in logical order (the order pictures were added, the
 * add tile last); [place] draws them, mirrored in right-to-left languages, and [neighbour] moves by the physical
 * direction of a key.
 */
object MultiviewLayout {
    /** The share of each screen edge that stays empty. */
    private const val SAFE_EDGE = 0.05f
    private const val RATIO = 16f / 9f

    /** The add tile sits beside one picture and beside three, and nowhere else. */
    fun showsAddTile(count: Int): Boolean = count == 1 || count == 3

    fun cells(count: Int, addTile: Boolean): List<Cell> =
        List(count) { Cell.Picture(it) as Cell } + if (addTile) listOf(Cell.Add) else emptyList()

    private fun columns(total: Int) = if (total <= 1) 1 else 2

    private fun rows(total: Int) = (total + columns(total) - 1) / columns(total)

    /** The cell at logical [index] as a row and a physical column. */
    private fun position(index: Int, total: Int, rtl: Boolean): Pair<Int, Int> {
        val cols = columns(total)
        val logical = index % cols
        return index / cols to if (rtl) cols - 1 - logical else logical
    }

    /**
     * The largest 16:9 grid inside the safe area, centred; [gapPx] apart. The result is in logical order, so cell 0
     * is the first picture wherever it is drawn.
     */
    fun place(cells: List<Cell>, widthPx: Int, heightPx: Int, rtl: Boolean, gapPx: Float = 0f): List<CellRect> {
        val total = cells.size
        if (total == 0) return emptyList()
        val cols = columns(total)
        val rows = rows(total)
        val areaW = widthPx * (1 - 2 * SAFE_EDGE)
        val areaH = heightPx * (1 - 2 * SAFE_EDGE)
        val byWidth = (areaW - gapPx * (cols - 1)) / cols
        val byHeight = (areaH - gapPx * (rows - 1)) / rows * RATIO
        val w = minOf(byWidth, byHeight)
        val h = w / RATIO
        val gridW = cols * w + gapPx * (cols - 1)
        val gridH = rows * h + gapPx * (rows - 1)
        val x0 = (widthPx - gridW) / 2
        val y0 = (heightPx - gridH) / 2
        return List(total) { i ->
            val (row, col) = position(i, total, rtl)
            CellRect(x0 + col * (w + gapPx), y0 + row * (h + gapPx), w, h)
        }
    }

    /**
     * The cell a key press moves the focus to, or null when there is none: it never wraps and never leaves the
     * grid. [index] and the result are logical; in a right-to-left language picture 1 sits at the right, and Left
     * goes to the cell drawn on the left.
     */
    fun neighbour(index: Int, direction: PhysicalDirection, count: Int, addTile: Boolean, rtl: Boolean): Int? {
        val total = count + if (addTile) 1 else 0
        if (index !in 0 until total) return null
        val (row, col) = position(index, total, rtl)
        val (toRow, toCol) = when (direction) {
            PhysicalDirection.UP -> row - 1 to col
            PhysicalDirection.DOWN -> row + 1 to col
            PhysicalDirection.LEFT -> row to col - 1
            PhysicalDirection.RIGHT -> row to col + 1
        }
        return (0 until total).firstOrNull { position(it, total, rtl) == toRow to toCol }
    }
}
