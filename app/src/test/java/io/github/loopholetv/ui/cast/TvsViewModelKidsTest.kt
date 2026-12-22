package io.github.loopholetv.ui.cast

import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastInvite
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.CastView
import io.github.loopholetv.cast.StopReason
import io.github.loopholetv.i18n.UiText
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The TVs menu of a Kids profile offers casting and nothing that could replace the PIN or the locks. */
@OptIn(ExperimentalCoroutinesApi::class)
class TvsViewModelKidsTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private class Cast : CastView {
        override val state = MutableStateFlow<CastState>(CastState.Off)
        override val peers = MutableStateFlow<List<CastPeer>>(emptyList())
        override val invite = MutableStateFlow<CastInvite?>(null)
        override val messages = MutableSharedFlow<UiText>()
        val joined = mutableListOf<String>()
        override fun startCasting() {}
        override fun stopCasting(reason: StopReason) {}
        override fun join(peerId: String) { joined += peerId }
        override fun leave() {}
        override fun ignoreInvite() {}
    }

    private class Setup : SetupView {
        override val state = MutableStateFlow<SetupState>(SetupState.Idle)
        val calls = mutableListOf<String>()
        override fun sendTo(peerId: String) { calls += "sendTo" }
        override fun copyFrom(peerId: String) { calls += "copyFrom" }
        override fun enterCode(code: String) {}
        override fun cancel() {}
    }

    private class Link : LinkView {
        override val state = MutableStateFlow<LinkState>(LinkState.Idle)
        override val groupTag = MutableStateFlow<String?>(null)
        val started = mutableListOf<String>()
        override fun start(peer: CastPeer) { started += peer.id }
        override fun submitCode(code: String) {}
        override fun showCode() {}
        override fun decline() {}
        override fun cancel() {}
    }

    private val cast = Cast()
    private val setup = Setup()
    private val link = Link()
    private val kids = MutableStateFlow(true)

    init {
        cast.peers.value = listOf(
            CastPeer(
                id = "a", name = "Bedroom", host = "192.168.1.20", port = 8000, status = CastStatus.CASTING, accepts = true,
                castId = "c", token = "t", castStartedAtMs = 1L, lastSeenMs = 0, setup = CastAnnounce.SETUP_VERSION, sync = 1, grp = null,
            ),
        )
    }

    private fun vm() = TvsViewModel(cast, setup = setup, link = link, isKids = kids)

    @Test fun kidsMenuOffersOnlyJoiningACast() {
        val vm = vm()
        vm.onOk(vm.ui.value.rows[1])
        assertEquals(listOf(TvAction.JOIN), vm.menu.value!!.actions)
    }

    @Test fun copySendAndLinkAreRefusedInKidsEvenIfCalled() {
        val vm = vm()
        vm.onOk(vm.ui.value.rows[1])
        assertFalse(vm.onAction(TvAction.COPY_FROM))
        assertFalse(vm.onAction(TvAction.SEND_TO))
        assertFalse(vm.onAction(TvAction.LINK))
        assertEquals(emptyList<String>(), setup.calls)
        assertEquals(emptyList<String>(), link.started)
    }

    @Test fun castingBetweenTvsStillWorksInKids() {
        val vm = vm()
        vm.onOk(vm.ui.value.rows[1])
        assertTrue(vm.onAction(TvAction.JOIN))
        assertEquals(listOf("a"), cast.joined)
    }

    @Test fun outsideKidsTheMenuIsAsItWas() {
        kids.value = false
        val vm = vm()
        vm.onOk(vm.ui.value.rows[1])
        assertEquals(listOf(TvAction.JOIN, TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), vm.menu.value!!.actions)
        assertTrue(vm.onAction(TvAction.COPY_FROM))
        assertEquals(listOf("copyFrom"), setup.calls)
    }
}
