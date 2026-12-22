package io.github.loopholetv.sync

import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.profile.ProfileId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncWireProfilesTest {
    private val kid = ProfileId.parse("0123456789abcdef")!!
    private val other = ProfileId.parse("fedcba9876543210")!!

    private fun mark(profile: String = "main", key: String = "k", stamp: Long = 5L) =
        SyncMarkEntity(SyncKind.FAVOURITE, profile, "tag", key, true, stamp, "node")

    private fun record(
        id: ProfileId = kid,
        name: String? = "Ann",
        colour: Int = 3,
        kids: Boolean = false,
        deleted: Boolean = false,
        into: ProfileId? = null,
        stamp: Long = 9L,
        node: String = "tv-a",
    ) = ProfileRecord(id, name, colour, kids, deleted, into, stamp, node)

    private fun ok(bytes: ByteArray) = (SyncWire.decode(bytes) as SyncWire.Decoded.Ok).message

    private fun decodeJson(json: String) = ok(json.toByteArray())

    @Test fun aVersion1MessageIsReadAsMain() {
        val m = decodeJson("""{"v":1,"since":2,"marks":[{"k":"F","t":"t","i":"a","p":true,"s":1,"n":"x"}]}""")
        assertEquals(listOf("main"), m.marks.map { it.profileId })
        assertTrue(m.profiles.isEmpty())
    }

    @Test fun aVersion1MessageIgnoresProfileFieldsItShouldNotHave() {
        val m = decodeJson(
            """{"v":1,"since":0,"profiles":[{"id":"0123456789abcdef","c":1,"s":1,"n":"x"}],""" +
                """"marks":[{"k":"F","t":"t","i":"a","p":true,"s":1,"n":"x","pf":"0123456789abcdef"}]}""",
        )
        assertTrue(m.profiles.isEmpty())
        assertEquals(listOf("main"), m.marks.map { it.profileId })
    }

    @Test fun aVersion2MessageRoundTripsMarksOfSeveralProfiles() {
        val marks = listOf(mark("main", "a"), mark(kid.value, "b"), mark(other.value, "c"))
        val profiles = listOf(record(), record(id = other, name = null, kids = true, deleted = true, into = kid, stamp = 77L, node = "tv-b"))
        val m = ok(SyncWire.encode(2, 4, marks, profiles, more = true))
        assertEquals(2, m.version)
        assertEquals(4L, m.since)
        assertTrue(m.more)
        assertEquals(marks.map { Triple(it.profileId, it.itemKey, it.stamp) }, m.marks.map { Triple(it.profileId, it.itemKey, it.stamp) })
        assertEquals(profiles, m.profiles)
    }

    @Test fun mainMarksOmitPf() {
        val text = String(SyncWire.encode(2, 0, listOf(mark("main", "a"), mark(kid.value, "b"))))
        assertEquals(1, Regex("\"pf\"").findAll(text).count())
        assertTrue(text.contains("\"pf\":\"${kid.value}\""))
    }

    @Test fun aV2TvSendsAV1PeerOnlyMainMarksAndNoProfileData() {
        val text = String(SyncWire.encode(1, 0, listOf(mark("main", "a"), mark(kid.value, "b")), listOf(record())))
        assertFalse(text.contains("pf"))
        assertFalse(text.contains("profiles"))
        val m = ok(text.toByteArray())
        assertEquals(listOf("a"), m.marks.map { it.itemKey })
        assertTrue(m.profiles.isEmpty())
    }

    @Test fun aMessageNewerThanTwoIsNewer() {
        assertTrue(SyncWire.decode("""{"v":3,"since":0,"marks":[]}""".toByteArray()) is SyncWire.Decoded.Newer)
        assertEquals(2, SyncWire.MAX_VERSION)
    }

    @Test fun aBadProfileRecordIsSkippedNotTheMessage() {
        val long = "x".repeat(21)
        val json = """{"v":2,"since":0,"marks":[],"profiles":[
            {"id":"0123456789abcdef","name":"Good","c":1,"s":1,"n":"x"},
            {"id":"not-an-id","name":"Bad id","c":1,"s":1,"n":"x"},
            {"id":"1111111111111111","name":"$long","c":1,"s":1,"n":"x"},
            {"id":"2222222222222222","name":"Colour","c":8,"s":1,"n":"x"},
            {"id":"3333333333333333","name":"Node","c":1,"s":1,"n":"${"n".repeat(65)}"},
            {"id":"4444444444444444","name":"Stamp","c":1,"s":-1,"n":"x"},
            {"id":"5555555555555555","name":"Into","c":1,"s":1,"n":"x","into":"nope"},
            {"id":"6666666666666666","name":"Plain","c":1,"s":1,"n":"x"},
            {"id":"7777777777777777","name":5,"c":1,"s":1,"n":"x"},
            {"id":"8888888888888888","name":"Float stamp","c":1,"s":1e40,"n":"x"},
            "not an object",
            {"id":"9999999999999999","name":"Last","c":0,"kids":true,"s":2,"n":"y"}
        ]}"""
        val m = decodeJson(json)
        assertEquals(listOf("0123456789abcdef", "6666666666666666", "9999999999999999"), m.profiles.map { it.id.value })
        assertTrue(m.profiles[2].kids)
    }

    @Test fun aNameOfTwentyCharactersIsKept() {
        val twenty = "e".repeat(20)
        val m = decodeJson("""{"v":2,"since":0,"marks":[],"profiles":[{"id":"main","name":"$twenty","c":0,"s":1,"n":"x"}]}""")
        assertEquals(twenty, m.profiles.single().name)
    }

    @Test fun aMarkWithABadPfIsSkipped() {
        val json = """{"v":2,"since":0,"marks":[
            {"k":"F","t":"t","i":"bad","p":true,"s":1,"n":"x","pf":"NOT"},
            {"k":"F","t":"t","i":"num","p":true,"s":1,"n":"x","pf":7},
            {"k":"F","t":"t","i":"good","p":true,"s":1,"n":"x","pf":"0123456789abcdef"},
            {"k":"F","t":"t","i":"plain","p":true,"s":1,"n":"x"}]}"""
        val m = decodeJson(json)
        assertEquals(listOf("good", "plain"), m.marks.map { it.itemKey })
        assertEquals(listOf(kid.value, "main"), m.marks.map { it.profileId })
    }

    @Test fun unknownFieldsAreStillSkipped() {
        val json = """{"v":2,"since":0,"future":{"a":[1]},"marks":[{"k":"F","t":"t","i":"a","p":true,"s":1,"n":"x","extra":[1,2]}],
            "profiles":[{"id":"main","name":"Me","c":2,"s":3,"n":"x","extra":{"a":1},"more":[true]}]}"""
        val m = decodeJson(json)
        assertEquals(1, m.marks.size)
        assertEquals(1, m.profiles.size)
    }

    @Test fun recordsBeyondTheCapsAreIgnored() {
        fun id(i: Int) = "%016x".format(i)
        val live = (1..20).joinToString(",") { """{"id":"${id(it)}","name":"L$it","c":1,"s":1,"n":"x"}""" }
        val dead = (101..180).joinToString(",") { """{"id":"${id(it)}","c":1,"del":true,"s":1,"n":"x"}""" }
        val m = decodeJson("""{"v":2,"since":0,"marks":[],"profiles":[$live,$dead]}""")
        assertEquals(16, m.profiles.count { !it.deleted })
        assertEquals(64, m.profiles.count { it.deleted })
        assertEquals((1..16).map { id(it) }, m.profiles.filter { !it.deleted }.map { it.id.value })
        assertEquals((101..164).map { id(it) }, m.profiles.filter { it.deleted }.map { it.id.value })
    }

    @Test fun theEncoderCapsLiveAndDeletedRecords() {
        fun id(i: Int) = ProfileId.parse("%016x".format(i))!!
        val all = (1..20).map { record(id = id(it)) } + (101..180).map { record(id = id(it), deleted = true, name = null) }
        val m = ok(SyncWire.encode(2, 0, emptyList(), all))
        assertEquals(16, m.profiles.count { !it.deleted })
        assertEquals(64, m.profiles.count { it.deleted })
    }

    @Test fun theEncoderLeavesOutARecordARecipientWouldSkip() {
        val m = ok(SyncWire.encode(2, 0, emptyList(), listOf(record(colour = 8), record(id = other, name = "y".repeat(21)), record(id = ProfileId.MAIN))))
        assertEquals(listOf("main"), m.profiles.map { it.id.value })
    }

    private fun maximalMark(i: Int): SyncMarkEntity {
        val esc = "\"".repeat(250)
        return SyncMarkEntity(
            SyncKind.MY_FILM, other.value, "t".repeat(64), "$i".padEnd(512, '"'), true, Long.MAX_VALUE, "n".repeat(64),
            esc, esc, esc, 9_999,
        )
    }

    private fun maximalRecords(): List<ProfileRecord> {
        val worstName = "\u0001".repeat(20)
        val worstNode = "\u0001".repeat(64)
        fun id(i: Int) = ProfileId.parse("%016x".format(i))!!
        return (1..16).map { ProfileRecord(id(it), worstName, 7, true, false, id(it + 500), Long.MAX_VALUE, worstNode) } +
            (101..164).map { ProfileRecord(id(it), worstName, 7, true, true, id(it + 500), Long.MAX_VALUE, worstNode) }
    }

    @Test fun theEnvelopeHoldsAFullPagePlusAMaximalProfileBlock() {
        val records = maximalRecords()
        var room = SyncWire.MAX_BYTES - SyncWire.ENVELOPE_BYTES
        val marks = ArrayList<SyncMarkEntity>()
        for (i in 0 until SyncWire.MAX_MARKS) {
            val m = maximalMark(i)
            val size = SyncWire.encodedSize(m)
            if (size > room) break
            room -= size
            marks += m
        }
        assertTrue(marks.size > 100)
        val bytes = SyncWire.encode(2, Long.MAX_VALUE, marks, records, more = true)
        assertTrue("message of ${bytes.size} bytes", bytes.size <= SyncWire.MAX_BYTES)
        val m = ok(bytes)
        assertEquals(marks.size, m.marks.size)
        assertEquals(80, m.profiles.size)
    }

    @Test fun aFullPageOfTypicalMarksAndTheBlockFitTogether() {
        val marks = (0 until SyncWire.MAX_MARKS).map { mark(kid.value, "key-$it").copy(name = "Name $it") }
        val bytes = SyncWire.encode(2, 0, marks, maximalRecords())
        assertTrue(bytes.size <= SyncWire.MAX_BYTES)
        assertEquals(SyncWire.MAX_MARKS, ok(bytes).marks.size)
    }

    @Test fun maxProfileBlockBytesIsWhatTheConstantCovers() {
        val block = SyncWire.maxProfileBlockBytes()
        assertTrue(block > 0)
        assertTrue("constant ${SyncWire.ENVELOPE_BYTES} for block $block", SyncWire.ENVELOPE_BYTES >= block + 1_024)
        assertTrue("constant is not wasteful", SyncWire.ENVELOPE_BYTES < block + 2_048)
        val real = SyncWire.encode(2, Long.MAX_VALUE, emptyList(), maximalRecords()).size
        assertTrue(real <= block + 1_024)
    }

    @Test fun aNameWithQuotesAndControlCharactersEscapesWithinTheBound() {
        val nasty = "\"\\\u0000\u0001\n\t\"\\\u001f\"\\\u0000\u0001\n\t\"\\\u001f\"\\"
        assertEquals(20, nasty.length)
        val r = record(name = nasty, node = "\u0001".repeat(64))
        val bytes = SyncWire.encode(2, 0, emptyList(), listOf(r))
        assertTrue(bytes.size <= 1_024 + SyncWire.maxProfileBlockBytes())
        assertEquals(nasty, ok(bytes).profiles.single().name)
    }

    @Test fun toStringOfARecordShowsNoNameOrId() {
        val r = record(name = "Secret Name")
        assertFalse(r.toString().contains("Secret"))
        assertFalse(r.toString().contains(kid.value))
        assertFalse(r.toString().contains("tv-a"))
        val m = ok(SyncWire.encode(2, 0, listOf(mark(kid.value, "private-key")), listOf(r)))
        assertFalse(m.toString().contains("private-key"))
        assertFalse(m.toString().contains("Secret"))
    }

    @Test fun aProfileBlockWithNoRecordsIsOmitted() {
        assertFalse(String(SyncWire.encode(2, 0, emptyList())).contains("profiles"))
    }
}
