package io.github.loopholetv

import io.github.loopholetv.i18n.LanguageFollower
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.repo.StartupRefresher
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.i18n.wrapForLanguage
import io.github.loopholetv.player.CAST_CHANNEL_ID
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.work.RefreshRunnerProvider
import io.github.loopholetv.work.TmdbSyncProvider
import io.github.loopholetv.work.kickWhenRecordingsEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Swallows uncaught background failures so they can't crash the app. Messages may contain playlist
 * URLs with credentials, so nothing but the exception class name is ever logged (debug builds only).
 */
internal fun backgroundErrorHandler(log: (String) -> Unit = { Log.w("Loophole", it) }) =
    CoroutineExceptionHandler { _, e ->
        if (e !is CancellationException && BuildConfig.DEBUG) log("Background task failed: ${e.javaClass.name}") // not UI text
    }

/** Open only for the test subclass that initialises a test WorkManager under Robolectric. */
open class LoopholeApp : Application(), RefreshRunnerProvider, TmdbSyncProvider {
    val container: AppContainer by lazy { AppContainer(this) }

    /** Process-lifetime scope for background work that must outlive any Activity. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + backgroundErrorHandler())

    override val refreshCoordinator get() = container.refreshCoordinator

    override suspend fun runTmdbSync() = container.tmdbScheduler.runTracked(
        sync = { container.tmdbSync.run() },
        recordingActive = { container.recordingCoordinator.isRecording },
    )

    /** Started from MainActivity once it has confirmed a playlist exists. */
    val startupRefresher: StartupRefresher by lazy {
        StartupRefresher(
            container.refreshCoordinator,
            applicationScope,
            container.vodFill,
        )
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(wrapForLanguage(base))
    }

    override fun onCreate() {
        super.onCreate()
        io.github.loopholetv.record.Notifications.ensureChannels(container.appLocale.context())
        followLanguage()
        io.github.loopholetv.system.registerWakeReceiver(this)
        // Locked channels hide again before anything reads them; MainActivity waits for this.
        container.parentalReady
        // WorkManager is initialised by its default App Startup provider, which runs before onCreate.
        container.refreshScheduler.observe(
            container.settingsStore.settings,
            container.playlistRepository.playlists(),
            applicationScope,
        )
        // Playlist files from a phone that belong to no playlist, and temps of a receive that was cut off.
        applicationScope.launch(Dispatchers.IO) { runCatching { container.sweepUploads() } }
        // A pause buffer a stopped app left behind.
        container.pauseSweep
        // Alarms after this point (and the recovery below) reach the recording coordinator.
        container.alarmDispatch.recordings = container.recordingCoordinator
        container.alarmDispatch.reminders = { id -> container.reminders.onAlarm(id) }
        // Bookings survive a restart: recover what was running, then set the alarms again.
        applicationScope.launch { container.recoverAndRearm() }
        // Film and show details: catch up on anything due since the last run.
        applicationScope.launch { container.kickTmdbIfKey() }
        // A lookup that paused for a recording carries on once the last recording ends.
        kickWhenRecordingsEnd(container.recordingRunner.active, { container.kickTmdbIfKey() }, applicationScope)
        // Watch history: channels played for 10 s or more, wherever playback started.
        container.historyRecorder.start(applicationScope)
        // Favourites and My list entries get their sync marks once this TV is linked.
        container.startSyncMarks(applicationScope)
        // Linked TVs keep each other's favourites and My list in step.
        // Off the main thread: building the service builds the link, peer and sync objects it needs.
        applicationScope.launch(Dispatchers.Default) { container.syncService.start() }
        // Turning off or deleting the playing channel's playlist stops playback.
        stopPlaybackWhenPlaylistGoes(
            state = container.playback.state,
            playlists = container.playlistRepository.playlists(),
            playlistOf = { id -> container.db.channelDao().byId(id)?.playlistId },
            stop = { container.playback.stop() },
            scope = applicationScope,
        )
        // Hiding the playing channel (or its group) anywhere, e.g. in Settings over the guide preview.
        stopPlaybackWhenChannelHidden(
            state = container.playback.state,
            // A relock hides the channel from lists but must not stop what is playing, so locks are ignored here.
            visibleOf = { id -> container.db.channelDao().shownIgnoringLock(id) },
            stop = { container.playback.stop() },
            scope = applicationScope,
        )
    }

