package io.github.loopholetv.ui.nav

import android.os.Bundle
import io.github.loopholetv.R
import io.github.loopholetv.i18n.rememberTexts
import java.net.URLEncoder
import java.time.Instant
import android.widget.Toast
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.first
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.ui.cast.CastFollowScreen
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.record.PromptChoice
import io.github.loopholetv.record.RecordPrompt
import io.github.loopholetv.ui.recordings.HoldsStreamDialog
import io.github.loopholetv.ui.recordings.forKids
import io.github.loopholetv.ui.recordings.RecordWarningCard
import io.github.loopholetv.ui.recordings.ReminderCard
import io.github.loopholetv.ui.cast.CastInviteCard
import io.github.loopholetv.ui.cast.InviteKeys
import io.github.loopholetv.ui.cast.TvsPanel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.player.rememberInPictureInPicture
import io.github.loopholetv.shouldCloseAbovePlayerForPip
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.channelScopeFromArg
import io.github.loopholetv.data.db.toArg
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavOptions
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.navOptions
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import io.github.loopholetv.setup.HoldReasons
import io.github.loopholetv.ui.guide.GuideAt
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.profile.ProfilePickerScreen
import io.github.loopholetv.ui.profile.ProfilePickerViewModel
import io.github.loopholetv.ui.guide.GuideScreen
import io.github.loopholetv.phone.PhoneJob
import io.github.loopholetv.phone.PhoneJobKind
import io.github.loopholetv.phone.PhoneJobPhase
import io.github.loopholetv.ui.phone.PhoneSetupScreen
import io.github.loopholetv.ui.onboarding.AddPlaylistScreen
import io.github.loopholetv.ui.player.KeepScreenOnWhilePlaying
import io.github.loopholetv.ui.player.PlayerScreen
import io.github.loopholetv.ui.vod.VodPlayerScreen
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.data.vod.VodRef
import io.github.loopholetv.ui.search.SearchScreen
import io.github.loopholetv.ui.settings.SettingsPage
import io.github.loopholetv.ui.settings.SettingsLockGate
import io.github.loopholetv.ui.settings.askWhenPinSet
import io.github.loopholetv.ui.settings.rememberSettingsPage
import io.github.loopholetv.ui.settings.SettingsPanel
import io.github.loopholetv.setup.SetupState
import io.github.loopholetv.ui.parental.LocalLockMarks
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.parental.LockMarks
import io.github.loopholetv.ui.parental.lockMarksFlow
import io.github.loopholetv.ui.parental.PinPromptHost
import io.github.loopholetv.ui.parental.PinPrompter
import io.github.loopholetv.ui.parental.PinPurpose
import io.github.loopholetv.ui.link.LinkOverlay
import io.github.loopholetv.ui.setup.SetupOverlay
import io.github.loopholetv.ui.backup.BackupRoute
import io.github.loopholetv.ui.backup.RestoreRoute
import io.github.loopholetv.ui.theme.OverlayTheme
import io.github.loopholetv.ui.theme.Tokens
import io.github.loopholetv.ui.theme.appDialog
import io.github.loopholetv.ui.vod.FilmScreen
import io.github.loopholetv.ui.vod.MoviesScreen
import io.github.loopholetv.ui.multiview.MultiviewRoute
import io.github.loopholetv.ui.multiview.pickerHost
import io.github.loopholetv.ui.recordings.RecordingPlayerScreen
import io.github.loopholetv.ui.recordings.RecordingsScreen
import io.github.loopholetv.ui.vod.ShowScreen
import io.github.loopholetv.ui.vod.VOD_LAST_EPISODE
import io.github.loopholetv.ui.vod.takeLastEpisode
import io.github.loopholetv.ui.vod.SeriesScreen
import io.github.loopholetv.i18n.resolve

object Routes {
    const val ONBOARDING = "onboarding"
    const val GUIDE = "guide"
    /** "Who's watching?": the first screen when two or more profiles exist, or opened from the side menu. */
    const val PROFILE_PICKER = "profile-picker"
    /** The settings panel; `page` is a [io.github.loopholetv.ui.settings.SettingsPage] key to open on. */
    const val SETTINGS = "settings?page={page}"
    const val SEARCH = "search"
    const val MOVIES = "movies"
    const val SERIES = "series"
    const val RECORDINGS = "recordings"
    /** A film's page; the key (which may hold slashes) is URL-encoded in the concrete route. */
    const val FILM = "film/{playlistId}/{key}"
    /** A show's page; the key is encoded like a film's. */
    const val SHOW = "show/{playlistId}/{key}"
    const val PLAYER = "player/{channelId}?scope={scope}&archiveFrom={archiveFrom}"
    /**
     * The Multiview grid, entered from the live player of [ARG_CHANNEL_ID]. A picture shown full screen is a state of
     * this entry, so the back stack never holds a second [PLAYER].
     */
    const val MULTIVIEW = "multiview/{channelId}?scope={scope}"

    /** The full-screen add/edit playlist form opened from Settings; `edit` is a playlist id. */
    const val PLAYLIST_FORM = "playlist-form?edit={edit}"
    /** The other TVs on the home network: a right-side panel like Settings. */
    const val TVS = "tvs"
    /** Full-screen video of another TV's cast. */
    const val CAST_FOLLOW = "cast/follow"
    /** Copying another TV's setup onto this one, from the first-start screen. */
    const val SETUP_COPY_FROM = "setup/copy-from"
    /** "Set up from your phone" opened from the first-start screen. */
    const val SETUP_PHONE = "setup/phone"
    /** "Set up from your phone" opened from Settings, over the panel. */
    const val PHONE_SETUP = "phone-setup"
    const val BACKUP = "backup"
    /** Restoring a backup file onto this TV, over Settings. */
    const val RESTORE = "restore"
    /** Full-screen playback of a film or episode; `start` is where it begins, in ms. */
    const val VOD_PLAYER = "vod/play/{kind}/{playlistId}/{key}?start={start}"

    /** Full-screen playback of a recording; `peer` is the other TV's id (absent: this TV's own), `live` starts at the end. */
    const val RECORDING_PLAYER = "recording/play/{id}?peer={peer}&live={live}"

    const val ARG_CHANNEL_ID = "channelId"
    const val ARG_SCOPE = "scope"
    const val ARG_ARCHIVE_FROM = "archiveFrom"
    const val ARG_EDIT = "edit"
    const val ARG_KIND = "kind"
    const val ARG_PLAYLIST_ID = "playlistId"
    const val ARG_KEY = "key"
    const val ARG_START = "start"
    const val ARG_ID = "id"
    const val ARG_PEER = "peer"
    const val ARG_LIVE = "live"

