package io.github.loopholetv.sync

import io.github.loopholetv.data.db.ChannelIndexRow
import io.github.loopholetv.data.db.TitleIndexRow
import io.github.loopholetv.record.channelNameKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolutionIndexTest {
    /** A sequence that counts every element it hands out. */
    private class Counting<T>(private val items: List<T>) {
        var reads = 0
        val sequence: Sequence<T> = items.asSequence().onEach { reads++ }
    }

    @Test fun buildsOnePassOverAllChannels() {
        val p1 = xtreamPlaylist(1)
        val p2 = xtreamPlaylist(2)
        val rows = (0 until 5_000).map { ChannelIndexRow(if (it % 2 == 0) 1 else 2, "k$it", "Channel $it", "g$it") }
        val films = (0 until 300).map { TitleIndexRow(1, "f$it", "Film $it", 2000) }
        val shows = (0 until 100).map { TitleIndexRow(2, "s$it", "Show $it", null) }
        val c = Counting(rows)
        val f = Counting(films)
        val s = Counting(shows)

        val index = ResolutionIndex(listOf(p1, p2), c.sequence, f.sequence, s.sequence)
        val resolver = MarkResolver()
        for (i in 0 until 5_000) {
            val tag = tagOf(if (i % 2 == 0) p1 else p2)
            // Half resolve by tag and key, half by name only: neither reads the rows again.
            val m = if (i % 4 < 2) mark(tag = tag, key = "k$i") else mark(tag = "other", key = "x$i", name = "Channel $i")
            assertTrue(resolver.resolve(m, index) is Resolution.Item)
        }

        assertEquals(5_000, c.reads)
        assertEquals(300, f.reads)
        assertEquals(100, s.reads)
    }

    @Test fun indexesByTagKeyGuideNameTitle() {
        val p1 = xtreamPlaylist(1)
        val p2 = xtreamPlaylist(2)
        val index = ResolutionIndex(
            listOf(p1, p2),
            sequenceOf(
                ChannelIndexRow(1, "a", "BBC One HD", " EPG.One "),
                ChannelIndexRow(2, "b", "BBC One", null),
            ),
            sequenceOf(TitleIndexRow(1, "f1", "The Film!", 1999)),
            sequenceOf(TitleIndexRow(2, "s1", "The Show", null)),
        )

        assertEquals(1L, index.byTagKey(SyncKind.FAVOURITE, tagOf(p1), "a"))
        assertEquals(2L, index.byTagKey(SyncKind.FAVOURITE, tagOf(p2), "b"))
        assertNull(index.byTagKey(SyncKind.FAVOURITE, tagOf(p1), "b"))
        assertEquals(1L, index.byTagKey(SyncKind.MY_FILM, tagOf(p1), "f1"))
        assertEquals(2L, index.byTagKey(SyncKind.MY_SHOW, tagOf(p2), "s1"))

        assertEquals(listOf("a"), index.byGuideId("epg.one").map { it.key })
        assertEquals(listOf("a", "b"), index.byNameKey(channelNameKey("BBC One")).map { it.key })
        assertEquals(listOf("f1"), index.byTitleKey(SyncKind.MY_FILM, titleKey("the film")).map { it.key })
        assertEquals(1999, index.byTitleKey(SyncKind.MY_FILM, titleKey("the film")).single().year)
        assertEquals(listOf("s1"), index.byTitleKey(SyncKind.MY_SHOW, titleKey("THE SHOW")).map { it.key })
        assertTrue(index.byTitleKey(SyncKind.MY_FILM, titleKey("the show")).isEmpty())
    }

    @Test fun disabledAndLocalFilePlaylistsAreNotIndexed() {
        val on = xtreamPlaylist(1)
        val off = xtreamPlaylist(2, enabled = false)
        val file = filePlaylist(3)
        val index = ResolutionIndex(
            listOf(on, off, file),
            sequenceOf(ChannelIndexRow(1, "a", "One", null), ChannelIndexRow(2, "b", "One", null), ChannelIndexRow(3, "c", "One", null)),
            emptySequence(),
            emptySequence(),
        )
        assertEquals(listOf("a"), index.byNameKey(channelNameKey("One")).map { it.key })
        assertNull(index.byTagKey(SyncKind.FAVOURITE, tagOf(off), "b"))
    }
    @Test fun resolvingThousandsOfMarksOverALargeIndexIsFast() {
        val p = xtreamPlaylist(1)
        val channels = (0 until 60_000).map { ChannelIndexRow(1, "k$it", "Channel number $it", "g$it") }
        val films = (0 until 8_000).map { TitleIndexRow(1, "f$it", "Film $it", 2000 + it % 20) }
        val started = System.nanoTime()
        val index = ResolutionIndex(listOf(p), channels.asSequence(), films.asSequence(), emptySequence())
        val resolver = MarkResolver()
        var found = 0
        for (i in 0 until 5_000) {
            if (resolver.resolve(mark(tag = "o", key = "x$i", name = "channel number ${i * 7}"), index) is Resolution.Item) found++
            if (resolver.resolve(mark(SyncKind.MY_FILM, "o", "y$i", name = "film ${i % 8_000}"), index) is Resolution.Item) found++
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(10_000, found)
        assertTrue("took $ms ms", ms < 10_000)
    }
}