    /**
     * Applies the language setting now and whenever it changes ([LanguageFollower]). Open so a test
     * application can leave the process language to the test (a collector on another thread would
     * change it at any moment).
     */
    protected open fun followLanguage() {
        val appLocale = container.appLocale
        LanguageFollower(
            scope = applicationScope,
            appLocale = appLocale,
            language = container.settingsStore.settings.map { it.appearance.language },
            store = ::storeLanguage,
            onApplied = { io.github.loopholetv.record.Notifications.ensureChannels(appLocale.context()) },
        ).start()
    }

    /**
     * Keeps the chosen language as the process default (the framework resets it here before
     * Android 13), and adopts a language chosen on the TV's own app-language page, which reaches
     * the application even when no activity is open.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        container.appLocale.restoreDefault()
        // Under "Follow the TV" a TV language change renames the channels too.
        io.github.loopholetv.record.Notifications.ensureChannels(container.appLocale.context())
        adoptSystemLanguage()
    }

    /** Adopts a language chosen on the TV's own app-language page (Android 13 and later) into the setting. */
    fun adoptSystemLanguage() {
        val chosen = container.appLocale.systemChoice() ?: return
        applicationScope.launch { storeLanguage(chosen) }
    }

    private suspend fun storeLanguage(language: AppLanguage) {
        try {
            container.settingsStore.update { it.copy(appearance = it.appearance.copy(language = language)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Log.w("Loophole", "Could not store the language chosen on the TV")
        }
    }
}

/**
 * Stops playback once the playing channel's playlist is turned off or deleted. The channel's
 * playlist is looked up when it starts playing, so a channel that merely vanished in a refresh
 * doesn't stop here. [stop] runs on the main thread.
 *
 * Never ends on an error (a failing lookup counts as unknown; anything else restarts the watch
 * after [retryDelayMs]); nothing is logged, since messages may carry stream URLs.
 */
internal fun stopPlaybackWhenPlaylistGoes(
    state: Flow<PlaybackState>,
    playlists: Flow<List<PlaylistEntity>>,
    playlistOf: suspend (channelId: Long) -> Long?,
    stop: () -> Unit,
    scope: CoroutineScope,
    main: CoroutineDispatcher = Dispatchers.Main,
    retryDelayMs: Long = 1_000,
): Job {
    val playing: Flow<Long?> = state.map { it.channelId() }.distinctUntilChanged()
        .map { id -> id?.let { lookUp(playlistOf, it) } }
    return combine(playing, playlists.map { list -> list.filter { it.enabled }.mapTo(HashSet()) { it.id } }) { pid, on ->
        pid != null && pid !in on
    }
        .distinctUntilChanged()
        .onEach { gone -> if (gone) withContext(main) { stop() } }
        .retryWhen { cause, _ ->
            if (cause is CancellationException) return@retryWhen false
            delay(retryDelayMs)
            true
        }
        .launchIn(scope)
}

/**
 * Stops playback once the playing channel turns hidden (itself, its group, or its playlist
 * turned off), e.g. from the Settings panel while the guide preview plays underneath. A row that
 * vanishes (null, e.g. mid-refresh) does not count. Never ends on an error: the watch restarts after
 * [retryDelayMs], logging nothing. [stop] runs on [main], and only while the hidden channel is
 * still the one playing ([currentId]): hiding the channel in the full-screen player zaps to the
 * next one, and a late signal for the old id must not stop the new stream.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun stopPlaybackWhenChannelHidden(
    state: StateFlow<PlaybackState>,
    visibleOf: (channelId: Long) -> Flow<Boolean?>,
    stop: () -> Unit,
    scope: CoroutineScope,
    main: CoroutineDispatcher = Dispatchers.Main,
    retryDelayMs: Long = 1_000,
    currentId: () -> Long? = { state.value.channelId() },
): Job = state.map { it.channelId() }.distinctUntilChanged()
    .flatMapLatest { id ->
        if (id == null) flowOf(null) else visibleOf(id).distinctUntilChanged().map { visible -> id.takeIf { visible == false } }
    }
    .distinctUntilChanged()
    .onEach { hiddenId -> if (hiddenId != null) withContext(main) { if (currentId() == hiddenId) stop() } }
    .retryWhen { cause, _ ->
        if (cause is CancellationException) return@retryWhen false
        delay(retryDelayMs)
        true
    }
    .launchIn(scope)

private suspend fun lookUp(playlistOf: suspend (Long) -> Long?, channelId: Long): Long? = try {
    playlistOf(channelId)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** The playing channel of this TV's own playlists; null for another TV's cast, which has none. */
private fun PlaybackState.channelId(): Long? = when (this) {
    PlaybackState.Idle -> null
    is PlaybackState.Buffering -> channelId
    is PlaybackState.Playing -> channelId
    is PlaybackState.Error -> channelId
}?.takeIf { it != CAST_CHANNEL_ID }