    val settingsArguments = listOf(
        navArgument(ARG_PAGE) { type = NavType.StringType; nullable = true; defaultValue = null },
    )

    val recordingPlayerArguments = listOf(
        navArgument(ARG_ID) { type = NavType.LongType },
        navArgument(ARG_PEER) { type = NavType.StringType; nullable = true; defaultValue = null },
        navArgument(ARG_LIVE) { type = NavType.BoolType; defaultValue = false },
    )

    const val ARG_PAGE = "page"

    /** Settings on its first page, or on the page with key [page]. */
    fun settings(page: String? = null): String = "settings" + if (page != null) "?page=${encodeKey(page)}" else ""

    /** Concrete route for recording [id], on TV [peerId] when it is not this one. */
    fun recordingPlayer(id: Long, peerId: String? = null, live: Boolean = false): String =
        "recording/play/$id?live=$live" + if (peerId != null) "&peer=${encodeKey(peerId)}" else ""

    val vodPlayerArguments = listOf(
        navArgument(ARG_KIND) { type = NavType.StringType },
        navArgument(ARG_PLAYLIST_ID) { type = NavType.LongType },
        navArgument(ARG_KEY) { type = NavType.StringType },
        navArgument(ARG_START) { type = NavType.LongType; defaultValue = 0L },
    )

    val vodPageArguments = listOf(
        navArgument(ARG_PLAYLIST_ID) { type = NavType.LongType },
        navArgument(ARG_KEY) { type = NavType.StringType },
    )

    fun film(playlistId: Long, key: String): String = "film/$playlistId/${encodeKey(key)}"

    fun show(playlistId: Long, key: String): String = "show/$playlistId/${encodeKey(key)}"

    /** Encodes a route segment or query value (spaces as %20, which navigation decodes back). */
    private fun encodeKey(key: String): String = URLEncoder.encode(key, "UTF-8").replace("+", "%20")

    /** Concrete film player route; the key (which may hold slashes) is URL-encoded. */
    fun vodPlayer(ref: VodRef, startMs: Long): String =
        "vod/play/${ref.kind.name}/${ref.playlistId}/${encodeKey(ref.key)}?start=$startMs"

    /** The player destination's arguments; `archiveFrom` is epoch seconds, [NO_ARCHIVE] for live. */
    val playerArguments = listOf(
        navArgument(ARG_CHANNEL_ID) { type = NavType.LongType },
        navArgument(ARG_SCOPE) { type = NavType.StringType; nullable = true; defaultValue = null },
        navArgument(ARG_ARCHIVE_FROM) { type = NavType.LongType; defaultValue = NO_ARCHIVE },
    )

    val multiviewArguments = listOf(
        navArgument(ARG_CHANNEL_ID) { type = NavType.LongType },
        navArgument(ARG_SCOPE) { type = NavType.StringType; nullable = true; defaultValue = null },
    )

    /** Concrete grid route: the channel it was entered from and that player's scope (omitted for all channels). */
    fun multiview(channelId: Long, scope: ChannelScope): String =
        "multiview/$channelId" + if (scope != ChannelScope.All) "?scope=${encodeKey(scope.toArg())}" else ""

    /** "Add playlist" without [editId]; editing that playlist with it. */
    fun playlistForm(editId: Long? = null): String =
        "playlist-form" + if (editId != null) "?edit=$editId" else ""

    /**
     * Concrete player route; the scope ([toArg]) is URL-encoded and omitted for all channels,
     * and [archiveFrom] (replay from that instant instead of live) is omitted when null.
     */
    fun player(channelId: Long, scope: ChannelScope, archiveFrom: Instant? = null): String {
        val query = buildList {
            if (scope != ChannelScope.All) {
                add("scope=${encodeKey(scope.toArg())}")
            }
            if (archiveFrom != null) add("archiveFrom=${archiveFrom.epochSecond}")
        }
        return "player/$channelId" + if (query.isEmpty()) "" else query.joinToString("&", prefix = "?")
    }
}

/** The film or episode a [Routes.VOD_PLAYER] entry plays; null when its arguments are missing or unknown. */
fun vodRefFromArgs(args: Bundle?): VodRef? {
    val kind = args?.getString(Routes.ARG_KIND)?.let { name -> VodKind.entries.firstOrNull { it.name == name && it != VodKind.RECORDING } } ?: return null
    val key = args.getString(Routes.ARG_KEY) ?: return null
    return VodRef(kind, args.getLong(Routes.ARG_PLAYLIST_ID), key)
}

/** The player's `archiveFrom` argument: [NO_ARCHIVE] (Navigation can't make a Long nullable) means live. */
const val NO_ARCHIVE = -1L

fun archiveFromArg(arg: Long?): Instant? = arg?.takeIf { it >= 0 }?.let(Instant::ofEpochSecond)

/** The form's `edit` argument: [NO_EDIT] (Navigation can't make a Long nullable) means "add". */
const val NO_EDIT = -1L

fun playlistFormEditId(arg: Long?): Long? = arg?.takeIf { it != NO_EDIT }

/** Search opened from the player takes its place, so Back from Search returns to the guide. */
fun searchFromPlayerOptions(): NavOptions = navOptions {
    popUpTo(Routes.PLAYER) { inclusive = true }
    launchSingleTop = true
}

/**
 * Into a recording that holds the channel being asked for: the player that asked is replaced, so Back
 * returns to the screen below it instead of asking again.
 */
fun handoverToRecordingOptions(): NavOptions = navOptions {
    popUpTo(Routes.PLAYER) { inclusive = true }
    launchSingleTop = true
}

/** Into the Multiview grid from the live player, which stays under it; a second quick press adds nothing. */
fun NavController.openMultiview(channelId: Long, scope: ChannelScope) {
    navigate(Routes.multiview(channelId, scope)) { launchSingleTop = true }
}

/**
 * Out of the grid to the live player on [channelId]: the grid and the player under it are replaced by one fresh
 * player entry, whose view model plays the channel (the old one stopped when the grid began and would not tune again).
 */
fun NavController.leaveMultiview(channelId: Long, scope: ChannelScope) {
    navigate(Routes.player(channelId, scope)) {
        popUpTo(Routes.PLAYER) { inclusive = true }
        launchSingleTop = true
    }
}

/**
 * How a channel opened from outside the player (a reminder, a notification, a failed take-over) is shown: over the
 * grid it replaces the grid and the player under it, so there is still one player entry.
 */
