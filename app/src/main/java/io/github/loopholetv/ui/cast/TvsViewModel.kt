package io.github.loopholetv.ui.cast

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.R
import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.CastView
import io.github.loopholetv.cast.NoCast
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.link.LinkView
import io.github.loopholetv.link.NoLink
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.setup.NoSetup
import io.github.loopholetv.setup.SetupController
import io.github.loopholetv.setup.SetupView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** One row of the TVs panel. */
sealed interface TvRow {
    /** A stable key for the list. */
    val key: String

    /** This TV, always first; [canStop] while it casts (OK stops the cast). */
    data class ThisTv(val status: CastStatus, val canStop: Boolean) : TvRow {
        override val key: String get() = "this"
    }

    /** Another TV on the home network; [setup] as in [CastPeer.setup] (0: it can't copy setups). */
    data class Peer(val id: String, val name: String, val status: CastStatus, val setup: Int = 0) : TvRow {
        override val key: String get() = "peer:$id"
    }
}

/** The panel: this TV, then the others by name; [emptyText] when no other TV is around. */
data class TvsUi(val rows: List<TvRow>, val emptyText: UiText?)

/** What OK on another TV offers. */
enum class TvAction { JOIN, COPY_FROM, SEND_TO, LINK }

/** What "Link this TV" does for one TV: it is offered, the TV is too old for it, or the two are linked already. */
enum class LinkOffer { AVAILABLE, OLDER_VERSION, LINKED }

@StringRes
fun actionLabel(action: TvAction): Int = when (action) {
    TvAction.JOIN -> R.string.cast_join_action
    TvAction.COPY_FROM -> R.string.cast_copy_setup_action
    TvAction.SEND_TO -> R.string.cast_send_setup_action
    TvAction.LINK -> R.string.link_this_tv_action
}

/** The words of [TvAction.LINK] for one TV: the greyed ones say why it can't be used. */
@StringRes
fun linkLabel(offer: LinkOffer): Int = when (offer) {
    LinkOffer.AVAILABLE -> R.string.link_this_tv_action
    LinkOffer.OLDER_VERSION -> R.string.link_update_other_tv
    LinkOffer.LINKED -> R.string.link_linked_value
}

/**
 * The menu for one TV: [actions] in order, the first focused ([TvAction.JOIN] only while that TV
 * casts). [olderVersion] is set when that TV can't copy setups; the copy actions then do nothing.
 * [link] says what [TvAction.LINK] does for that TV.
 */
data class TvMenu(
    val peerId: String,
    val name: String,
    val actions: List<TvAction>,
    val olderVersion: UiText?,
    val link: LinkOffer = LinkOffer.AVAILABLE,
)

/** [ownTag] is the tag of this TV's group, if it has one. */
internal fun linkOffer(peer: CastPeer, ownTag: String?): LinkOffer = when {
    peer.sync < CastAnnounce.MIN_LINK_SYNC -> LinkOffer.OLDER_VERSION
    ownTag != null && peer.grp == ownTag -> LinkOffer.LINKED
    else -> LinkOffer.AVAILABLE
}

internal fun tvMenu(peer: CastPeer, ownTag: String? = null): TvMenu = TvMenu(
    peerId = peer.id,
    name = peer.name,
    actions = listOfNotNull(
        TvAction.JOIN.takeIf { peer.status == CastStatus.CASTING },
        TvAction.COPY_FROM,
        TvAction.SEND_TO,
        TvAction.LINK,
    ),
    olderVersion = if (peer.setup < CastAnnounce.SETUP_VERSION) SetupController.olderVersion(peer.name) else null,
    link = linkOffer(peer, ownTag),
)

@StringRes
fun statusLabel(status: CastStatus): Int = when (status) {
    CastStatus.CASTING -> R.string.cast_status_casting_value
    CastStatus.WATCHING -> R.string.cast_status_watching_value
    CastStatus.IDLE -> R.string.cast_status_idle_value
}

/** What this TV does: casting, watching (a cast or anything else) or idle. */
internal fun thisTvStatus(state: CastState, playing: Boolean): CastStatus = when (state) {
    is CastState.Casting -> CastStatus.CASTING
    is CastState.Following -> CastStatus.WATCHING
    CastState.Off -> if (playing) CastStatus.WATCHING else CastStatus.IDLE
}

private val byName = compareBy<CastPeer, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id }

internal fun tvsUi(state: CastState, playing: Boolean, peers: List<CastPeer>): TvsUi {
    val self = TvRow.ThisTv(thisTvStatus(state, playing), canStop = state is CastState.Casting)
    val others = peers.sortedWith(byName).map { TvRow.Peer(it.id, it.name, it.status, it.setup) }
    return TvsUi(listOf(self) + others, emptyText = if (others.isEmpty()) UiText.Res(R.string.cast_no_tvs) else null)
}

