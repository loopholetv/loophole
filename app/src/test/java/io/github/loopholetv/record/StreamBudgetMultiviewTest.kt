package io.github.loopholetv.record

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamBudgetMultiviewTest {
    /** The decision as it stood before pictures existed, kept to prove nothing else moved. */
    private fun before(host: String, limit: Int, uses: List<StreamUse>, watching: Long?): StartDecision {
        val here = uses.filter { it.host == host }
        if (here.size < limit) return StartDecision.Start
        if (watching != null && here.any { it.what != Use.RECORDING && it.channelId == watching }) {
            return StartDecision.TakeWatched(watching)
        }
        val others = here.filter { it.what != Use.RECORDING }
        if (others.isNotEmpty() && others.all { it.what == Use.PREVIEW }) return StartDecision.TakePreview
        val busy = others.firstOrNull { it.what == Use.PLAYER || it.what == Use.CAST }
        if (busy != null) return StartDecision.Warn(busy.what)
        return StartDecision.OverLimit
    }

    private fun use(host: String, what: Use, channel: Long? = null) = StreamUse(host, what, channel)

    @Test fun decideStartIsUnchangedWithoutTiles() {
        val kinds = listOf(Use.PREVIEW, Use.PLAYER, Use.CAST, Use.RECORDING)
        val hosts = listOf("a.example.test", "b.example.test")
        val singles = hosts.flatMap { h -> kinds.map { k -> use(h, k, if (k == Use.RECORDING) 7 else 1) } }
        val lists = mutableListOf<List<StreamUse>>(emptyList())
        for (x in singles) {
            lists += listOf(x)
            for (y in singles) {
                lists += listOf(x, y)
                for (z in singles) lists += listOf(x, y, z)
            }
        }
        var checked = 0
        for (limit in 1..3) {
            for (uses in lists) {
                for (watching in listOf<Long?>(null, 1L, 7L)) {
                    assertEquals("$limit $uses $watching", before("a.example.test", limit, uses, watching),
                        decideStart("a.example.test", limit, uses, watching))
                    checked++
                }
            }
        }
        assertEquals(3 * lists.size * 3, checked)
    }

    @Test fun aTileIsBusy() {
        val d = decideStart("a.example.test", 1, listOf(use("a.example.test", Use.MULTIVIEW, 1)), watchingSameChannel = null)
        assertEquals(StartDecision.Warn(Use.MULTIVIEW), d)
    }

    @Test fun aTileOnTheRecordingsChannelIsTakenOver() {
        val d = decideStart("a.example.test", 1, listOf(use("a.example.test", Use.MULTIVIEW, 5)), watchingSameChannel = 5)
        assertEquals(StartDecision.TakeWatched(5), d)
    }

    @Test fun aTileAndAPreviewIsNotAPreview() {
        val uses = listOf(use("a.example.test", Use.PREVIEW, 2), use("a.example.test", Use.MULTIVIEW, 3))
        assertEquals(StartDecision.Warn(Use.MULTIVIEW), decideStart("a.example.test", 2, uses, null))
    }

    @Test fun tilesOnAnotherHostDoNotCount() {
        val uses = listOf(use("b.example.test", Use.MULTIVIEW, 3))
        assertEquals(StartDecision.Start, decideStart("a.example.test", 1, uses, null))
    }
}