fun openChannelOptions(currentRoute: String?): NavOptions = navOptions {
    if (currentRoute == Routes.MULTIVIEW) popUpTo(Routes.PLAYER) { inclusive = true }
    launchSingleTop = true
}

/**
 * Opens [channelId] in the player from outside it (a reminder, a failed take-over): any overlay drawn over the screen is
 * closed first, so over the grid the channel replaces the grid and the player under it, and a player never lands on top
 * of the grid.
 */
fun NavController.openChannelOverEverything(channelId: Long) {
    while (isOverlayRoute(currentDestination?.route) && popBackStack()) Unit
    navigate(Routes.player(channelId, ChannelScope.All), openChannelOptions(currentDestination?.route))
}

/** Destinations drawn over the screen below them: a handover closes them first. */
fun isOverlayRoute(route: String?): Boolean =
    route == Routes.SETTINGS || route == Routes.TVS || route == Routes.PHONE_SETUP || route == Routes.PLAYLIST_FORM ||
        route == Routes.BACKUP || route == Routes.RESTORE

/**
 * The destinations a Kids profile cannot reach: Settings and what opens from it, the TVs panel, every way of adding
 * or copying a setup, and Recordings with their player. One list for every way in.
 */
private val KIDS_BLOCKED_ROUTES = setOf(
    Routes.SETTINGS, Routes.TVS, Routes.PHONE_SETUP, Routes.BACKUP, Routes.RESTORE, Routes.PLAYLIST_FORM,
    Routes.SETUP_COPY_FROM, Routes.SETUP_PHONE, Routes.ONBOARDING, Routes.RECORDINGS, Routes.RECORDING_PLAYER,
)

/** Whether a Kids profile may not be on [route] (a destination's route pattern; null is nothing yet). */
fun kidsBlocked(route: String?): Boolean = route != null && route in KIDS_BLOCKED_ROUTES

/**
 * Closes a screen a Kids profile may not be on: back to the guide, or with no guide underneath (first start) the
 * guide replacing the back stack. Does nothing on any other screen.
 */
fun NavController.leaveKidsBlockedRoute() {
    if (!kidsBlocked(currentDestination?.route)) return
    if (popBackStack(Routes.GUIDE, inclusive = false)) return
    navigate(Routes.GUIDE) { popUpTo(graph.id) { inclusive = true } }
}

/**
 * While [kids] is on, a screen a Kids profile may not be on closes at once, however it was reached, and when Kids
 * starts under it.
 */
@Composable
internal fun KidsRouteGuard(navController: NavController, kids: Boolean) {
    LaunchedEffect(navController, kids) {
        if (!kids) return@LaunchedEffect
        navController.currentBackStackEntryFlow.collect { navController.leaveKidsBlockedRoute() }
    }
}

/** Navigates to [route] unless [kids] is on, where the screens it names are not reachable. */
internal fun NavController.navigateUnlessKids(kids: Boolean, route: String, builder: NavOptionsBuilder.() -> Unit = {}) {
    if (!kids) navigate(route, builder)
}

/**
 * After the profile was changed while the app ran: the guide of the new profile on a back stack with nothing else on
 * it (no player, grid, Movies, Series, Search or film page of the old profile). Only from the profile page.
 */
fun NavController.landOnGuideAfterSwitch() {
    if (currentDestination?.route != Routes.PROFILE_PICKER) return
    navigate(Routes.GUIDE) { popUpTo(graph.id) { inclusive = true } }
}

/**
 * After the profile in use was changed without the profile page (a held removal finished by an import): the same
 * guide-only back stack as after a switch. The profile page does its own landing, so it is left alone.
 */
fun NavController.landOnGuideAfterProfileChange() {
    if (currentDestination == null || currentDestination?.route == Routes.PROFILE_PICKER) return
    navigate(Routes.GUIDE) { popUpTo(graph.id) { inclusive = true } }
}

/** Whether the profile page is open over the running guide (the side menu), not the first screen. */
fun NavController.pickerIsOverGuide(): Boolean = previousBackStackEntry?.destination?.route == Routes.GUIDE

/** The live channel replaces the recording that just finished under the viewer. */
fun recordingToLiveOptions(): NavOptions = navOptions {
    popUpTo(Routes.RECORDING_PLAYER) { inclusive = true }
    launchSingleTop = true
}

/**
 * Into the follow screen: everything above the guide goes first, so a player left underneath
 * can't play a channel over the cast.
 */
fun castFollowOptions(): NavOptions = navOptions {
    popUpTo(Routes.GUIDE) { inclusive = false }
    launchSingleTop = true
}

/** Whether the follow screen opens ([ENTER]) or closes ([LEAVE]) for the cast state. */
enum class FollowNav { NONE, ENTER, LEAVE }

/**
 * Following a cast always shows the follow screen, and the follow screen shows only while
 * following. [currentRoute] null means no destination yet, which never navigates.
 */
fun followNavFor(following: Boolean, currentRoute: String?): FollowNav = when {
    currentRoute == null -> FollowNav.NONE
    following && currentRoute != Routes.CAST_FOLLOW -> FollowNav.ENTER
    !following && currentRoute == Routes.CAST_FOLLOW -> FollowNav.LEAVE
    else -> FollowNav.NONE
}

/** The guide's saved-state key for a showing to open there (a [GuideAt], encoded). */
internal const val GUIDE_OPEN_AT = "guideOpenAt"

/** Back to the guide, which then focuses [at]'s channel and shows its details. */
internal fun NavHostController.openInGuide(at: GuideAt) {
    runCatching { getBackStackEntry(Routes.GUIDE) }.getOrNull()?.savedStateHandle?.set(GUIDE_OPEN_AT, at.encode())
    popBackStack(Routes.GUIDE, inclusive = false)
}

/** From the follow screen back to the guide (or whatever is under it when there is no guide). */
private fun NavHostController.leaveFollow() {
    if (currentDestination?.route != Routes.CAST_FOLLOW) return
    if (!popBackStack(Routes.GUIDE, inclusive = false)) popBackStack()
}

/**
 * Every playlist counts, turned on or off: with all of them off the guide stays and says so,
 * so [hasPlaylist] comes from all playlists, never only the enabled ones.
 */
fun startDestination(hasPlaylist: Boolean, skipped: Boolean, pick: Boolean = false, kids: Boolean = false): String = when {
    // The profile is chosen first; the guide or onboarding follows the choice.
    pick -> Routes.PROFILE_PICKER
    // A Kids profile has no first-start screens: with no playlist it sees the guide's empty state.
    hasPlaylist || skipped || kids -> Routes.GUIDE
    else -> Routes.ONBOARDING
}