/**
 * The TVs panel: this TV and the other TVs on the home network with what each does. OK on
 * another TV opens its [menu]: join its cast, copy its setup here, or send this TV's setup to it.
 * OK on this TV while it casts stops the cast. [playing] is whether anything plays here (this TV
 * shows as watching then).
 */
class TvsViewModel(
    private val cast: CastView = NoCast,
    playing: Flow<Boolean> = flowOf(false),
    private val setup: SetupView = NoSetup,
    /** The PIN: with one, sending a setup asks for it. */
    parental: Flow<ParentalSettings> = flowOf(ParentalSettings()),
    private val link: LinkView = NoLink,
    /** Whether the profile in use is a Kids profile: another TV's menu offers only joining its cast. */
    private val isKids: StateFlow<Boolean> = MutableStateFlow(false),
) : ViewModel() {
    // Null until the settings are read: asking then is harmless (nothing to unlock without a PIN).
    private val guard = parental.stateIn<ParentalSettings?>(viewModelScope, SharingStarted.Eagerly, null)

    val ui: StateFlow<TvsUi> = combine(cast.state, playing.distinctUntilChanged(), cast.peers, ::tvsUi)
        .stateIn(viewModelScope, SharingStarted.Eagerly, tvsUi(cast.state.value, false, cast.peers.value))

    private val menuFor = MutableStateFlow<String?>(null)

    /** The open menu, kept up to date with what that TV does; null when closed or the TV left. */
    val menu: StateFlow<TvMenu?> = combine(menuFor, cast.peers, link.groupTag, isKids, ::currentMenu)
        .stateIn(viewModelScope, SharingStarted.Eagerly, currentMenu(menuFor.value, cast.peers.value, link.groupTag.value, isKids.value))

    // Copying, sending and linking could replace the PIN and the locks: a Kids profile is offered none of them.
    private fun currentMenu(id: String?, peers: List<CastPeer>, ownTag: String?, kids: Boolean): TvMenu? =
        id?.let { peers.firstOrNull { p -> p.id == it } }?.let { tvMenu(it, ownTag) }
            ?.let { if (kids) it.copy(actions = it.actions.filter { a -> a == TvAction.JOIN }) else it }

    /** OK on [row]; true when the panel should close. Another TV's row opens its [menu]. */
    fun onOk(row: TvRow): Boolean = when (row) {
        is TvRow.ThisTv -> {
            if (cast.state.value is CastState.Casting) cast.stopCasting()
            false
        }
        is TvRow.Peer -> {
            menuFor.value = row.id
            false
        }
    }

    /**
     * OK on [action] in the open menu; true when the panel should close (a cast was joined or a
     * copy or link started). Decided by what the TV does now, not by the menu, which may be a moment old.
     */
    fun onAction(action: TvAction): Boolean {
        if (isKids.value && action != TvAction.JOIN) return false
        val id = menuFor.value ?: return false
        val peer = cast.peers.value.firstOrNull { it.id == id } ?: return false
        val act = when (action) {
            TvAction.JOIN -> peer.status == CastStatus.CASTING
            TvAction.COPY_FROM, TvAction.SEND_TO -> peer.setup >= CastAnnounce.SETUP_VERSION
            TvAction.LINK -> linkOffer(peer, link.groupTag.value) == LinkOffer.AVAILABLE
        }
        if (!act) return false
        when (action) {
            TvAction.JOIN -> cast.join(id)
            TvAction.COPY_FROM -> setup.copyFrom(id)
            TvAction.SEND_TO -> setup.sendTo(id)
            TvAction.LINK -> link.start(peer)
        }
        menuFor.value = null
        return true
    }

    /**
     * True when [action] must be confirmed with the PIN before [onAction]: sending this TV's setup or linking it with another TV (which gives that TV's phones reach to this one), or joining
     * a cast of something locked, when it has a PIN (whatever the Settings lock says). The PIN screen answers
     * at once while the PIN is entered.
     */
    fun needsPin(action: TvAction): Boolean = when (action) {
        TvAction.SEND_TO, TvAction.LINK -> guard.value?.hasPin ?: true
        TvAction.JOIN -> menuFor.value?.let { id -> cast.peers.value.firstOrNull { it.id == id } }?.locked == true &&
            (guard.value?.hasPin ?: true)
        TvAction.COPY_FROM -> false
    }

    /** Back to the list. */
    fun closeMenu() {
        menuFor.value = null
    }

    companion object {
        val Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as LoopholeApp
                val c = app.container
                return TvsViewModel(
                    cast = c.castController,
                    playing = c.playback.state.map { it is PlaybackState.Buffering || it is PlaybackState.Playing },
                    setup = c.setup,
                    link = c.link,
                    parental = c.settingsStore.settings.map { it.parental },
                    isKids = c.profiles.isKids,
                ) as T
            }
        }
    }
}
