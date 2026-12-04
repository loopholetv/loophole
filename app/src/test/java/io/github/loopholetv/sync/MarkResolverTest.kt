package io.github.loopholetv.sync

import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelIndexRow
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.TitleIndexRow
import io.github.loopholetv.record.sameChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkResolverTest {
    private val resolver = MarkResolver()
    private val p1 = xtreamPlaylist(1)
    private val p2 = xtreamPlaylist(2)

    private fun index(
        playlists: List<PlaylistEntity> = listOf(p1, p2),
        channels: List<ChannelIndexRow> = emptyList(),
        films: List<TitleIndexRow> = emptyList(),
        shows: List<TitleIndexRow> = emptyList(),
    ) = ResolutionIndex(playlists, channels.asSequence(), films.asSequence(), shows.asSequence())

    private fun item(playlistId: Long, key: String) = Resolution.Item(playlistId, key)

    @Test fun sameTagAndKeyResolvesDirectly() {
        val idx = index(channels = listOf(ChannelIndexRow(2, "k", "Different name", null)))
        assertEquals(item(2, "k"), resolver.resolve(mark(tag = tagOf(p2), key = "k", name = "Other"), idx))
    }

    @Test fun guideIdBeforeName() {
        val idx = index(
            channels = listOf(
                ChannelIndexRow(1, "by-name", "News One", null),
                ChannelIndexRow(1, "by-guide", "Something else", "news.one"),
            ),
        )
        val m = mark(tag = "other", key = "x", name = "News One", guide = "NEWS.one")
        assertEquals(item(1, "by-guide"), resolver.resolve(m, idx))
    }

    @Test fun exactNormalisedNameOnly() {
        val idx = index(channels = listOf(ChannelIndexRow(1, "hd", "BBC One HD", null), ChannelIndexRow(1, "other", "BBC One Extra", null)))
        // The quality suffix is dropped by the same-channel rule, so HD and plain are one name...
        assertEquals(item(1, "hd"), resolver.resolve(mark(tag = "o", key = "x", name = "bbc one"), idx))
        // ...but a longer or different name is not matched.
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "o", key = "x", name = "BBC Two"), idx))
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "o", key = "x", name = "BBC"), idx))
    }

    @Test fun neverLooserThanTheSameChannelRule() {
        // Two guide ids that differ are never the same channel, whatever the names say.
        val idx = index(channels = listOf(ChannelIndexRow(1, "a", "Sport", "sport.uk")))
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "o", key = "x", name = "Sport", guide = "sport.de"), idx))
        // A side without a guide id is compared on the name.
        assertEquals(item(1, "a"), resolver.resolve(mark(tag = "o", key = "x", name = "Sport"), idx))
        val noGuide = index(channels = listOf(ChannelIndexRow(1, "a", "Sport", null)))
        assertEquals(item(1, "a"), resolver.resolve(mark(tag = "o", key = "x", name = "Sport", guide = "sport.de"), noGuide))
    }

    @Test fun resolutionAgreesWithSameChannelOnEveryPair() {
        val names = listOf("Sport", "Sport HD", "sport 4K", "News", "")
        val guides = listOf(null, "", "g1", "G1", "g2")
        for (n1 in names) for (g1 in guides) for (n2 in names) for (g2 in guides) {
            val local = channelEntity(n1, g1)
            val remote = channelEntity(n2, g2)
            val idx = index(channels = listOf(ChannelIndexRow(1, "local", n1, g1)))
            val resolved = resolver.resolve(mark(tag = "o", key = "x", name = n2, guide = g2), idx) == item(1, "local")
            if (resolved) assertTrue("'$n1'/$g1 vs '$n2'/$g2", sameChannel(local, remote))
        }
    }

    private fun channelEntity(name: String, guide: String?) = ChannelEntity(
        playlistId = 1, key = "k", number = 1, name = name, streamUrl = "u", logo = null, groupTitle = "G", groupOrder = 0,
        sortOrder = 0, tvgId = null, tvgName = null, userAgent = null, referrer = null, catchupType = null,
        catchupDays = null, catchupSource = null, epgChannelId = guide, guideEpgId = guide,
    )

    @Test fun twoCandidatesInOnePlaylistGiveNone() {
        val idx = index(channels = listOf(ChannelIndexRow(1, "a", "Dup", null), ChannelIndexRow(1, "b", "Dup HD", null)))
        assertEquals(Resolution.Ambiguous, resolver.resolve(mark(tag = "o", key = "x", name = "Dup"), idx))
        // The first playlist's pair is not rescued by a single match in a later playlist.
        val later = index(channels = listOf(ChannelIndexRow(1, "a", "Dup", null), ChannelIndexRow(1, "b", "Dup", null), ChannelIndexRow(2, "c", "Dup", null)))
        assertEquals(Resolution.Ambiguous, resolver.resolve(mark(tag = "o", key = "x", name = "Dup"), later))
    }

    @Test fun severalPlaylistsPickTheFirstEnabledInOrder() {
        val rows = listOf(ChannelIndexRow(2, "second", "Same", null), ChannelIndexRow(1, "first", "Same", null))
        assertEquals(item(1, "first"), resolver.resolve(mark(tag = "o", key = "x", name = "Same"), index(channels = rows)))
        val swapped = index(playlists = listOf(p2, p1), channels = rows)
        assertEquals(item(2, "second"), resolver.resolve(mark(tag = "o", key = "x", name = "Same"), swapped))
    }

    @Test fun disabledPlaylistIsSkipped() {
        val off = xtreamPlaylist(1, enabled = false)
        val idx = index(
            playlists = listOf(off, p2),
            channels = listOf(ChannelIndexRow(1, "first", "Same", null), ChannelIndexRow(2, "second", "Same", null)),
        )
        assertEquals(item(2, "second"), resolver.resolve(mark(tag = "o", key = "x", name = "Same"), idx))
        // Not even a same tag and key reaches a turned-off playlist.
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = tagOf(off), key = "first"), idx))
    }

    @Test fun filmTitleAndYearBothPresentMustMatch() {
        val idx = index(films = listOf(TitleIndexRow(1, "f", "Dune", 2021)))
        val kind = SyncKind.MY_FILM
        assertEquals(item(1, "f"), resolver.resolve(mark(kind, "o", "x", name = "dune!", year = 2021), idx))
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(kind, "o", "x", name = "Dune", year = 1984), idx))
    }

    @Test fun filmYearMissingOnOneSideStillMatchesOnTitle() {
        val kind = SyncKind.MY_FILM
        val withYear = index(films = listOf(TitleIndexRow(1, "f", "Dune", 2021)))
        assertEquals(item(1, "f"), resolver.resolve(mark(kind, "o", "x", name = "Dune"), withYear))
        val without = index(films = listOf(TitleIndexRow(1, "f", "Dune", null)))
        assertEquals(item(1, "f"), resolver.resolve(mark(kind, "o", "x", name = "Dune", year = 2021), without))
    }

    @Test fun showByNormalisedTitle() {
        val idx = index(
            films = listOf(TitleIndexRow(1, "f", "Fargo", null)),
            shows = listOf(TitleIndexRow(2, "s", "Fargo!", 1996)),
        )
        assertEquals(item(2, "s"), resolver.resolve(mark(SyncKind.MY_SHOW, "o", "x", name = "FARGO"), idx))
        // A film mark never lands on a show and the other way round.
        assertEquals(item(1, "f"), resolver.resolve(mark(SyncKind.MY_FILM, "o", "x", name = "fargo"), idx))
    }

    @Test fun localFilePlaylistNeverMatchesByTag() {
        val file = filePlaylist(3)
        val idx = index(
            playlists = listOf(p1, file),
            channels = listOf(ChannelIndexRow(3, "k", "Local", null)),
        )
        // A file playlist has no tag, so no mark carries its tag; its channels are not matched by name either.
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "", key = "k", name = "Local"), idx))
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "anything", key = "k", name = "Local"), idx))
    }

    @Test fun noMatchKeepsTheMark() {
        val idx = index(channels = listOf(ChannelIndexRow(1, "a", "Known", null)))
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "o", key = "x", name = "Unknown"), idx))
        // A mark from before hints existed has nothing but its key.
        assertEquals(Resolution.NoMatch, resolver.resolve(mark(tag = "o", key = "x"), idx))
    }
}