/**
 * App-level rule: with no playlist left, only onboarding makes sense, unless setup was [skipped]
 * or a setup copy is [copying] (it replaces the playlists, and returns to the guide itself).
 * [currentRoute] null means no destination yet (the graph is still being set up), which never
 * navigates.
 */
fun shouldGoToOnboarding(
    playlistCount: Int,
    currentRoute: String?,
    skipped: Boolean = false,
    copying: Boolean = false,
    kids: Boolean = false,
): Boolean =
    !skipped && !copying && !kids && playlistCount == 0 && currentRoute != null && currentRoute != Routes.ONBOARDING &&
        currentRoute != Routes.PROFILE_PICKER

/**
 * The first-start screens, where this TV must not join a cast on its own. No destination yet
 * (null) counts too, since the first screen may be one of them.
 */
fun isFirstStartRoute(route: String?): Boolean =
    route == null || route == Routes.ONBOARDING || route == Routes.SETUP_COPY_FROM || route == Routes.SETUP_PHONE

/** What the TV does about a playlist load started from the phone. */
enum class PhoneHandoff { NONE, OPEN_PHONE_SCREEN, GO_TO_GUIDE }

/**
 * On a first-start screen, a playlist the phone is adding shows its progress on the phone screen,
 * and the guide opens once it has loaded. Anywhere else, and for edits and refreshes, the TV stays
 * where it is. [route] null means no destination yet, which never navigates.
 */
fun phoneHandoff(route: String?, job: PhoneJob?): PhoneHandoff {
    if (route == null || job == null || job.kind != PhoneJobKind.ADD || !isFirstStartRoute(route)) return PhoneHandoff.NONE
    return when (job.phase) {
        is PhoneJobPhase.Done -> PhoneHandoff.GO_TO_GUIDE
        is PhoneJobPhase.Failed -> PhoneHandoff.NONE
        is PhoneJobPhase.LoadingChannels, is PhoneJobPhase.LoadingGuide ->
            if (route == Routes.SETUP_PHONE) PhoneHandoff.NONE else PhoneHandoff.OPEN_PHONE_SCREEN
    }
}

/**
 * [phoneHandoff], at most once per job and step: leaving the phone screen while the job loads
 * doesn't send the TV back, and a finished job seen again doesn't move it.
 */
class PhoneHandoffOnce {
    private val done = HashSet<Pair<Long, PhoneHandoff>>()

    fun next(route: String?, job: PhoneJob?): PhoneHandoff {
        val step = phoneHandoff(route, job)
        if (step == PhoneHandoff.NONE || job == null) return PhoneHandoff.NONE
        return if (done.add(job.id to step)) step else PhoneHandoff.NONE
    }
}

/**
 * Where this TV must not join a cast on its own: the first-start screens, and a film or episode
 * playing (a stream from the provider is never shared, and following a cast would cut it off).
 */
fun holdsAutoJoin(route: String?): Boolean =
    isFirstStartRoute(route) || route == Routes.PROFILE_PICKER || route == Routes.VOD_PLAYER ||
        route == Routes.RECORDING_PLAYER || route == Routes.MULTIVIEW

/**
 * Whether a cast invitation may show on [route]: not over the grid, where it could not be answered without leaving
 * it, and not over the profile page, where nothing may start before a profile is chosen.
 */
fun invitesShowOn(route: String?): Boolean = route != Routes.MULTIVIEW && route != Routes.PROFILE_PICKER

/**
 * Holds joining a cast on its own ([hold] true) while [routes] is on a screen [holdsOn] names, or
 * while a setup copy is [copying] on any screen (a following TV would cover the copy's screens).
 */
suspend fun holdAutoJoin(
    routes: kotlinx.coroutines.flow.Flow<String?>,
    copying: kotlinx.coroutines.flow.Flow<Boolean>,
    holdsOn: (String?) -> Boolean = ::isFirstStartRoute,
    hold: (Boolean) -> Unit,
) {
    kotlinx.coroutines.flow.combine(routes.map(holdsOn), copying) { firstStart, copy -> firstStart || copy }
        .distinctUntilChanged()
        .collect(hold)
}

@Composable
fun AppNav(
    navController: NavHostController,
    startDestination: String,
    startPlayback: StartSlot = StartSlot(null),
    confirmExit: Boolean = false,
    /** A channel a reminder asked to open; [onPlayChannelHandled] clears it once taken. */
    playChannel: ChannelRef? = null,
    onPlayChannelHandled: () -> Unit = {},
    /** Where the profile page leads when [startDestination] is that page: the guide, or onboarding with no playlist. */
    afterPick: String = Routes.GUIDE,
) {
    val container = (LocalContext.current.applicationContext as LoopholeApp).container
    val pinPrompter = remember(container) { PinPrompter(container.parentalLock) }
    val lockMarks by remember(container) { lockMarksFlow(container.parentalLock.state, container.db.lockDao()) }
        .collectAsState(LockMarks.NONE)
    val kids by container.profiles.isKids.collectAsState()
    CompositionLocalProvider(LocalPinPrompter provides pinPrompter, LocalLockMarks provides lockMarks, LocalProfileKids provides kids) {
        AppNavContent(navController, startDestination, startPlayback, confirmExit, playChannel, onPlayChannelHandled, afterPick)
    }
}

