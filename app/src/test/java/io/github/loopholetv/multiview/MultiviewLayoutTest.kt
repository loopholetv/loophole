package io.github.loopholetv.multiview

import io.github.loopholetv.multiview.PhysicalDirection.DOWN
import io.github.loopholetv.multiview.PhysicalDirection.LEFT
import io.github.loopholetv.multiview.PhysicalDirection.RIGHT
import io.github.loopholetv.multiview.PhysicalDirection.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiviewLayoutTest {
    private fun pictures(vararg n: Int) = n.map { Cell.Picture(it) }

    private val screens = listOf(1920 to 1080, 1280 to 720, 960 to 540, 3840 to 2160, 1366 to 768, 1000 to 1000)

    @Test fun cellsForEveryCount() {
        assertEquals(pictures(0) + Cell.Add, MultiviewLayout.cells(1, addTile = true))
        assertEquals(pictures(0, 1), MultiviewLayout.cells(2, addTile = false))
        assertEquals(pictures(0, 1, 2) + Cell.Add, MultiviewLayout.cells(3, addTile = true))
        assertEquals(pictures(0, 1, 2, 3), MultiviewLayout.cells(4, addTile = false))
        assertEquals(pictures(0), MultiviewLayout.cells(1, addTile = false))
        // The add tile belongs to one and three pictures only.
        assertEquals(listOf(false, true, false, true, false), (0..4).map { MultiviewLayout.showsAddTile(it) })
    }

    @Test fun twoSideBySideAreCentredVertically() {
        for ((w, h) in screens) {
            val cells = MultiviewLayout.cells(2, addTile = false)
            val rects = MultiviewLayout.place(cells, w, h, rtl = false, gapPx = 8f)
            assertEquals(rects[0].top, rects[1].top, 0.01f)
            assertEquals("centred vertically on $w x $h", (h - rects[0].bottom), rects[0].top, 0.01f)
            assertTrue(rects[0].right + 8f <= rects[1].left + 0.01f)
        }
    }

    @Test fun everyCellIsSixteenByNine() {
        for ((w, h) in screens) for (n in 1..4) {
            val rects = MultiviewLayout.place(MultiviewLayout.cells(n, MultiviewLayout.showsAddTile(n)), w, h, rtl = false, gapPx = 8f)
            for (r in rects) assertEquals("$n pictures on $w x $h", 16f / 9f, r.width / r.height, 0.001f)
            assertEquals(1, rects.map { it.width }.distinct().size)
        }
    }

    @Test fun gridFitsTheSafeArea() {
        for ((w, h) in screens) for (n in 1..4) for (rtl in listOf(false, true)) {
            val rects = MultiviewLayout.place(MultiviewLayout.cells(n, MultiviewLayout.showsAddTile(n)), w, h, rtl, gapPx = 8f)
            for (r in rects) {
                assertTrue("left $r on $w x $h", r.left >= w * 0.05f - 0.01f)
                assertTrue("right $r on $w x $h", r.right <= w * 0.95f + 0.01f)
                assertTrue("top $r on $w x $h", r.top >= h * 0.05f - 0.01f)
                assertTrue("bottom $r on $w x $h", r.bottom <= h * 0.95f + 0.01f)
            }
            for (a in rects.indices) for (b in a + 1 until rects.size) {
                val x = a to b
                val noOverlap = rects[a].right <= rects[b].left + 0.01f || rects[b].right <= rects[a].left + 0.01f ||
                    rects[a].bottom <= rects[b].top + 0.01f || rects[b].bottom <= rects[a].top + 0.01f
                assertTrue("cells $x overlap", noOverlap)
            }
        }
    }

    @Test fun theGridIsTheLargestThatFits() {
        // 16:9 screen, two side by side: the width is the limit.
        val two = MultiviewLayout.place(MultiviewLayout.cells(2, false), 1920, 1080, rtl = false, gapPx = 8f)
        assertEquals((1920 * 0.9f - 8f) / 2f, two[0].width, 0.01f)
        // A tall screen with four: the width still limits; a wide one limits by height.
        val wide = MultiviewLayout.place(MultiviewLayout.cells(4, false), 3000, 1000, rtl = false, gapPx = 0f)
        assertEquals(1000 * 0.9f / 2f, wide[0].height, 0.01f)
    }

    @Test fun neighbourByPhysicalDirectionLtr() {
        // 3 pictures and the add tile: [0][1] / [2][3]
        fun go(i: Int, d: PhysicalDirection) = MultiviewLayout.neighbour(i, d, count = 3, addTile = true, rtl = false)
        assertEquals(1, go(0, RIGHT))
        assertEquals(0, go(1, LEFT))
        assertEquals(2, go(0, DOWN))
        assertEquals(0, go(2, UP))
        assertEquals(3, go(2, RIGHT))
        assertEquals(3, go(1, DOWN))
        assertEquals(1, go(3, UP))
    }

    @Test fun neighbourByPhysicalDirectionRtl() {
        // Arabic: picture 1 sits at the right, so Left goes to the cell drawn on the left.
        fun go(i: Int, d: PhysicalDirection) = MultiviewLayout.neighbour(i, d, count = 3, addTile = true, rtl = true)
        assertEquals(1, go(0, LEFT))
        assertNull(go(0, RIGHT))
        assertEquals(0, go(1, RIGHT))
        assertNull(go(1, LEFT))
        assertEquals(2, go(0, DOWN))
        assertEquals(3, go(2, LEFT))
        // The drawn positions agree with the lookup.
        val rects = MultiviewLayout.place(MultiviewLayout.cells(3, true), 1920, 1080, rtl = true, gapPx = 8f)
        assertTrue(rects[0].left > rects[1].left)
        assertTrue(rects[2].left > rects[3].left)
        val two = MultiviewLayout.place(MultiviewLayout.cells(2, false), 1920, 1080, rtl = true, gapPx = 8f)
        assertTrue(two[0].left > two[1].left)
        assertEquals(1, MultiviewLayout.neighbour(0, LEFT, count = 2, addTile = false, rtl = true))
    }

    @Test fun neverWrapsAndNeverLeavesTheGrid() {
        for (n in 1..4) for (rtl in listOf(false, true)) {
            val add = MultiviewLayout.showsAddTile(n)
            val total = n + if (add) 1 else 0
            for (i in 0 until total) for (d in PhysicalDirection.entries) {
                val to = MultiviewLayout.neighbour(i, d, n, add, rtl)
                if (to != null) assertTrue("$n $i $d -> $to", to in 0 until total && to != i)
            }
        }
        // Up on the top row, Left on the left edge, Down on the bottom row do nothing.
        assertNull(MultiviewLayout.neighbour(0, UP, 4, false, rtl = false))
        assertNull(MultiviewLayout.neighbour(1, UP, 4, false, rtl = false))
        assertNull(MultiviewLayout.neighbour(0, LEFT, 4, false, rtl = false))
        assertNull(MultiviewLayout.neighbour(3, DOWN, 4, false, rtl = false))
        assertNull(MultiviewLayout.neighbour(3, RIGHT, 4, false, rtl = false))
        assertNull(MultiviewLayout.neighbour(1, RIGHT, 2, false, rtl = false))
        // A single picture has nowhere to go.
        for (d in PhysicalDirection.entries) assertNull(MultiviewLayout.neighbour(0, d, 1, false, rtl = false))
    }

    @Test fun addTileIsReachable() {
        // One picture: the add tile is on its right (LTR) or its left (RTL).
        assertEquals(1, MultiviewLayout.neighbour(0, RIGHT, 1, true, rtl = false))
        assertEquals(1, MultiviewLayout.neighbour(0, LEFT, 1, true, rtl = true))
        assertEquals(0, MultiviewLayout.neighbour(1, LEFT, 1, true, rtl = false))
        // Three pictures: the add tile is the last cell, below picture 2.
        assertEquals(3, MultiviewLayout.neighbour(1, DOWN, 3, true, rtl = false))
        assertNotNull(MultiviewLayout.neighbour(2, RIGHT, 3, true, rtl = false))
    }

    @Test fun removingAPictureRelaysAndMovesTheLaterOnesUp() {
        // Four pictures become three plus the add tile, and the last picture takes the third cell.
        assertEquals(MultiviewLayout.cells(4, false).size, 4)
        val after = MultiviewLayout.cells(3, MultiviewLayout.showsAddTile(3))
        assertEquals(pictures(0, 1, 2) + Cell.Add, after)
        // Two pictures go from 2x2 to a row of two, centred.
        val rects = MultiviewLayout.place(MultiviewLayout.cells(2, MultiviewLayout.showsAddTile(2)), 1920, 1080, rtl = false, gapPx = 8f)
        assertEquals(2, rects.size)
        assertEquals(rects[0].top, rects[1].top, 0.01f)
        // One picture shows the add tile beside it again.
        assertEquals(pictures(0) + Cell.Add, MultiviewLayout.cells(1, MultiviewLayout.showsAddTile(1)))
    }
}
