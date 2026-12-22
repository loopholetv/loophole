package io.github.loopholetv.ui.cast

import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastInvite
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.CastView
import io.github.loopholetv.cast.StopReason
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.link.LinkState
import io.github.loopholetv.link.LinkView
import io.github.loopholetv.setup.SetupState
import io.github.loopholetv.setup.SetupView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.R

@OptIn(ExperimentalCoroutinesApi::class)
class TvsViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeCast : CastView {
        override val state = MutableStateFlow<CastState>(CastState.Off)
        override val peers = MutableStateFlow<List<CastPeer>>(emptyList())
        override val invite = MutableStateFlow<CastInvite?>(null)
        override val messages = MutableSharedFlow<UiText>()
        val joined = mutableListOf<String>()
        val stopped = mutableListOf<StopReason>()
        override fun startCasting() {}
        override fun stopCasting(reason: StopReason) { stopped += reason }
        override fun join(peerId: String) { joined += peerId }
        override fun leave() {}
        override fun ignoreInvite() {}
    }

    private class FakeSetup : SetupView {
        override val state = MutableStateFlow<SetupState>(SetupState.Idle)
        val calls = mutableListOf<String>()
        override fun sendTo(peerId: String) { calls += "sendTo:$peerId" }
        override fun copyFrom(peerId: String) { calls += "copyFrom:$peerId" }
        override fun enterCode(code: String) {}
        override fun cancel() {}
    }

    private class FakeLink : LinkView {
        override val state = MutableStateFlow<LinkState>(LinkState.Idle)
        override val groupTag = MutableStateFlow<String?>(null)
        val started = mutableListOf<String>()
        override fun start(peer: CastPeer) { started += peer.id }
        override fun submitCode(code: String) {}
        override fun showCode() {}
        override fun decline() {}
        override fun cancel() {}
    }

    private fun peer(
        id: String,
        name: String,
        status: CastStatus,
        setup: Int = CastAnnounce.SETUP_VERSION,
        sync: Int = 0,
        grp: String? = null,
    ) = CastPeer(
        id = id, name = name, host = "192.168.1.20", port = 8000, status = status, accepts = true,
        castId = if (status == CastStatus.CASTING) "c-$id" else null,
        token = if (status == CastStatus.CASTING) "t-$id" else null,
        castStartedAtMs = if (status == CastStatus.CASTING) 1L else null,
        lastSeenMs = 0,
        setup = setup,
        sync = sync,
        grp = grp,
    )

    @Test
    fun tvsRowsThisTvFirstThenByName() {
        val cast = FakeCast()
        // Arrives unsorted: the rows still list this TV first, then the others by name.
        cast.peers.value = listOf(
            peer("b", "kitchen", CastStatus.IDLE),
            peer("a", "Bedroom", CastStatus.WATCHING),
            peer("c", "Living room", CastStatus.CASTING),
        )
        val vm = TvsViewModel(cast)

        val rows = vm.ui.value.rows
        assertEquals(TvRow.ThisTv(CastStatus.IDLE, canStop = false), rows.first())
        assertEquals(listOf("Bedroom", "kitchen", "Living room"), rows.drop(1).map { (it as TvRow.Peer).name })
        assertEquals(
            listOf("Watching", "Idle", "Casting"),
            rows.drop(1).map { EnglishTexts.get(statusLabel((it as TvRow.Peer).status)) },
        )
        assertNull(vm.ui.value.emptyText)
    }

    @Test
    fun thisTvShowsWhatItDoes() {
        val cast = FakeCast()
        val playing = MutableStateFlow(false)
        val vm = TvsViewModel(cast, playing)
        assertEquals(TvRow.ThisTv(CastStatus.IDLE, canStop = false), vm.ui.value.rows.first())

        playing.value = true
        assertEquals(TvRow.ThisTv(CastStatus.WATCHING, canStop = false), vm.ui.value.rows.first())

        cast.state.value = CastState.Casting(followers = 2)
        assertEquals(TvRow.ThisTv(CastStatus.CASTING, canStop = true), vm.ui.value.rows.first())

        cast.state.value = CastState.Following(peer("c", "Living room", CastStatus.CASTING))
        assertEquals(TvRow.ThisTv(CastStatus.WATCHING, canStop = false), vm.ui.value.rows.first())
    }

    @Test
    fun okOnCastingTvOpensMenuWithJoinFirst() {
        val cast = FakeCast()
        cast.peers.value = listOf(peer("c", "Living room", CastStatus.CASTING))
        val vm = TvsViewModel(cast)

        assertFalse("the menu opens in the panel", vm.onOk(vm.ui.value.rows[1]))

        val menu = vm.menu.value!!
        assertEquals("Living room", menu.name)
        assertEquals(listOf(TvAction.JOIN, TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), menu.actions)
        assertEquals(listOf("Join cast", "Copy this TV's setup", "Send my setup to this TV", "Link this TV"), menu.actions.map { EnglishTexts.get(actionLabel(it)) })
        assertNull(menu.olderVersion)
        assertEquals(emptyList<String>(), cast.joined)

        // OK then OK joins, as before.
        assertTrue("joining closes the panel", vm.onAction(menu.actions.first()))
        assertEquals(listOf("c"), cast.joined)
        assertNull(vm.menu.value)
    }

    @Test
    fun okOnIdleTvOpensMenuWithoutJoin() {
        val cast = FakeCast()
        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE), peer("b", "Kitchen", CastStatus.WATCHING))
        val vm = TvsViewModel(cast)

        assertFalse(vm.onOk(vm.ui.value.rows[1]))
        assertEquals(listOf(TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), vm.menu.value!!.actions)
        vm.closeMenu()
        assertNull(vm.menu.value)

        assertFalse(vm.onOk(vm.ui.value.rows[2]))
        assertEquals("Kitchen", vm.menu.value!!.name)
        assertEquals(listOf(TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), vm.menu.value!!.actions)
        assertEquals(emptyList<String>(), cast.joined)
    }

    @Test
    fun menuCopiesBothWays() {
        val cast = FakeCast()
        val setup = FakeSetup()
        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE))
        val vm = TvsViewModel(cast, setup = setup)

        vm.onOk(vm.ui.value.rows[1])
        assertTrue("a copy closes the panel", vm.onAction(TvAction.COPY_FROM))
        vm.onOk(vm.ui.value.rows[1])
        assertTrue(vm.onAction(TvAction.SEND_TO))

        assertEquals(listOf("copyFrom:a", "sendTo:a"), setup.calls)
    }

    @Test
    fun olderTvCantCopy() {
        val cast = FakeCast()
        val setup = FakeSetup()
        cast.peers.value = listOf(peer("o", "Den", CastStatus.CASTING, setup = 0))
        val vm = TvsViewModel(cast, setup = setup)

        vm.onOk(vm.ui.value.rows[1])
        val menu = vm.menu.value!!
        assertEquals("Den is on an older version of Loophole.", menu.olderVersion?.resolve(EnglishTexts))
        assertEquals(listOf(TvAction.JOIN, TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), menu.actions)

        assertFalse(vm.onAction(TvAction.COPY_FROM))
        assertFalse(vm.onAction(TvAction.SEND_TO))
        assertEquals(emptyList<String>(), setup.calls)
        // Casting still works with an older TV.
        assertTrue(vm.onAction(TvAction.JOIN))
        assertEquals(listOf("o"), cast.joined)
    }

    @Test
    fun aTvOnTheOldSetupVersionCantCopy() {
        val cast = FakeCast()
        val setup = FakeSetup()
        cast.peers.value = listOf(peer("o", "Den", CastStatus.IDLE, setup = CastAnnounce.SETUP_VERSION - 1))
        val vm = TvsViewModel(cast, setup = setup)

        vm.onOk(vm.ui.value.rows[1])
        assertEquals("Den is on an older version of Loophole.", vm.menu.value!!.olderVersion?.resolve(EnglishTexts))
        assertFalse(vm.onAction(TvAction.COPY_FROM))
        assertFalse(vm.onAction(TvAction.SEND_TO))
        assertEquals(emptyList<String>(), setup.calls)
    }

    @Test
    fun copySetupWithASetup2TvIsRefused() {
        val cast = FakeCast()
        val setup = FakeSetup()
        cast.peers.value = listOf(peer("o", "Den", CastStatus.IDLE, setup = 2))
        val vm = TvsViewModel(cast, setup = setup)

        vm.onOk(vm.ui.value.rows[1])
        assertEquals("Den is on an older version of Loophole.", vm.menu.value!!.olderVersion?.resolve(EnglishTexts))
        assertFalse(vm.onAction(TvAction.COPY_FROM))
        assertFalse(vm.onAction(TvAction.SEND_TO))
        assertEquals(emptyList<String>(), setup.calls)
    }

    @Test
    fun copySetupWithASetup3TvIsOffered() {
        val cast = FakeCast()
        val setup = FakeSetup()
        cast.peers.value = listOf(peer("o", "Den", CastStatus.IDLE, setup = 3))
        val vm = TvsViewModel(cast, setup = setup)

        vm.onOk(vm.ui.value.rows[1])
        assertNull(vm.menu.value!!.olderVersion)
        assertTrue(vm.onAction(TvAction.COPY_FROM))
        assertEquals(listOf("copyFrom:o"), setup.calls)
    }

    @Test
    fun joinOnTvThatStoppedMeanwhileDoesNothing() {
        val cast = FakeCast()
        cast.peers.value = listOf(peer("c", "Living room", CastStatus.CASTING))
        val vm = TvsViewModel(cast)
        vm.onOk(vm.ui.value.rows[1])

        // The menu on screen is older than the list: what the TV does now decides.
        cast.peers.value = listOf(peer("c", "Living room", CastStatus.IDLE))

        assertFalse(vm.onAction(TvAction.JOIN))
        assertEquals(emptyList<String>(), cast.joined)
        assertEquals(listOf(TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), vm.menu.value!!.actions)
    }

    @Test
    fun menuClosesWhenTheTvLeaves() {
        val cast = FakeCast()
        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE))
        val vm = TvsViewModel(cast)
        vm.onOk(vm.ui.value.rows[1])

        cast.peers.value = emptyList()

        assertNull(vm.menu.value)
    }

    @Test
    fun emptyText() {
        val cast = FakeCast()
        val vm = TvsViewModel(cast)

        assertEquals("No other TVs found. Open Loophole on another TV on the same network.", vm.ui.value.emptyText?.resolve(EnglishTexts))
        // This TV is listed even when no other TV is.
        assertEquals(listOf<TvRow>(TvRow.ThisTv(CastStatus.IDLE, canStop = false)), vm.ui.value.rows)

        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE))
        assertNull(vm.ui.value.emptyText)
    }

    @Test
    fun thisTvRowStopsCasting() {
        val cast = FakeCast()
        val vm = TvsViewModel(cast)

        // Not casting: OK on this TV does nothing.
        assertFalse(vm.onOk(vm.ui.value.rows.first()))
        assertEquals(emptyList<StopReason>(), cast.stopped)

        cast.state.value = CastState.Casting(followers = 1)
        val close = vm.onOk(vm.ui.value.rows.first())

        assertFalse("the panel stays open on this TV's row", close)
        assertEquals(listOf(StopReason.STOPPED), cast.stopped)
        assertEquals("Stop casting", EnglishTexts.get(R.string.player_cast_stop_action))
    }

    @Test
    fun linkActionOfferedForSyncTvs() {
        val cast = FakeCast()
        val link = FakeLink()
        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE, sync = 1))
        val vm = TvsViewModel(cast, link = link)
        vm.onOk(vm.ui.value.rows[1])

        val menu = vm.menu.value!!
        assertTrue(TvAction.LINK in menu.actions)
        assertEquals(LinkOffer.AVAILABLE, menu.link)
        assertEquals("Link this TV", EnglishTexts.get(linkLabel(menu.link)))
        assertEquals("Link this TV", EnglishTexts.get(actionLabel(TvAction.LINK)))
        assertFalse("no PIN set, none asked", vm.needsPin(TvAction.LINK))

        assertTrue("a link closes the panel", vm.onAction(TvAction.LINK))
        assertEquals(listOf("a"), link.started)
        assertNull(vm.menu.value)
    }

    @Test
    fun linkGreyedForOldTv() {
        val cast = FakeCast()
        val link = FakeLink()
        cast.peers.value = listOf(peer("o", "Den", CastStatus.IDLE, sync = 0))
        val vm = TvsViewModel(cast, link = link)
        vm.onOk(vm.ui.value.rows[1])

        val menu = vm.menu.value!!
        assertTrue(TvAction.LINK in menu.actions)
        assertEquals(LinkOffer.OLDER_VERSION, menu.link)
        assertEquals("Update Loophole on that TV to link it", EnglishTexts.get(linkLabel(menu.link)))
        assertFalse(vm.onAction(TvAction.LINK))
        assertEquals(emptyList<String>(), link.started)
        assertEquals("the menu stays open", "Den", vm.menu.value?.name)
    }

    @Test
    fun linkedPeerShowsLinked() {
        val cast = FakeCast()
        val link = FakeLink()
        link.groupTag.value = "0a0b0c0d"
        cast.peers.value = listOf(
            peer("a", "Bedroom", CastStatus.IDLE, sync = 1, grp = "0a0b0c0d"),
            peer("b", "Kitchen", CastStatus.IDLE, sync = 1, grp = "ffffffff"),
        )
        val vm = TvsViewModel(cast, link = link)
        vm.onOk(vm.ui.value.rows[1])
        val menu = vm.menu.value!!
        assertEquals("Bedroom", menu.name)
        assertEquals(LinkOffer.LINKED, menu.link)
        assertEquals("Linked", EnglishTexts.get(linkLabel(menu.link)))
        assertFalse(vm.onAction(TvAction.LINK))
        assertEquals(emptyList<String>(), link.started)

        vm.closeMenu()
        vm.onOk(vm.ui.value.rows[2])
        assertEquals("a TV in another group can be linked", LinkOffer.AVAILABLE, vm.menu.value!!.link)
        assertTrue(vm.onAction(TvAction.LINK))
        assertEquals(listOf("b"), link.started)
    }

    @Test
    fun aTvThatIsNotInAGroupIsNotLinkedToOurs() {
        val cast = FakeCast()
        val link = FakeLink()
        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE, sync = 1, grp = null))
        val vm = TvsViewModel(cast, link = link)
        vm.onOk(vm.ui.value.rows[1])
        assertEquals("neither TV is grouped: not the same group", LinkOffer.AVAILABLE, vm.menu.value!!.link)
    }

    @Test
    fun linkAsksForThePinLikeSendingASetup() {
        val withPin = ParentalSettings(pinHash = "h", pinSalt = "s")
        val locked = TvsViewModel(FakeCast(), parental = kotlinx.coroutines.flow.flowOf(withPin), link = FakeLink())
        assertTrue(locked.needsPin(TvAction.LINK))
        assertTrue(locked.needsPin(TvAction.SEND_TO))
        assertFalse(locked.needsPin(TvAction.COPY_FROM))
        val open = TvsViewModel(FakeCast(), parental = kotlinx.coroutines.flow.flowOf(ParentalSettings()), link = FakeLink())
        assertFalse(open.needsPin(TvAction.LINK))
    }

    @Test
    fun linkingATvWithSync1IsAllowedAtAllFourSites() {
        val cast = FakeCast()
        val link = FakeLink()
        cast.peers.value = listOf(peer("a", "Bedroom", CastStatus.IDLE, sync = CastAnnounce.MIN_LINK_SYNC))
        val vm = TvsViewModel(cast, link = link)
        vm.onOk(vm.ui.value.rows[1])
        assertEquals(LinkOffer.AVAILABLE, vm.menu.value!!.link)
        assertTrue(vm.onAction(TvAction.LINK))
        assertEquals(listOf("a"), link.started)
    }

    @Test
    fun aTvBelowSync1IsStillTurnedAway() {
        val cast = FakeCast()
        cast.peers.value = listOf(peer("o", "Den", CastStatus.IDLE, sync = CastAnnounce.MIN_LINK_SYNC - 1))
        val vm = TvsViewModel(cast, link = FakeLink())
        vm.onOk(vm.ui.value.rows[1])
        assertEquals(LinkOffer.OLDER_VERSION, vm.menu.value!!.link)
    }
}