@Composable
private fun AppNavContent(
    navController: NavHostController,
    startDestination: String,
    startPlayback: StartSlot,
    confirmExit: Boolean,
    playChannel: ChannelRef?,
    onPlayChannelHandled: () -> Unit,
    afterPick: String,
) {
    val container = (LocalContext.current.applicationContext as LoopholeApp).container
    val kids = LocalProfileKids.current
    // Read at the moment of use: a screen opened before the profile changed must not open what Kids may not.
    val kidsNow by rememberUpdatedState(kids)
    KidsRouteGuard(navController, kids)
    LaunchedEffect(navController, container) {
        container.playlistRepository.playlists().map { it.size }.distinctUntilChanged().collect { count ->
            val skipped = runCatching { container.settingsStore.current().onboardingSkipped }.getOrDefault(false)
            val copying = container.setup.state.value !is SetupState.Idle
            if (shouldGoToOnboarding(count, navController.currentDestination?.route, skipped, copying, container.profiles.isKids.value)) {
                container.playback.stop()
                navController.navigate(Routes.ONBOARDING) { popUpTo(navController.graph.id) { inclusive = true } }
            }
        }
    }
    // One holder for the whole app: per-screen holders fight over the single ComposeView flag.
    KeepScreenOnWhilePlaying(container.playback)
    // Only the player enters picture-in-picture; whatever was open above it (Settings over the
    // video) closes so the window shows the video alone.
    val inPip = rememberInPictureInPicture()
    LaunchedEffect(inPip, navController) {
        if (shouldCloseAbovePlayerForPip(inPip, navController.currentDestination?.route)) {
            navController.popBackStack(Routes.PLAYER, inclusive = false)
        }
    }
    // A recording holds the channel being asked for: take the viewer into it, near the live edge.
    // In picture-in-picture it waits, unconsumed, and is taken up when the window is back.
    LaunchedEffect(navController, container, inPip) {
        if (inPip) return@LaunchedEffect
        val coordinator = container.recordingCoordinator
        coordinator.handover.filterNotNull().collect {
            // A stale one (left while away, or its recording already ended) is dropped.
            val h = coordinator.consumeHandover() ?: return@collect
            // A recording does not open in a Kids profile; the handover is dropped.
            if (kidsNow) return@collect
            while (isOverlayRoute(navController.currentDestination?.route) && navController.popBackStack()) Unit
            navController.navigate(Routes.recordingPlayer(h.recordingId, live = true), handoverToRecordingOptions())
        }
    }
    // A reminder's Watch, a notification's tap and a failed take-over all open a channel through the
    // normal player route, where the connection gate applies.
    val openChannel: suspend (ChannelRef) -> Unit = remember(navController, container) {
        { ref ->
            val channel = container.db.channelDao().byKey(ref.playlistId, ref.key)
            if (channel != null) navController.openChannelOverEverything(channel.id)
        }
    }
    // While the profile page is up nothing opens: the request waits there and is taken after the choice.
    val onPicker = remember(navController) { navController.currentBackStackEntryFlow.map { it.destination.route == Routes.PROFILE_PICKER } }
    LaunchedEffect(playChannel) {
        val ref = playChannel ?: return@LaunchedEffect
        onPicker.first { !it }
        onPlayChannelHandled()
        openChannel(ref)
    }
    LaunchedEffect(container) { container.reminders.watch.collect { openChannel(it) } }
    // A profile change that did not come from the profile page leaves nothing of the old profile on the back stack.
    LaunchedEffect(navController, container) {
        container.profiles.changedProfile.collect { navController.landOnGuideAfterProfileChange() }
    }
    // The profile page is a hold of its own, so setup and link requests wait, and a reminder that fires there is kept.
    LaunchedEffect(navController, container) {
        onPicker.distinctUntilChanged().collect { picking ->
            container.holds.set(HoldReasons.Reason.PICKER, picking)
            if (!picking) {
                container.reminders.releaseHeld()
                container.reminders.takePending()?.let { openChannel(it) }
            }
        }
    }
    val toastContext = LocalContext.current
    val currentTexts by rememberUpdatedState(rememberTexts())
    // The recording took the stream and then could not record: say so, and bring the channel back.
    LaunchedEffect(navController, container, inPip) {
        if (inPip) return@LaunchedEffect
        val coordinator = container.recordingCoordinator
        coordinator.takeFailed.filterNotNull().collect {
            val failed = coordinator.consumeTakeFailed() ?: return@collect
            Toast.makeText(toastContext, currentTexts.get(R.string.common_recording_start_failed), Toast.LENGTH_SHORT).show()
            failed.channelId?.let { id -> navController.openChannelOverEverything(id) }
        }
    }
    val cast = container.castController
    // Discovery runs on every screen (copying a setup needs it), but on the first-start screens
    // and during a setup copy this TV doesn't join a cast on its own.
    LaunchedEffect(navController, container) {
        holdAutoJoin(
            navController.currentBackStackEntryFlow.map { it.destination.route },
            container.setup.state.map { it !is SetupState.Idle },
            ::holdsAutoJoin,
        ) { container.autoJoinHold.set(it) }
    }
    // A phone adding a playlist during first start: its progress shows here, then the guide opens.
    LaunchedEffect(navController, container) {
        val once = PhoneHandoffOnce()
        combine(container.phoneJobs.current, navController.currentBackStackEntryFlow.map { it.destination.route }) { job, route ->
            once.next(route, job)
        }.collect { step ->
            when (step) {
                PhoneHandoff.OPEN_PHONE_SCREEN -> navController.navigateUnlessKids(kidsNow, Routes.SETUP_PHONE) { launchSingleTop = true }
                PhoneHandoff.GO_TO_GUIDE -> navController.returnToGuide()
                PhoneHandoff.NONE -> Unit
            }
        }
    }
    // Messages about casts (ended, lost, can't play...), wherever the app is.
    LaunchedEffect(cast, toastContext) {
        cast.messages.collect { Toast.makeText(toastContext, it.resolve(currentTexts), Toast.LENGTH_SHORT).show() }
    }
    // A backup restored from the phone: said wherever the app is, and the first-start screen gives way to the guide.
    LaunchedEffect(navController, container, toastContext) {
        container.backupService.messages.collect {
            Toast.makeText(toastContext, it.resolve(currentTexts), Toast.LENGTH_SHORT).show()
            if (navController.currentDestination?.route == Routes.ONBOARDING) navController.returnToGuide()
        }
    }
    // Following a cast shows the follow screen; when the cast ends the guide comes back, with
    // nothing replaying in its preview.
    LaunchedEffect(navController, cast) {
        combine(
            cast.state.map { it is CastState.Following }.distinctUntilChanged(),
            navController.currentBackStackEntryFlow.map { it.destination.route },
            ::followNavFor,
        ).collect { nav ->
            when (nav) {
                FollowNav.ENTER -> navController.navigate(Routes.CAST_FOLLOW, castFollowOptions())
                FollowNav.LEAVE -> {
                    container.previewHold.hold()
                    navController.leaveFollow()
                }
                FollowNav.NONE -> Unit
            }
        }
    }
    // Not in picture-in-picture, which shows the video alone.
    val onGrid by remember(navController) {
        navController.currentBackStackEntryFlow.map { !invitesShowOn(it.destination.route) }
    }.collectAsStateWithLifecycle(false)
    val invite = cast.invite.collectAsStateWithLifecycle().value?.takeIf { !inPip && !onGrid }
    // While the invitation shows it has the remote; the screen underneath keeps its focus.
    val inviteKeys = remember(cast) {
        InviteKeys(onWatch = { cast.invite.value?.let { cast.join(it.peer.id) } }, onIgnore = cast::ignoreInvite)
    }
    LaunchedEffect(invite?.peer?.castId) { inviteKeys.reset() }
    val inviteShowing by rememberUpdatedState(invite != null)
    val layoutDirection by rememberUpdatedState(LocalLayoutDirection.current)
    // Whether a control on the screens below has focus, for the setup screens' hand-back.
    val screenFocused = remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().onFocusChanged { screenFocused.value = it.hasFocus }.onPreviewKeyEvent { e ->
            val down = e.type == KeyEventType.KeyDown
            if (!down && e.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
            inviteKeys.onKey(e.nativeKeyEvent.keyCode, down, e.nativeKeyEvent.repeatCount, inviteShowing, layoutDirection)
        },
    ) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize().background(Tokens.Background),
        ) {
            composable(Routes.PROFILE_PICKER) {
                // Read at the moment of use: the view model outlives the composition that made it.
                val prompter by rememberUpdatedState(LocalPinPrompter.current)
                val slot by rememberUpdatedState(startPlayback)
                // Opened over the running guide (side menu) rather than as the first screen.
                val switching = remember { navController.pickerIsOverGuide() }
                // Leaving Kids needs the PIN itself, typed on a pad that opens nothing and offers no Forgot PIN.
                val vm: ProfilePickerViewModel = viewModel(
                    factory = ProfilePickerViewModel.factory(
                        startSlot = { slot },
                        leaveKids = { container.kidsBinding.leaveKids { prompter.ask(PinPurpose.LEAVE_KIDS) } },
                        switching = switching,
                    ),
                )
                ProfilePickerScreen(
                    vm = vm,
                    confirmExit = confirmExit,
                    onPicked = {
                        if (switching) {
                            navController.landOnGuideAfterSwitch()
                        } else if (navController.currentDestination?.route == Routes.PROFILE_PICKER) {
                            // A Kids profile has no first-start screens.
                            val next = if (container.profiles.isKids.value) Routes.GUIDE else afterPick
                            navController.navigate(next) { popUpTo(Routes.PROFILE_PICKER) { inclusive = true } }
                        }
                    },
                    // Back returns to where the person was; so does choosing the profile already in use.
                    onBack = if (switching) dropUnlessResumed { navController.popBackStack() } else null,
                    onStayed = { if (navController.currentDestination?.route == Routes.PROFILE_PICKER) navController.popBackStack() },
                )
            }
            composable(Routes.ONBOARDING) {
                val scope = rememberCoroutineScope()
                AddPlaylistScreen(
                    onDone = {
                        navController.navigate(Routes.GUIDE) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                    },
                    onSkip = {
                        scope.launch {
                            // If the flag can't be saved the guide still opens; it just won't be remembered.
                            runCatching { container.settingsStore.update { it.copy(onboardingSkipped = true) } }
                            navController.navigate(Routes.GUIDE) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                        }
                    },
                    onCopyFromAnotherTv = { navController.openCopyFrom() },
                    onSetUpFromPhone = { navController.navigateUnlessKids(kidsNow, Routes.SETUP_PHONE) { launchSingleTop = true } },
                )
            }
            // Done and Back return to the first-start screen; a playlist the phone adds opens the guide.
            composable(Routes.SETUP_PHONE) {
                PhoneSetupScreen(onDone = dropUnlessResumed { navController.popBackStack() })
            }
            // Back returns to where it opened (first start, or the guide with no playlist); the copy
            // itself shows in the setup screens.
            copyFromDestination(cast.peers, container.setup)
            composable(Routes.GUIDE) { guideEntry ->
                // A showing another screen asked to see (a reminder card): taken once.
                val openAt by guideEntry.savedStateHandle.getStateFlow<String?>(GUIDE_OPEN_AT, null).collectAsStateWithLifecycle()
                // Last channel on start: at most once per process start (the slot empties on the
                // first look, wherever the app is); the guide stays underneath for Back.
                LaunchedEffect(startPlayback) {
                    val start = startPlayback.take(navController.currentDestination?.route) ?: return@LaunchedEffect
                    navController.navigate(Routes.player(start.channelId, start.scope)) { launchSingleTop = true }
                }
                // Composed before GuideScreen so the guide's own Back handlers (shifted window, move
                // mode) win while enabled (guide only).
                ConfirmExitBackHandler(enabled = confirmExit)
                GuideScreen(
                    onPlay = { id, scope -> navController.navigate(Routes.player(id, scope)) },
                    onPlayArchive = { id, scope, from -> navController.navigate(Routes.player(id, scope, from)) },
                    onSettings = { navController.navigateUnlessKids(kidsNow, Routes.settings()) },
                    onSearch = { navController.navigate(Routes.SEARCH) { launchSingleTop = true } },
                    onTvs = { navController.navigateUnlessKids(kidsNow, Routes.TVS) { launchSingleTop = true } },
                    onMovies = { navController.navigate(Routes.MOVIES) { launchSingleTop = true } },
                    onSeries = { navController.navigate(Routes.SERIES) { launchSingleTop = true } },
                    onRecordings = { navController.navigateUnlessKids(kidsNow, Routes.RECORDINGS) { launchSingleTop = true } },
                    onSwitchProfile = { navController.navigate(Routes.PROFILE_PICKER) { launchSingleTop = true } },
                    openAt = GuideAt.parse(openAt),
                    onOpenAtHandled = { guideEntry.savedStateHandle[GUIDE_OPEN_AT] = null },
                    onCopyFromAnotherTv = { if (!kidsNow) navController.openCopyFrom() },
                )
            }
            // Only Back does anything here; the cast plays through the shared player.
            composable(Routes.CAST_FOLLOW) {
                CastFollowScreen(onExit = { navController.leaveFollow() })
            }
            // Full screen (not a dialog): the player opened from a result pops back here.
            composable(Routes.SEARCH) { entry ->
                SearchScreen(
                    onPlayChannel = { navController.navigate(Routes.player(it, ChannelScope.All)) },
                    // Only while this entry is resumed: a quick double OK must not push two pages.
                    onOpenFilm = { p, key ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.film(p, key)) { launchSingleTop = true }
                        }
                    },
                    onOpenShow = { p, key ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.show(p, key)) { launchSingleTop = true }
                        }
                    },
                    onBack = dropUnlessResumed { navController.popBackStack() },
                )
            }
            composable(Routes.MOVIES) { entry ->
                MoviesScreen(
                    onOpenFilm = { p, key -> navController.navigate(Routes.film(p, key)) { launchSingleTop = true } },
                    // Only while this entry is resumed: a quick double OK must not push two players.
                    onPlay = { ref, ms ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.vodPlayer(ref, ms))
                        }
                    },
                    onBack = dropUnlessResumed { navController.popBackStack() },
                    onOpenReminder = { t -> navController.openInGuide(GuideAt(t.playlistId, t.channelKey, t.startMs)) },
                )
            }
            composable(Routes.SERIES) { entry ->
                SeriesScreen(
                    onOpenShow = { p, key -> navController.navigate(Routes.show(p, key)) { launchSingleTop = true } },
                    // Only while this entry is resumed: a quick double OK must not push two players.
                    onPlay = { ref, ms ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.vodPlayer(ref, ms))
                        }
                    },
                    onBack = dropUnlessResumed { navController.popBackStack() },
                    onOpenReminder = { t -> navController.openInGuide(GuideAt(t.playlistId, t.channelKey, t.startMs)) },
                )
            }
            composable(Routes.RECORDINGS) { entry ->
                RecordingsScreen(
                    onBack = dropUnlessResumed { navController.popBackStack() },
                    // Only while this entry is resumed: a quick double OK must not push two players.
                    onPlay = { id, live ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.recordingPlayer(id, live = live))
                        }
                    },
                    onPlayRemote = { peerId, id, live ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.recordingPlayer(id, peerId, live))
                        }
                    },
                    onOpenGuide = { at ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) navController.openInGuide(at)
                    },
                    onSetUpStorage = { navController.navigateUnlessKids(kidsNow, Routes.settings(SettingsPage.Recordings.key)) { launchSingleTop = true } },
                )
            }
            composable(Routes.FILM, arguments = Routes.vodPageArguments) { entry ->
                val args = entry.arguments
                FilmScreen(
                    playlistId = args?.getLong(Routes.ARG_PLAYLIST_ID) ?: 0L,
                    key = args?.getString(Routes.ARG_KEY).orEmpty(),
                    // Only while this entry is resumed: a quick double OK must not push two players.
                    onPlay = { ref, ms ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.vodPlayer(ref, ms))
                        }
                    },
                    onBack = dropUnlessResumed { navController.popBackStack() },
                )
            }
            composable(Routes.SHOW, arguments = Routes.vodPageArguments) { entry ->
                val args = entry.arguments
                ShowScreen(
                    playlistId = args?.getLong(Routes.ARG_PLAYLIST_ID) ?: 0L,
                    key = args?.getString(Routes.ARG_KEY).orEmpty(),
                    // Only while this entry is resumed: a quick double OK must not push two players.
                    onPlay = { ref, ms ->
                        if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            navController.navigate(Routes.vodPlayer(ref, ms))
                        }
                    },
                    onBack = dropUnlessResumed { navController.popBackStack() },
                    takeLastEpisodeFromPlayer = { entry.savedStateHandle.takeLastEpisode() },
                )
            }
            composable(Routes.PLAYER, arguments = Routes.playerArguments) { entry ->
                val args = entry.arguments
                val playerScope = channelScopeFromArg(args?.getString(Routes.ARG_SCOPE))
                PlayerScreen(
                    channelId = args?.getLong(Routes.ARG_CHANNEL_ID) ?: 0L,
                    scope = playerScope,
                    archiveFrom = archiveFromArg(args?.getLong(Routes.ARG_ARCHIVE_FROM, NO_ARCHIVE)),
                    // Only while this entry is resumed: a second Back during the exit fade must not
                    // pop the guide too.
                    onExit = dropUnlessResumed { navController.popBackStack() },
                    onSearch = dropUnlessResumed { navController.navigate(Routes.SEARCH, searchFromPlayerOptions()) },
                    // A dialog destination: the video keeps playing underneath.
                    onSettings = dropUnlessResumed { navController.navigateUnlessKids(kidsNow, Routes.settings()) { launchSingleTop = true } },
                    // Only while this entry is the one showing: a second press of the tile must not stack a second grid.
                    onMultiview = { id ->
                        if (navController.currentDestination?.route == Routes.PLAYER) navController.openMultiview(id, playerScope)
                    },
                )
            }
            composable(Routes.MULTIVIEW, arguments = Routes.multiviewArguments) { entry ->
                val args = entry.arguments
                val scope = channelScopeFromArg(args?.getString(Routes.ARG_SCOPE))
                // Leaving acts only while this entry is the one showing: a second Back during the exit must not stack a second player.
                val onGrid = { navController.currentDestination?.route == Routes.MULTIVIEW }
                MultiviewRoute(
                    channelId = args?.getLong(Routes.ARG_CHANNEL_ID) ?: 0L,
                    scope = scope,
                    onLeave = { id -> if (onGrid()) navController.leaveMultiview(id, scope) },
                    onExitToGuide = { if (onGrid()) navController.returnToGuide() },
                    picker = remember(scope, container) { pickerHost(scope, container.multiview.ui) },
                    onSearch = dropUnlessResumed { navController.navigate(Routes.SEARCH, searchFromPlayerOptions()) },
                    onSettings = dropUnlessResumed { navController.navigateUnlessKids(kidsNow, Routes.settings()) { launchSingleTop = true } },
                )
            }
            composable(Routes.VOD_PLAYER, arguments = Routes.vodPlayerArguments) { entry ->
                val ref = vodRefFromArgs(entry.arguments)
                if (ref == null) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                } else {
                    VodPlayerScreen(
                        ref = ref,
                        startMs = entry.arguments?.getLong(Routes.ARG_START) ?: 0L,
                        // Not only while resumed: a film that ends in the picture-in-picture window leaves too.
                        // The screen below learns the episode that played last, to focus it; only the
                        // show page reads it.
                        onExit = { lastEpisode ->
                            if (navController.currentDestination?.route == Routes.VOD_PLAYER) {
                                navController.previousBackStackEntry?.savedStateHandle?.set(VOD_LAST_EPISODE, lastEpisode)
                                navController.popBackStack()
                            }
                        },
                    )
                }
            }
            composable(Routes.RECORDING_PLAYER, arguments = Routes.recordingPlayerArguments) { entry ->
                val args = entry.arguments
                RecordingPlayerScreen(
                    id = args?.getLong(Routes.ARG_ID) ?: 0L,
                    peerId = args?.getString(Routes.ARG_PEER),
                    live = args?.getBoolean(Routes.ARG_LIVE) ?: false,
                    onExit = {
                        if (navController.currentDestination?.route == Routes.RECORDING_PLAYER) navController.popBackStack()
                    },
                    onOpenLive = { channelId ->
                        if (navController.currentDestination?.route == Routes.RECORDING_PLAYER) {
                            navController.navigate(Routes.player(channelId, ChannelScope.All), recordingToLiveOptions())
                        }
                    },
                )
            }
            // A dialog destination keeps the previous screen composed underneath; Back pops it.
            appDialog(
                Routes.SETTINGS,
                arguments = Routes.settingsArguments,
                dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) { entry ->
                val startPage = entry.arguments?.getString(Routes.ARG_PAGE)
                // Held here so the lock checks the page that will show, including one restored after recreation.
                val pageState = rememberSettingsPage(startPage)
                // Under the Settings lock the panel waits for the PIN; Cancel closes Settings again.
                SettingsLockGate(
                    page = pageState.value,
                    onDenied = { if (navController.currentDestination?.route == Routes.SETTINGS) navController.popBackStack() },
                ) {
                    SettingsPanelHost {
                        // The same full-screen form as first start; Done and Back return to Settings.
                        SettingsPanel(
                            onAddPlaylist = { navController.navigate(Routes.playlistForm()) { launchSingleTop = true } },
                            onEditPlaylist = { navController.navigate(Routes.playlistForm(it)) { launchSingleTop = true } },
                            onShowPhoneQr = { navController.navigate(Routes.PHONE_SETUP) { launchSingleTop = true } },
                            onShowTvs = { navController.navigate(Routes.TVS) { launchSingleTop = true } },
                            onBackUp = { navController.navigate(Routes.BACKUP) { launchSingleTop = true } },
                            onRestore = { navController.navigate(Routes.RESTORE) { launchSingleTop = true } },
                            pageState = pageState,
                        )
                    }
                }
            }
            appDialog(
                Routes.TVS,
                dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                SettingsPanelHost {
                    val prompter = LocalPinPrompter.current
                    TvsPanel(
                        onClose = dropUnlessResumed { navController.popBackStack() },
                        askPin = { prompter.ask() },
                    )
                }
            }
            // Over Settings like the playlist form, so Done and Back return to the Phone page.
            appDialog(
                Routes.PHONE_SETUP,
                dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                PhoneSetupScreen(onDone = dropUnlessResumed { navController.popBackStack() })
            }
            // Over Settings like the playlist form, so Done and Back return to General.
            appDialog(
                Routes.BACKUP,
                dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                BackupRoute(onClose = dropUnlessResumed { navController.popBackStack() })
            }
            // Over Settings too; after a restore OK returns to the guide, which shows the new setup.
            appDialog(
                Routes.RESTORE,
                dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                RestoreRoute(
                    onClose = dropUnlessResumed { navController.popBackStack() },
                    onRestored = dropUnlessResumed { navController.returnToGuide() },
                )
            }
            // A full-screen dialog over Settings (not a composable: navigating to one pops every dialog),
            // so Settings stays open underneath, on the page it was on.
            appDialog(
                Routes.PLAYLIST_FORM,
                arguments = listOf(navArgument(Routes.ARG_EDIT) { type = NavType.LongType; defaultValue = NO_EDIT }),
                dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) { entry ->
                val editId = playlistFormEditId(entry.arguments?.getLong(Routes.ARG_EDIT, NO_EDIT))
                Box(Modifier.fillMaxSize().background(Tokens.Background)) {
                    val prompter = LocalPinPrompter.current
                    val lock = container.parentalLock
                    AddPlaylistScreen(
                        editId = editId,
                        onDone = dropUnlessResumed { navController.popBackStack() },
                        onBack = dropUnlessResumed { navController.popBackStack() },
                        // A new address or login for a playlist is not changed without the PIN.
                        askBeforeSourceChange = { askWhenPinSet(lock::hasPin) { prompter.ask() } },
                    )
                }
            }
        }
        // Over every screen, top-right: another TV started casting while this one plays something.
        invite?.let { offer ->
            CastInviteCard(
                name = offer.peer.name,
                selected = inviteKeys.selected,
                modifier = Modifier.align(Alignment.TopEnd).padding(24.dp),
            )
        }
    }
    // Reminders and recording questions: each is a window of its own that takes the remote (Back is the
    // non-destructive answer), so the screen below keeps its focus and gets it back. Not in picture-in-picture.
    val coordinator = container.recordingCoordinator
    val question = coordinator.prompt.collectAsStateWithLifecycle().value?.takeIf { !inPip }
    val reminder = container.reminders.inApp.collectAsStateWithLifecycle().value?.takeIf { !inPip }
    // A reminder behind a question waits: its time starts when its card is on screen.
    val reminderShowing = if (question == null) reminder?.id else null
    LaunchedEffect(reminderShowing) { reminderShowing?.let(container.reminders::shown) }
    // These cards sit over video, so they keep the dark player colours in every theme.
    OverlayTheme {
        when (question) {
            is RecordPrompt.Warning -> RecordWarningCard(
                question,
                onKeep = { coordinator.answer(question.id, PromptChoice.KEEP_WATCHING.let { if (kids) it.forKids() else it }) },
                onSwitch = { coordinator.answer(question.id, PromptChoice.SWITCH_NOW) },
                // What is booked goes ahead for a Kids profile: the booking is not its to skip.
                canSkip = !kids,
            )
            is RecordPrompt.HoldsStream -> HoldsStreamDialog(
                question,
                onStop = { coordinator.answer(question.id, PromptChoice.STOP_RECORDING.let { if (kids) it.forKids() else it }) },
                onCancel = { coordinator.answer(question.id, PromptChoice.CANCEL) },
                // A running recording is not a Kids profile's to stop: it can only cancel the play.
                canStop = !kids,
            )
            null -> reminder?.let { r ->
                ReminderCard(
                    r,
                    onWatch = { container.reminders.answer(r.id, watch = true) },
                    onDismiss = { container.reminders.answer(r.id, watch = false) },
                )
            }
        }
    }
    // Copying a setup between TVs: a window of its own above every screen, panel and the card.
    SetupOverlay(
        setup = container.setup,
        hidden = inPip,
        onReturnToGuide = { navController.returnToGuide() },
        screenHasFocus = { screenFocused.value },
    )
    // Linking this TV with another: the same kind of window, for the code to show and the code to type.
    LinkOverlay(
        link = container.link,
        selfName = { container.castController.selfAnnounce().name },
        hidden = inPip,
        screenHasFocus = { screenFocused.value },
    )
    // The PIN screen: above every route and panel, and the setup and link screens.
    PinPromptHost(screenHasFocus = { screenFocused.value })
}


/** Right-side panel (about 35% width, SurfaceRaised) over a dimmed backdrop. Back is handled by the dialog. */
@Composable
fun SettingsPanelHost(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))) {
        Spacer(Modifier.weight(0.65f).fillMaxHeight())
        Box(
            Modifier.weight(0.35f).fillMaxHeight().background(Tokens.SurfaceRaised),
            contentAlignment = Alignment.TopStart,
        ) { content() }
    }
}
