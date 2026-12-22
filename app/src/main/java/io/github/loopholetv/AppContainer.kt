package io.github.loopholetv

import android.content.Context
import io.github.loopholetv.record.idsBookedOn
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.work.WorkManager
import io.github.loopholetv.data.db.ALL_MIGRATIONS
import io.github.loopholetv.data.db.LOCK_STATE_SEED
import io.github.loopholetv.data.db.PROFILES_SEED
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.db.isChannelLocked
import io.github.loopholetv.data.db.isChannelLockedNow
import io.github.loopholetv.data.repo.EpgRepository
import io.github.loopholetv.data.repo.epgStoreOptions
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.data.repo.HistoryRepository
import io.github.loopholetv.data.repo.PlaylistRepository
import io.github.loopholetv.data.repo.ScopedChannels
import io.github.loopholetv.data.repo.RefreshCoordinator
import io.github.loopholetv.data.repo.VodFill
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.data.vod.VodLibraryRepository
import io.github.loopholetv.data.vod.VodProgressRepository
import io.github.loopholetv.data.vod.VodRepository
import io.github.loopholetv.i18n.AppLocale
import io.github.loopholetv.i18n.LanguageMirror
import io.github.loopholetv.i18n.PlatformAppLocales
import io.github.loopholetv.data.repo.sweepToPlaylists
import io.github.loopholetv.phone.checkStaged
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import io.github.loopholetv.data.xtream.XtreamClient
import io.github.loopholetv.player.HistoryRecorder
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackManager
import io.github.loopholetv.sync.lockSignature
import io.github.loopholetv.work.RefreshScheduler
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency graph; one per process, created by [LoopholeApp]. */
class AppContainer(context: Context) {
    private companion object {
        /** How long the marks reconcile waits before its second try. */
        const val MARK_RETRY_MS = 30_000L
    }

    private val appContext = context.applicationContext

    val db: AppDatabase by lazy {
        Room.databaseBuilder(appContext, AppDatabase::class.java, "loophole.db")
            // AUTOMATIC falls back to TRUNCATE on low-RAM devices (Fire TV sticks), where a long
            // playlist refresh transaction would then block every read; WAL keeps readers going.
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(LOCK_STATE_SEED)
            .addCallback(PROFILES_SEED)
            .build()
    }

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    val xtream: XtreamClient by lazy { XtreamClient(http) }

    val playlistRepository: PlaylistRepository by lazy {
        PlaylistRepository(
            db, http, xtream,
            overlay = channelOverlay,
            local = localM3u,
            stalker = stalkerClient,
            sessions = stalkerSessions,
            downloadUa = downloadUserAgent,
            stops = refreshStops,
            onAdded = { afterPlaylistChange() },
            marks = syncMarks,
            uploads = playlistUploads,
        )
    }

    /** Playlist files sent from a phone, in a folder of the app's own private files. */
    val playlistUploads: io.github.loopholetv.data.repo.PlaylistUploads by lazy {
        io.github.loopholetv.data.repo.PlaylistUploads(java.io.File(appContext.filesDir, "playlist-uploads"))
    }

    /**
     * Removes uploaded files that belong to no playlist, and temps left by a receive that was cut
     * off. [keepTemps] leaves the one being received now alone.
     */
    suspend fun sweepUploads(keepTemps: Boolean = false) = playlistUploads.sweepToPlaylists(db, keepTemps)

    /**
     * Deletes what a pause buffer left behind when the app stopped without closing it, on this TV and on
     * the chosen drive. Nothing is built or kept: with Pause live TV off this only looks for a leftover folder.
     */
    suspend fun sweepPauseBuffers() {
        val s = settingsStore.current()
        io.github.loopholetv.record.storage.LocalDirStorage.internal(appContext)?.let {
            io.github.loopholetv.pause.DiskTsBuffer.sweep(it, io.github.loopholetv.pause.PAUSE_FOLDER)
        }
        if (s.recordStorage == io.github.loopholetv.record.storage.StorageKind.USB) {
            storageFactory.current(s)?.let {
                io.github.loopholetv.pause.DiskTsBuffer.sweep(it, io.github.loopholetv.pause.PAUSE_FOLDER)
            }
        }
    }

    /** Lets a copied setup stop the playlist and guide updates in flight. */
    private val refreshStops = io.github.loopholetv.data.repo.RefreshStops()

    val epgRepository: EpgRepository by lazy {
        EpgRepository(
            db, http, xtream,
            options = { epgStoreOptions(settingsStore.current()) { db.channelDao().maxCatchupDays() } },
            userAgentFor = downloadUserAgent,
            portalEpg = { p, emit ->
                io.github.loopholetv.data.repo.readPortalGuide(p, db.maintenanceDao(), stalkerClient, stalkerSessions, emit)
            },
            stops = refreshStops,
            onCommitted = { scheduleRepository.rematchSeries(it) },
        )
    }

    /** Reminders, recordings and series rules. Notifying the scheduler and deleting files are wired by later parts. */
    val scheduleRepository: io.github.loopholetv.record.ScheduleRepository by lazy {
        io.github.loopholetv.record.ScheduleRepository(
            db, settings = { settingsStore.current() }, clock = java.time.Instant::now,
            onChanged = { recordAlarms.rearm() },
            deleteFile = { if (!recordingRunner.deleteFileOf(it)) throw java.io.IOException("Storage not available") }, // not UI text
            freeBytes = { storageFactory.current(settingsStore.current())?.freeBytes() },
        )
    }

    /** Booking, stopping and extending from the player and the guide; a recording is found by the channel it was booked on. */
    val scheduleActions: io.github.loopholetv.ui.guide.ScheduleActions by lazy {
        io.github.loopholetv.ui.guide.RepositorySchedule(
            scheduleRepository, db.recordDao(),
            onNow = { channel, at -> shiftedProgrammes.nowAndNext(channel, at).firstOrNull { it.start <= at } },
            runningOn = { channel -> recordingRunner.active.value.idsBookedOn(channel.id) },
            stop = recordingRunner::stop,
            rearm = recordAlarms::rearm,
        )
    }

    /** Provider connections for recordings: a pool of its own, and a read timeout that bounds how far a quiet stream overruns its deadline. */
    private val recordHttp: OkHttpClient by lazy {
        http.newBuilder().connectionPool(okhttp3.ConnectionPool()).readTimeout(30, TimeUnit.SECONDS).build()
    }

    private val recordScope: kotlinx.coroutines.CoroutineScope by lazy {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    }

    /** Runs, finishes, recovers and retries recordings. */
    val recordingRunner: io.github.loopholetv.record.RecordingRunner by lazy {
        io.github.loopholetv.record.RecordingRunner(
            db, storageFactory, { settingsStore.current() }, directResolver,
            io.github.loopholetv.record.Recorder(recordHttp),
            channelFor = { playlistId, key -> db.channelDao().byKey(playlistId, key) },
            service = recordingServiceControl, clock = java.time.Instant::now,
            zone = java.time.ZoneId.systemDefault(), scope = recordScope,
        )
    }

    /** Starts and stops the recording service as recordings begin and end. */
    val recordingServiceControl: io.github.loopholetv.record.RecordingServiceControl by lazy {
        io.github.loopholetv.record.RecordingService.control(appContext)
    }

    /** What this TV streams from each provider right now: the player, the guide preview, a cast and the recordings. */
    val streamUses: io.github.loopholetv.record.StreamUses by lazy {
        io.github.loopholetv.record.StreamUses(
            playback,
            cast = lateCast,
            runner = recordingRunner,
            hostOfChannel = { id -> db.channelDao().byId(id)?.let { providerHostOf(it.playlistId) } },
            hostOfVod = { ref -> if (ref.kind == io.github.loopholetv.data.vod.VodKind.RECORDING) null else providerHostOf(ref.playlistId) },
            tiles = { multiviewIfBuilt()?.uses().orEmpty() },
        )
    }

    private val multiviewLazy = lazy {
        val tileHttp = io.github.loopholetv.multiview.TileHttp.newClient(http)
        val decoders = io.github.loopholetv.multiview.DecoderBudget(io.github.loopholetv.multiview.readDecoderEnv(appContext))
        io.github.loopholetv.multiview.MultiviewController(
            scope = mainScope,
            claims = io.github.loopholetv.multiview.CoordinatorClaims(recordingCoordinator),
            resolver = directResolver,
            tileFactory = io.github.loopholetv.multiview.ExoTilePlayerFactory(
                appContext, tileHttp, engineParts.colourPolicy,
                audioDelayMs = { settingsSnapshot.current.playback.audioDelayMs },
            ) { io.github.loopholetv.multiview.tileByteTarget(Runtime.getRuntime().maxMemory(), decoders.cap) },
            decoderBudget = decoders,
            playback = playback,
            channelOf = { id -> db.channelDao().byId(id) },
            hostOf = { channel -> providerHostOf(channel.playlistId) },
            evictPlayerIdle = {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    http.connectionPool.evictAll()
                    castUpstreamHttp.connectionPool.evictAll()
                }
            },
            evictTileIdle = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { tileHttp.connectionPool.evictAll() } },
            recordings = io.github.loopholetv.multiview.RoomRecordingTileSource(db.recordDao(), recordingsRoute),
            softwareDecoderExists = { mime -> io.github.loopholetv.multiview.softwareDecoderExists(mime) },
            locks = io.github.loopholetv.multiview.PinTileLocks(parentalLock, db.lockDao()),
        ).also { grid -> mainScope.launch { grid.playing.collect { tilesPlayingFlow.value = it } } }
    }

    private val tilesPlayingFlow = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** Whether any Multiview picture plays; false while the grid is not built. The screen is kept on while it is true. */
    val tilesPlaying: kotlinx.coroutines.flow.StateFlow<Boolean> = tilesPlayingFlow

    /** The grid of live pictures; built only when Multiview is chosen. */
    val multiview: io.github.loopholetv.multiview.MultiviewController by multiviewLazy

    /** The grid, or null while Multiview has never been chosen: nothing is built to ask. */
    fun multiviewIfBuilt(): io.github.loopholetv.multiview.MultiviewController? =
        if (multiviewLazy.isInitialized()) multiviewLazy.value else null

    /** [castController], read at call time: it is built on first use, on the main thread. */
    private val lateCast = object : io.github.loopholetv.cast.CastControls {
        override val state get() = castController.state
        override fun startCasting() = castController.startCasting()
        override fun stopCasting(reason: io.github.loopholetv.cast.StopReason) = castController.stopCasting(reason)
    }

    private suspend fun providerHostOf(playlistId: Long): String? =
        db.playlistDao().byId(playlistId)?.let { io.github.loopholetv.record.providerHost(it) }

    /**
     * Lets recordings take a stream only within each provider's limit; alarms, recovery and retries start
     * recordings through it, and every user play asks it first. Built at app start (see [LoopholeApp]).
     */
    val recordingCoordinator: io.github.loopholetv.record.RecordingCoordinator by lazy {
        io.github.loopholetv.record.RecordingCoordinator(
            recordingRunner, db, streamUses, playback, previewHold, lateCast,
            // Only idle connections: the player's (and the relay's) released stream, never one in use.
            evictIdle = {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    http.connectionPool.evictAll()
                    castUpstreamHttp.connectionPool.evictAll()
                }
            },
            clock = java.time.Instant::now,
            // The player, the preview hold and the cast are used on the main thread.
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate + backgroundErrorHandler(),
            ),
            rearm = { recordAlarms.rearm() },
            service = recordingServiceControl,
            startLock = io.github.loopholetv.record.PowerStartWakeLock(appContext),
            isUnlocked = { parentalLock.isUnlocked },
            noPin = { parentalLock.state.value is io.github.loopholetv.data.parental.LockState.NoPin },
            // Asked only once Multiview has been chosen: nothing is built to answer it.
            multiview = io.github.loopholetv.multiview.ControllerHooks { multiviewIfBuilt() },
        ).also { c -> recordingRunner.runGate = { id, fromArchive -> c.startBudgeted(id, fromArchive) } }
    }

    /** Where alarms go; the recording coordinator and the reminder notifier register themselves here. */
    val alarmDispatch = io.github.loopholetv.record.AlarmDispatch()

    /** Whether Loophole is on screen (started, and not in a picture-in-picture window): set by the activity. */
    @Volatile var uiForeground = false

    /** Whether the activity is started: true in a picture-in-picture window too. Set by the activity. */
    @Volatile var activityStarted = false

    private val reminderOverlay by lazy {
        io.github.loopholetv.record.ReminderOverlay(
            appContext,
            onAnswer = { id, watch -> reminders.answer(id, watch) },
            textScale = { settingsSnapshot.current.appearance.textSize.factor },
            localized = { appLocale.context(it) },
        )
    }

    /**
     * Why other TVs' setup and link requests are refused and nothing may start: a picture-in-picture window, the
     * "who is watching" page, a Kids profile. The Kids reason is on until the profile in use is known (it is cleared
     * when [kidsBinding] starts), so nothing is taken before that.
     */
    val holds: io.github.loopholetv.setup.HoldReasons = io.github.loopholetv.setup.HoldReasons(
        setOf(io.github.loopholetv.setup.HoldReasons.Reason.KIDS),
    )

    /** Shows a booked reminder in Loophole, over another app or as a notification, when its alarm fires. */
    val reminders: io.github.loopholetv.record.Reminders by lazy {
        io.github.loopholetv.record.Reminders(
            db, settings = { settingsStore.current() },
            foreground = { uiForeground },
            canOverlay = { io.github.loopholetv.record.canDrawOverlays(appContext) },
            overlay = reminderOverlay,
            notify = io.github.loopholetv.record.ReminderNotification(
                appContext, texts = { appLocale.texts() }, localized = { appLocale.context() },
            ),
            clock = java.time.Instant::now,
            // The surfaces draw on the main thread.
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate + backgroundErrorHandler(),
            ),
            launch = { ref ->
                appContext.startActivity(io.github.loopholetv.record.playChannelIntent(appContext, ref))
            },
            lockedNow = { ref ->
                with(db.lockDao()) { isChannelLockedNow(parentalLock.isUnlocked, ref.playlistId, ref.key) }
            },
            // Nothing opens before a profile is chosen.
            canPlay = { !holds.has(io.github.loopholetv.setup.HoldReasons.Reason.PICKER) },
        )
    }

    val recordAlarms: io.github.loopholetv.record.RecordAlarms by lazy {
        io.github.loopholetv.record.RecordAlarms(
            appContext, db, settings = { settingsStore.current() }, clock = java.time.Instant::now,
        )
    }

    private val recoverAndRearm by lazy {
        io.github.loopholetv.record.RecoverAndRearm(alarmDispatch, { recordAlarms.rearm() })
    }

    /** At app start, boot and clock changes: let the recorder pick up what was running, then set every alarm again. */
    suspend fun recoverAndRearm() = recoverAndRearm.run()

    /** The only DataStore instance for the "settings" file (settings and update-check state). */
    private val settingsDataStore by lazy {
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { appContext.preferencesDataStoreFile("settings") }
    }

    val settingsStore: SettingsStore by lazy { SettingsStore(settingsDataStore) }

    /** The app's language outside the screen: process default, system per-app language, localized contexts. */
    val appLocale: AppLocale by lazy { AppLocale(appContext, LanguageMirror(appContext), PlatformAppLocales(appContext)) }

    val storageFactory: io.github.loopholetv.record.storage.StorageFactory by lazy {
        io.github.loopholetv.record.storage.StorageFactory(
            appContext,
            smb = { s ->
                if (s.smbHost.isBlank() || s.smbShare.isBlank()) {
                    io.github.loopholetv.record.storage.UnavailableStorage(
                        "smb:", io.github.loopholetv.i18n.UiText.Res(R.string.record_smb_value), io.github.loopholetv.record.storage.STORAGE_NOT_SET_UP_MESSAGE,
                    )
                } else {
                    io.github.loopholetv.record.storage.SmbStorage(s.smbHost, s.smbShare, s.smbFolder, s.smbUser, s.smbPassword, s.smbDomain)
                }
            },
            nfs = { s ->
                if (s.nfsHost.isBlank() || s.nfsExport.isBlank()) {
                    io.github.loopholetv.record.storage.UnavailableStorage(
                        "nfs:", io.github.loopholetv.i18n.UiText.Res(R.string.record_nfs_value), io.github.loopholetv.record.storage.STORAGE_NOT_SET_UP_MESSAGE,
                    )
                } else {
                    io.github.loopholetv.record.storage.NfsStorage(s.nfsHost, s.nfsExport, s.nfsFolder)
                }
            },
        )
    }

    /** Release check, download and install of app updates; lives for the process. */
    val updater: io.github.loopholetv.update.Updater by lazy {
        val ua = io.github.loopholetv.data.net.UserAgents.default(BuildConfig.VERSION_NAME)
        // Release builds fetch only https GitHub URLs; debug builds also allow a local test server.
        val policy = if (BuildConfig.DEBUG) {
            io.github.loopholetv.update.UpdateUrlPolicy.ANY_HTTP
        } else {
            io.github.loopholetv.update.UpdateUrlPolicy.GITHUB_ONLY
        }
        val updateHttp = io.github.loopholetv.update.updateHttpClient(http, policy)
        val client = io.github.loopholetv.update.ReleaseClient(
            updateHttp, { io.github.loopholetv.update.releaseUrl(appContext) }, ua, policy,
        )
        io.github.loopholetv.update.Updater(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
            checker = io.github.loopholetv.update.UpdateChecker(
                client::latest, io.github.loopholetv.update.UpdatePrefs(settingsDataStore, policy), BuildConfig.VERSION_NAME,
            ),
            downloader = io.github.loopholetv.update.UpdateDownloader(
                updateHttp, java.io.File(appContext.cacheDir, "updates"), ua, policy,
                freeSpace = { io.github.loopholetv.update.freeBytesFor(appContext, it) },
            ),
            platform = io.github.loopholetv.update.AndroidInstallPlatform(appContext),
            enabled = { settingsStore.current().checkForUpdates },
            gate = startGate::await,
        )
    }

    /** Holds back the first playback while the start-up splash shows. */
    val startGate = io.github.loopholetv.ui.splash.StartGate()

    /** Resolves streams straight from the provider, never through the casting relay. */
    private val directResolver: io.github.loopholetv.player.StreamResolver by lazy {
        io.github.loopholetv.player.PlaylistStreamResolver(
            db.playlistDao()::byId, { settingsSnapshot.await() },
            io.github.loopholetv.data.net.UserAgents.default(BuildConfig.VERSION_NAME), stalkerSessions, stalkerClient,
            xtream = xtream,
            storeArchiveInfo = db.playlistDao()::setArchiveInfo,
            storeMaxConnections = db.playlistDao()::setAccountMaxConnections,
            storeAccountInfo = db.playlistDao()::setAccountInfo,
        )
    }

    /** Stream addresses for the player: through this TV's relay while it casts, else straight. */
    internal val playbackResolver: io.github.loopholetv.player.StreamResolver by lazy {
        io.github.loopholetv.cast.CastingResolver(
            directResolver, castHost,
            // The host's own lock flags, whether or not this TV is unlocked: it is the receiver's state that counts.
            isLocked = { ch -> io.github.loopholetv.data.db.failClosed { db.lockDao().isChannelLocked(ch.playlistId, ch.key) } },
        )
    }

    /** The one player for the app lifetime (never released). */
    val playback: Playback by lazy {
        // Start collecting settings now, not at the first play.
        val settings = settingsSnapshot
        PlaybackManager(
            appContext, http,
            exoPlayer = io.github.loopholetv.player.engine.buildEnginePlayer(appContext, engineParts),
            resolver = playbackResolver,
            engine = engineParts,
            // A read error ends the live updates and keeps what is applied; it never resets to defaults.
            settings = settingsStore.settings.map { it.playback }.catch { },
            awaitSettings = { settings.await().playback },
            channelPrefs = { channelPlayback.get(io.github.loopholetv.data.db.ChannelRef(it.playlistId, it.key)) },
            observeChannelPrefs = { channelPlayback.observe(io.github.loopholetv.data.db.ChannelRef(it.playlistId, it.key)) },
            // The relay's provider connections are released with the player's own.
            evictConnections = {
                http.connectionPool.evictAll()
                castUpstreamHttp.connectionPool.evictAll()
            },
            resources = { appLocale.context().resources },
            // Built only once a channel is kept for pausing; with Pause live TV off none of this is touched.
            pauseHub = { liveHub },
            isCasting = { castHost.active.value != null },
            sweepPauseBuffers = ::sweepPauseBuffers,
        )
    }

    /** Says that a mark was written here, so the sync service sends it on. */
    private val syncStamps = io.github.loopholetv.sync.StampSignal()

    /** Issues the stamps of marks and profile changes; always above every stamp held in either table. */
    private val syncClock: io.github.loopholetv.sync.SyncClock by lazy {
        io.github.loopholetv.sync.SyncClock(
            nodeId = { castSelfIdLoaded.orEmpty() },
            wallMs = System::currentTimeMillis,
            highestSeen = db::highestStamp,
        )
    }

    /** Says that a profile was changed here, so the sync service sends it on. */
    private val profilesSignal = io.github.loopholetv.data.profile.ProfilesSignal()

    /** The profiles of this TV: add, rename, recolour, Kids, delete. */
    val profileRepository: io.github.loopholetv.data.profile.ProfileRepository by lazy {
        io.github.loopholetv.data.profile.ProfileRepository(
            db, syncClock, parentalLock::hasPin, profilesSignal, java.security.SecureRandom(),
            ready = { castSelfId.await() },
            originalLabel = { appLocale.texts().get(R.string.profile_main_name) },
        )
    }

    /** Merges profiles of the same name and clears what deleted or merged profiles held. */
    val profileMerger: io.github.loopholetv.data.profile.ProfileMerger by lazy {
        io.github.loopholetv.data.profile.ProfileMerger(db, profileRepository, active = ::currentProfile)
    }

    /** The profile in use, whether it is a Kids profile, and whether Kids was left without the PIN. */
    val profiles: io.github.loopholetv.data.profile.ProfileSession by lazy {
        io.github.loopholetv.data.profile.ProfileSession(
            profileRepository, settingsStore, parentalLock::hasPin, parentalScope,
            applyDeferred = { profileMerger.run(it) },
        )
    }

    /** The profile in use right now; a screen takes it once when it opens, a long-lived writer reads it per write. */
    fun currentProfile(): io.github.loopholetv.data.profile.ProfileId = profiles.activeId.value

    /** Changes the profile while the app runs: closes playback exactly as leaving the player does, relocks, then sets it. */
    val profileSwitcher: io.github.loopholetv.ui.profile.ProfileSwitcher by lazy {
        io.github.loopholetv.ui.profile.ProfileSwitcher(
            stopPlayback = { playback.stop() },
            endBuffer = { playback.endBuffer() },
            releaseMultiview = { multiviewIfBuilt()?.releaseAllAndForget() },
            relock = { parentalLock.relock() },
            current = ::currentProfile,
            setProfile = { profiles.switchTo(it) },
        )
    }

    /**
     * Writes the sync mark that goes with each favourite and My list change, linked or not; a write made before
     * this TV's id is known waits for it.
     */
    val syncMarks: io.github.loopholetv.sync.MarkWriter by lazy {
        io.github.loopholetv.sync.MarkWriter(
            db,
            syncClock,
            ready = { castSelfId.await() },
            onStamp = syncStamps::fire,
        )
    }

    /**
     * Brings the marks in line with the favourites and My list at start and each time this TV joins a group. A
     * failure is logged by code only and tried once more after a short wait; the next start tries again.
     */
    fun startSyncMarks(scope: kotlinx.coroutines.CoroutineScope) {
        scope.launch {
            reconcileMarks()
            linkGroupStore.group.map { it != null }.distinctUntilChanged().collect { inGroup ->
                if (inGroup) reconcileMarks()
            }
        }
    }

    private suspend fun reconcileMarks() {
        repeat(2) { attempt ->
            try {
                syncMarks.backfill()
                return
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("SyncMarks", "Reconciling marks failed, attempt ${attempt + 1}") // not UI text
            }
            if (attempt == 0) kotlinx.coroutines.delay(MARK_RETRY_MS)
        }
    }

    val favourites: FavouritesRepository by lazy { FavouritesRepository(db, marks = syncMarks) }

    val history: HistoryRepository by lazy { HistoryRepository(db) }

    val vodProgress: VodProgressRepository by lazy { VodProgressRepository(db.vodProgressDao()) { java.time.Instant.now() } }

    val vod: VodRepository by lazy { VodRepository(db) { java.time.Instant.now() } }

    /** Xtream show episodes, fetched when a show page or the next episode needs them. */
    val xtreamEpisodes: io.github.loopholetv.data.repo.XtreamEpisodes by lazy {
        io.github.loopholetv.data.repo.XtreamEpisodes(db, xtream, userAgent = downloadUserAgent, clock = java.time.Instant::now)
    }

    val xtreamFilmDetails: io.github.loopholetv.data.repo.XtreamFilmDetails by lazy {
        io.github.loopholetv.data.repo.XtreamFilmDetails(db, xtream, userAgent = downloadUserAgent, clock = java.time.Instant::now)
    }

    val vodLibrary: VodLibraryRepository by lazy { VodLibraryRepository(db, vod, syncMarks) { java.time.Instant.now() } }

    /**
     * Applies marks from other TVs to the favourites and My list, silently. Marks that match nothing wait and
     * are retried after every playlist update and new playlist ([afterPlaylistChange]).
     */
    val markApplier: io.github.loopholetv.sync.MarkApplier by lazy {
        io.github.loopholetv.sync.MarkApplier(
            db, io.github.loopholetv.sync.MarkResolver(), favourites, vodLibrary,
            profiles = io.github.loopholetv.sync.DbProfileResolver(db.profileDao()),
        )
    }

    /** Waiting marks may match now that a playlist was added, updated or turned on. A failure is logged by code only. */
    private suspend fun retryWaitingMarks() {
        try {
            markApplier.retryUnresolved()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("SyncMarks", "Retrying waiting marks failed: ${e.javaClass.simpleName}") // not UI text
        }
    }

    /** A playlist was added or updated: waiting marks are retried, and the TMDB work may have more to do. */
    private suspend fun afterPlaylistChange() {
        retryWaitingMarks()
        kickTmdbIfKey()
    }

    val scopedChannels: ScopedChannels by lazy { ScopedChannels(db.channelDao(), db.favouriteDao()) }

    /** Background/startup updates through the shared repositories (same Mutexes as Settings). */
    val refreshCoordinator: RefreshCoordinator by lazy {
        RefreshCoordinator(
            playlistRepository, epgRepository, settingsStore,
            onPlaylistRefreshed = { afterPlaylistChange() },
        )
    }

    /** The user's TMDB key from Settings: saving checks it, and a refused key is not sent again until it changes. */
    val tmdbKeyService: io.github.loopholetv.data.tmdb.TmdbKeyService by lazy {
        io.github.loopholetv.data.tmdb.TmdbKeyService(settingsStore, tmdbClient, tmdbScheduler)
    }

    /** The TMDB key to send, or null when none is set (or TMDB refused it). */
    private suspend fun tmdbKey(): String? = tmdbKeyService.key()

    /** Called when TMDB refuses the key. */
    private suspend fun tmdbKeyRejected() = tmdbKeyService.markBadKey()

    suspend fun hasTmdbKey(): Boolean = tmdbKeyService.hasKey()

    /** Starts a details lookup when a key is set; without one nothing is scheduled. */
    suspend fun kickTmdbIfKey() = io.github.loopholetv.work.kickIfKey({ hasTmdbKey() }) { tmdbScheduler.kick() }

    /**
     * TMDB requests get a connection pool of their own, so they never share or evict a provider connection.
     * No logging interceptor: a V3 key travels in the URL. A whole request gives up after 10 s, so one
     * stalled answer can't hold up the lookups.
     */
    private val tmdbHttp: OkHttpClient by lazy {
        http.newBuilder().connectionPool(okhttp3.ConnectionPool()).callTimeout(10, TimeUnit.SECONDS).build()
    }

    val tmdbClient: io.github.loopholetv.data.tmdb.TmdbClient by lazy {
        io.github.loopholetv.data.tmdb.TmdbClient(tmdbHttp, key = { tmdbKey() })
    }

    /** Background film and show details lookup; run by [io.github.loopholetv.work.TmdbWorker]. */
    val tmdbSync: io.github.loopholetv.data.tmdb.TmdbSync by lazy {
        io.github.loopholetv.data.tmdb.TmdbSync(
            db = db,
            client = tmdbClient,
            matcher = io.github.loopholetv.data.tmdb.TmdbMatcher(tmdbClient),
            keyPresent = { hasTmdbKey() },
            recordingActive = { recordingCoordinator.isRecording },
            language = { io.github.loopholetv.data.tmdb.tmdbLanguage(appLocale.locale()) },
            clock = java.time.Instant::now,
            onBadKey = { tmdbKeyRejected() },
        )
    }

    val tmdbScheduler: io.github.loopholetv.work.TmdbScheduler by lazy {
        io.github.loopholetv.work.TmdbScheduler(WorkManager.getInstance(appContext))
    }

    /** The one-off film and show fill after the update, and its catch-up when a skipped playlist is turned on. */
    val vodFill: VodFill by lazy { VodFill(playlistRepository, refreshCoordinator, settingsStore) }

    /** WorkManager comes from its default App Startup initializer. */
    val refreshScheduler: RefreshScheduler by lazy { RefreshScheduler(WorkManager.getInstance(appContext)) }

    /** Adds channels watched for 10 s to History; started once at app level. */
    val historyRecorder: HistoryRecorder by lazy {
        // A viewing is recorded for the profile in use when it began, even if the write lands after a switch.
        HistoryRecorder(playback.state, db.channelDao()::byId, record = { watcher, channel -> history.record(watcher, channel) }, profile = ::currentProfile)
    }

    /** Writes channel/group/playlist edits into the channel table's derived columns. */
    val channelOverlay: io.github.loopholetv.data.repo.ChannelOverlay by lazy { io.github.loopholetv.data.repo.ChannelOverlay(db) }

    /** The user's channel, group and playlist edits (each one transaction). */
    val channelEdits: io.github.loopholetv.data.repo.ChannelEdits by lazy { io.github.loopholetv.data.repo.ChannelEdits(db, channelOverlay, onEnabled = { retryWaitingMarks() }) }

    private val parentalScope: kotlinx.coroutines.CoroutineScope by lazy {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    }

    /** The PIN and the unlock period. */
    val parentalLock: io.github.loopholetv.data.parental.ParentalLock by lazy {
        io.github.loopholetv.data.parental.ParentalLock(
            settingsStore, channelEdits, channelOverlay, parentalScope, System::currentTimeMillis,
        )
    }

    /**
     * Completes once locked channels are hidden again after the previous run. Started by
     * [LoopholeApp] at process start; the first screen waits for it before reading channels.
     */
    val parentalReady: kotlinx.coroutines.Deferred<Unit> by lazy { parentalScope.async {
        parentalLock.startLocked()
        profiles.load()
        // The lock knows about Kids before this completes, so nothing reads it first.
        kidsBinding.start()
    } }

    /** Keeps the lock's Kids flags and the Kids hold on other TVs' requests in step with the profile in use. */
    val kidsBinding: io.github.loopholetv.data.profile.KidsBinding by lazy {
        io.github.loopholetv.data.profile.KidsBinding(profiles, parentalLock, holds, parentalScope)
    }

    /** Local M3U files; last-good copies in filesDir/sources/<playlistId>.m3u. */
    internal val localM3u: io.github.loopholetv.data.repo.LocalM3uOpener by lazy { io.github.loopholetv.data.repo.LocalM3uOpener(appContext.contentResolver, java.io.File(appContext.filesDir, "sources")) }

    /** Programme reads with each channel's guide time shift applied (guide, info bar, search). */
    val shiftedProgrammes: io.github.loopholetv.data.repo.ShiftedProgrammes by lazy {
        io.github.loopholetv.data.repo.ShiftedProgrammes(db.programmeDao())
    }

    /** MAC portal API client; portal calls always use the MAG user agent. */
    val stalkerClient: io.github.loopholetv.data.stalker.StalkerClient by lazy { io.github.loopholetv.data.stalker.StalkerClient(http) }

    /** One portal session per playlist; the token is saved only from session acquisition. */
    val stalkerSessions: io.github.loopholetv.data.stalker.StalkerSessions by lazy {
        io.github.loopholetv.data.stalker.StalkerSessions(stalkerClient, db.playlistDao()::byId) { id, e, t ->
            db.playlistDao().setPortalSession(id, e, t)
        }
    }

    /** The latest settings without suspending (play-time resolution); container-owned, lives for the process. */
    val settingsSnapshot: io.github.loopholetv.data.settings.SettingsSnapshot by lazy {
        io.github.loopholetv.data.settings.SettingsSnapshot(
            settingsStore.settings,
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
        )
    }

    /** User agent for downloads (M3U, Xtream, EPG): playlist > general > Loophole/<version>; null while adding. */
    val downloadUserAgent: suspend (io.github.loopholetv.data.db.PlaylistEntity?) -> String = { p ->
        io.github.loopholetv.data.net.UserAgents.forDownload(
            p?.userAgent,
            settingsStore.current().userAgent,
            io.github.loopholetv.data.net.UserAgents.default(BuildConfig.VERSION_NAME),
        )
    }

    /** Per-channel playback overrides (decoders, external player, aspect), read at play time. */
    val channelPlayback: io.github.loopholetv.data.repo.ChannelPlayback by lazy {
        io.github.loopholetv.data.repo.ChannelPlayback(db.channelPrefsDao())
    }

    /** Whether the full-screen player is showing, for the picture-in-picture decision on leaving. */
    val pipGate: io.github.loopholetv.player.PipGate by lazy { io.github.loopholetv.player.PipGate() }

    /** Whether this device supports picture-in-picture; fixed for the process. */
    val pipSupported: Boolean by lazy { io.github.loopholetv.player.pipSupported(appContext) }

    /** Main-thread scope for work that must touch the player. */
    val mainScope: kotlinx.coroutines.CoroutineScope by lazy {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    }

    /** Stops playback after a chosen duration; ticks and expiry run on the main thread. */
    val sleepTimer: io.github.loopholetv.player.SleepTimer by lazy {
        io.github.loopholetv.player.SleepTimer(
            mainScope,
            onExpire = io.github.loopholetv.multiview.sleepExpiry(playback) { multiviewIfBuilt() },
        )
    }

    /** Lets the guide keep its current preview after the player closes. */
    val previewHold: io.github.loopholetv.player.PreviewHold by lazy { io.github.loopholetv.player.PreviewHold() }

    /** This device's app heap in MB; buffers and caches are sized to it. */
    private val memoryClass: Int by lazy {
        (appContext.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass
    }

    /** The player's switchable engine parts; the large buffer is capped on devices with a small heap. */
    val engineParts: io.github.loopholetv.player.engine.EngineParts by lazy {
        io.github.loopholetv.player.engine.EngineParts(
            loadControl = io.github.loopholetv.player.engine.SwitchableLoadControl(
                io.github.loopholetv.data.settings.BufferPreset.NORMAL, memoryClass,
            ),
        )
    }

    // --- Casting between TVs -------------------------------------------------------------------
    // Built on first use; MainActivity starts and stops it with the app's visibility.

    /** Service discovery for casting; tests replace it before first use, so no real one starts. */
    internal var castNsd: () -> io.github.loopholetv.cast.NsdPort = { io.github.loopholetv.cast.AndroidNsd(appContext) }

    /** The beacon's UDP port; tests set 0 (a free port, no beacons sent) before first use. */
    internal var castBeaconPort: Int = io.github.loopholetv.cast.CastDiscovery.DEFAULT_BEACON_PORT

    /**
     * Relay jobs, the local server, discovery and setup copies; lives for the process. A failure
     * that escapes is swallowed, logging its class name only.
     */
    private val castScope: kotlinx.coroutines.CoroutineScope by lazy {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default + backgroundErrorHandler(),
        )
    }

    /** Holds joining a cast on its own while the first-start screens show; released by the navigation. Main thread. */
    internal val autoJoinHold: io.github.loopholetv.cast.AutoJoinHold by lazy {
        io.github.loopholetv.cast.AutoJoinHold { castController.recheckAutoJoin() }
    }

    /** This TV's casting id once loaded; null until then. */
    @Volatile private var castSelfIdLoaded: String? = null

    /** This TV's casting id: made once and stored, loaded off the main thread on first use. */
    private val castSelfId = io.github.loopholetv.util.RetryingValue {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            settingsStore.castSelfId().also { castSelfIdLoaded = it }
        }
    }

    /**
     * The relay's client for provider requests, with a pool of its own so the relay can drop its
     * idle provider connections without touching anything else; the player evicts it with [http]'s.
     */
    private val castUpstreamHttp: OkHttpClient by lazy {
        http.newBuilder().connectionPool(okhttp3.ConnectionPool()).build()
    }

    /** For other TVs' event streams only: a silent casting TV counts as lost after 8 s. */
    private val castHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    val castServer: io.github.loopholetv.cast.net.LocalHttpServer by lazy {
        io.github.loopholetv.cast.net.LocalHttpServer(castScope).also { linkHost.register(it) }
    }

    /** The only DataStore instance for the "link_group" file: the group of linked TVs this TV belongs to. */
    private val linkGroupDataStore by lazy {
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { appContext.preferencesDataStoreFile("link_group") }
    }

    /** Which linked-TV group this TV belongs to, if any; loaded at start. */
    val linkGroupStore: io.github.loopholetv.link.LinkGroupStore by lazy {
        io.github.loopholetv.link.EnteringGroupStore(
            io.github.loopholetv.link.DataStoreLinkGroupStore(linkGroupDataStore),
            // Linking removes nothing: the marks are made ready before this TV's group changes.
            beforeEntering = { syncMarks.enterGroup() },
            onFailure = { android.util.Log.w("SyncMarks", "Preparing marks for a group failed") }, // not UI text
        ).also { store ->
            castScope.launch {
                try {
                    store.load()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
        }
    }

    /** The tag of this TV's link group for announces; null while it belongs to none. */
    private val linkGroupTag: kotlinx.coroutines.flow.StateFlow<String?> by lazy {
        linkGroupStore.group.map { g -> g?.let { io.github.loopholetv.link.groupTag(it.id) } }
            .stateIn(castScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    private val linkAuth: io.github.loopholetv.link.LinkAuth by lazy {
        io.github.loopholetv.link.LinkAuth(
            group = { linkGroupStore.group.value },
            clockMs = System::currentTimeMillis,
            // Only set once [castSelfId] has been awaited: the cast controller forces it when it starts,
            // and the link routes are only served while the cast server runs, so they get 503 until then.
            selfId = { castSelfIdLoaded },
            ready = { linkGroupStore.loaded.value },
        )
    }

    /** Signed, sealed requests from other linked TVs, served on [castServer]. */
    val linkHost: io.github.loopholetv.link.LinkHost by lazy {
        io.github.loopholetv.link.LinkHost(linkAuth).also { syncExchange.install(it) }
    }

    /** Whether favourites and My list are kept in step with linked TVs; false until settings load, so nothing moves early. */
    private val syncEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> by lazy {
        settingsStore.settings.map { it.syncEnabled }.catch { emit(false) }
            .stateIn(castScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    }

    /** This TV's answers to the sync messages of other linked TVs, and what it sends. */
    private val syncExchange: io.github.loopholetv.sync.SyncExchange by lazy {
        io.github.loopholetv.sync.SyncExchange(
            marks = db.syncMarkDao(),
            applier = markApplier,
            filter = io.github.loopholetv.sync.SyncLockFilter(db.lockDao(), io.github.loopholetv.sync.MarkResolver()),
            index = { io.github.loopholetv.sync.ResolutionIndex.load(db) },
            enabled = { syncEnabled.value },
            profiles = profileRepository,
            activeProfile = ::currentProfile,
            afterProfiles = { profileMerger.run(it) },
        )
    }

    /** Keeps favourites and My list in step with the other TVs of this TV's group. Call [io.github.loopholetv.sync.SyncService.start] once. */
    val syncService: io.github.loopholetv.sync.SyncService by lazy {
        io.github.loopholetv.sync.SyncService(
            scope = castScope,
            marks = db.syncMarkDao(),
            applier = markApplier,
            exchange = syncExchange,
            caller = io.github.loopholetv.sync.LinkSyncCaller(linkClient),
            peers = peerTable.peers,
            group = linkGroupStore.group,
            enabled = syncEnabled,
            stamps = syncStamps,
            locks = db.lockDao().lockSignature(),
            profilesSignal = profilesSignal,
            highestStamp = db::highestStamp,
        )
    }

    /** Signed, sealed requests to other linked TVs. */
    val linkClient: io.github.loopholetv.link.LinkClient by lazy {
        io.github.loopholetv.link.LinkClient(castHttp, group = { linkGroupStore.group.value })
    }

    /** The "allow joining" setting, kept current for requests from other TVs; false until settings load or if they fail. */
    private val castAllowJoin: kotlinx.coroutines.flow.StateFlow<Boolean> by lazy {
        settingsStore.settings.map { it.castAllowJoin }.catch { emit(false) }
            .stateIn(castScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    }

    /** This TV's recordings for its own player and for other TVs, on [castServer]. */
    val recordingsRoute: io.github.loopholetv.record.RecordingsRoute by lazy {
        io.github.loopholetv.record.RecordingsRoute(
            recordings = { db.recordDao().observeRecordings().first() },
            recording = { id -> db.recordDao().recording(id) },
            storageFor = { row -> row.storageId?.let { storageFactory.byId(it, settingsStore.current()) } },
            port = { castServer.port },
            allowShare = { castAllowJoin.value },
            channelLocked = { r ->
                io.github.loopholetv.data.db.failClosed { db.lockDao().isChannelLocked(r.playlistId, r.channelKey) }
            },
        ).also { it.install(castServer) }
    }

    val recordingsClient: io.github.loopholetv.record.RecordingsClient by lazy {
        io.github.loopholetv.record.RecordingsClient(castHttp)
    }

    val peerTable: io.github.loopholetv.cast.PeerTable by lazy {
        io.github.loopholetv.cast.PeerTable({ castSelfIdLoaded }, android.os.SystemClock::elapsedRealtime)
    }

    /** The start-up sweep; a buffered channel opens only after it, so it can never delete a live buffer. */
    val pauseSweep: kotlinx.coroutines.Job by lazy {
        castScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { sweepPauseBuffers() } }
    }

    /** Its own connection pool: the buffered channel's one provider request, closed before the next is made. */
    private val pauseUpstreamHttp: OkHttpClient by lazy {
        http.newBuilder().connectionPool(okhttp3.ConnectionPool()).build()
    }

    /** Loopback only; the player reads the live buffer from it. Built when Pause live TV first opens a channel. */
    private val pauseBufferServer: io.github.loopholetv.pause.BufferServer by lazy {
        io.github.loopholetv.pause.BufferServer(io.github.loopholetv.cast.net.LocalHttpServer(castScope, maxPerRemote = 4))
    }

    /** The one provider read behind a buffered channel; nothing of it exists until Pause live TV opens a channel. */
    val liveHub: io.github.loopholetv.pause.LiveHub by lazy {
        io.github.loopholetv.pause.LiveHub(
            client = pauseUpstreamHttp,
            scope = castScope,
            server = pauseBufferServer,
            target = {
                val s = settingsStore.current()
                // The TV's own storage unless the drive was chosen for recordings too; never a network folder.
                io.github.loopholetv.pause.choosePauseTarget(
                    s.playback.pauseWhere, s.recordStorage,
                    usb = { storageFactory.current(s) },
                    tv = { io.github.loopholetv.record.storage.LocalDirStorage.internal(appContext) },
                )
            },
            minutes = { settingsSnapshot.current.playback.pauseMinutes.minutes },
            beforeFirstOpen = { pauseSweep.join() },
            clockMs = android.os.SystemClock::elapsedRealtime,
        )
    }

    val castHost: io.github.loopholetv.cast.CastHost by lazy {
        io.github.loopholetv.cast.CastHost(
            castScope, castServer, castUpstreamHttp, android.os.SystemClock::elapsedRealtime,
            // Called on the main thread, where the player may be read.
            positionMs = {
                val archive = playback.mode.value as? io.github.loopholetv.player.catchup.PlayMode.Archive
                if (archive?.seekable == true) playback.positionMs() else null
            },
            hlsCacheBytes = io.github.loopholetv.cast.relay.hlsCacheBytes(memoryClass),
        )
    }

    val castDiscovery: io.github.loopholetv.cast.CastDiscovery by lazy {
        io.github.loopholetv.cast.CastDiscovery.forDevice(
            appContext, castScope, peerTable, android.os.SystemClock::elapsedRealtime,
            nsd = castNsd(), beaconPort = castBeaconPort,
        )
    }

    val castClient: io.github.loopholetv.cast.CastClient by lazy { io.github.loopholetv.cast.CastClient(castHttp) }

    /** Casting and following on this TV; call it on the main thread. */
    val castController: io.github.loopholetv.cast.CastController by lazy {
        io.github.loopholetv.cast.CastController(
            scope = mainScope,
            selfId = { castSelfId.await() },
            playback = playback,
            host = castHost,
            discovery = castDiscovery,
            table = peerTable,
            client = castClient,
            server = castServer,
            // The home network for other TVs, and loopback for this TV's own player.
            binds = {
                listOfNotNull(io.github.loopholetv.cast.net.lanAddress(appContext), java.net.InetAddress.getByName("127.0.0.1"))
            },
            settings = settingsStore.settings.catch { },
            tvName = { io.github.loopholetv.data.settings.defaultTvName(appContext) },
            clock = System::currentTimeMillis,
            canAutoJoin = { autoJoinHold.allows() },
            // The controller can start before the start-up relock has finished.
            playingLocked = {
                val id = when (val st = playback.state.value) {
                    is io.github.loopholetv.player.PlaybackState.Buffering -> st.channelId
                    is io.github.loopholetv.player.PlaybackState.Playing -> st.channelId
                    is io.github.loopholetv.player.PlaybackState.Error -> st.channelId
                    io.github.loopholetv.player.PlaybackState.Idle -> null
                }
                val ch = id?.let { db.channelDao().byId(it) }
                ch != null && io.github.loopholetv.data.db.failClosed { db.lockDao().isChannelLocked(ch.playlistId, ch.key) }
            },
            lockedNow = {
                parentalReady.await()
                parentalLock.hasPin() && !parentalLock.isUnlocked
            },
            holdWifi = io.github.loopholetv.cast.castWifiHold(appContext),
            watchNetwork = io.github.loopholetv.cast.defaultNetworkChanges(appContext),
            recToken = recordingsRoute.announced(castScope, db.recordDao().observeRecordings()),
            groupTag = linkGroupTag,
        )
    }
    // --- End of casting between TVs ------------------------------------------------------------

    // --- The phone page --------------------------------------------------------------------------

    /** Pairs phones with this TV through the code on its screen. */
    val phonePairing: io.github.loopholetv.phone.PhonePairing by lazy {
        io.github.loopholetv.phone.PhonePairing(settingsStore, System::currentTimeMillis)
    }

    /**
     * The phone page, on a server of its own (the casting server keeps its own), up only while
     * Loophole is on screen. API routes may be added with [io.github.loopholetv.phone.PhoneServer.api]
     * at any time.
     */
    val phoneServer: io.github.loopholetv.phone.PhoneServer by lazy {
        io.github.loopholetv.phone.PhoneServer(
            scope = castScope,
            server = io.github.loopholetv.cast.net.LocalHttpServer(castScope, maxPerRemote = 4),
            pairing = phonePairing,
            store = settingsStore,
            lanAddress = { io.github.loopholetv.cast.net.lanAddress(appContext) },
            watchNetwork = io.github.loopholetv.cast.defaultNetworkChanges(appContext),
            asset = { name ->
                try {
                    appContext.assets.open(name)
                } catch (_: java.io.IOException) {
                    null
                }
            },
            tvName = { tvName() },
            parental = io.github.loopholetv.phone.PhoneParental(
                ready = { parentalReady.await() },
                settings = { settingsStore.current().parental },
                matches = { parentalLock.matches(it) },
                // No phone can open locked things while a Kids profile is in use.
                allowUnlock = { !parentalLock.kids },
                // The TV's own Forgot PIN: the PIN and every lock go, and the Kids binding clears the exit flag.
                forgot = { parentalLock.removeAll() },
            ),
        ).also {
            playlistApi.register(it)
            channelsApi.register(it)
            tmdbApi.register(it)
            backupApi.register(it)
            phoneForward.install(it, linkHost)
            tvsApi.register(it)
            recordingsApi.register(it)
        }
    }

    /** The phone page's list of linked TVs, and linking another from the phone. */
    private val tvsApi: io.github.loopholetv.phone.TvsApi by lazy {
        io.github.loopholetv.phone.TvsApi(
            selfId = { castSelfId.await() },
            selfName = { tvName() },
            peers = { peerTable.peers.value },
            group = { linkGroupStore.group.value },
            link = linkController,
        )
    }

    /** Sends the phone page's requests for another linked TV to it, and answers the other TVs' ones. */
    private val phoneForward: io.github.loopholetv.link.PhoneForward by lazy {
        // Uploads take longer than the casting client's read timeout allows.
        val client = io.github.loopholetv.link.LinkClient(
            castHttp.newBuilder()
                .readTimeout(5, TimeUnit.MINUTES)
                .writeTimeout(5, TimeUnit.MINUTES)
                .build(),
            group = { linkGroupStore.group.value },
        )
        io.github.loopholetv.link.PhoneForward(
            peers = { peerTable.peers.value },
            group = { linkGroupStore.group.value },
            self = { castSelfIdLoaded },
            call = { peer, path, body, length, read -> client.call(peer, "POST", path, body, length, read) },
        )
    }

    /** The phone page's backup routes, through the same service as Settings. */
    private val backupApi: io.github.loopholetv.phone.BackupApi by lazy {
        io.github.loopholetv.phone.BackupApi(
            service = backupService,
            stage = localM3u::newTemp,
            scope = backupScope,
        )
    }

    /** The phone page's TMDB key route, through the same service as Settings. */
    private val tmdbApi: io.github.loopholetv.phone.TmdbApi by lazy {
        val keys = tmdbKeyService
        io.github.loopholetv.phone.TmdbApi(
            last4 = { keys.last4() },
            status = { keys.status.value },
            save = { keys.save(it) },
            remove = { keys.remove() },
            recheck = { keys.recheck() },
        )
    }

    /**
     * Playlist loads started from the phone, one at a time on the app-wide scope, so a phone
     * closing its page never cancels one. The TV's own screens observe it.
     */
    val phoneJobs: io.github.loopholetv.phone.PhoneJobs by lazy {
        io.github.loopholetv.phone.PhoneJobs((appContext as LoopholeApp).applicationScope)
    }

    /** The phone page's playlist routes, through the same calls as the TV's form and Settings. */
    private val playlistApi: io.github.loopholetv.phone.PlaylistApi by lazy {
        io.github.loopholetv.phone.PlaylistApi(
            jobs = phoneJobs,
            work = (appContext as LoopholeApp).applicationScope,
            playlists = { playlistRepository.playlists().first() },
            channelCounts = { db.channelDao().countsByPlaylist().first().associate { it.playlistId to it.count } },
            playlist = { id -> db.playlistDao().byId(id) },
            addM3u = { n, u, p -> playlistRepository.addM3u(n, u, p) },
            addXtream = { n, cr, p -> playlistRepository.addXtream(n, cr, p) },
            addStalker = { n, cfg, p -> playlistRepository.addStalker(n, cfg, p) },
            refreshGuide = { id, p -> epgRepository.refresh(id, p) },
            updateSource = { id, e, p -> refreshCoordinator.updateSource(id, e, p) },
            refreshPlaylist = { id, p -> refreshCoordinator.refreshPlaylist(id, p, chainEpg = false) },
            // As Settings' "Update playlist": the guide follows for a turned-on playlist.
            guideAfterRefresh = { id ->
                settingsStore.current().epgUpdateOnPlaylistChange && db.playlistDao().byId(id)?.enabled == true
            },
            setEnabled = { id, on -> channelEdits.setPlaylistEnabled(id, on) },
            // A playlist the film and show fill left out while it was off is filled now.
            afterEnabled = { id -> vodFill.afterEnabled(id) },
            delete = { id -> playlistRepository.delete(id) },
            rename = { id, name -> playlistRepository.rename(id, name) },
            uploads = playlistUploadApi,
            isUploaded = playlistUploads::isUploaded,
        )
    }

    /** The phone page's playlist file uploads, through the same loader as the TV's form. */
    private val playlistUploadApi: io.github.loopholetv.phone.UploadApi by lazy {
        io.github.loopholetv.phone.UploadApi(
            uploads = playlistUploads,
            jobs = phoneJobs,
            check = { localM3u.checkStaged(it) },
            addFile = { n, loc, p -> playlistRepository.addLocalFile(n, loc, p) },
            setLocation = { id, loc -> db.setupDao().setUrl(id, loc) },
            refreshPlaylist = { id, p -> refreshCoordinator.refreshPlaylist(id, p, chainEpg = false) },
            refreshGuide = { id, p -> epgRepository.refresh(id, p) },
            guideAfterRefresh = { id ->
                settingsStore.current().epgUpdateOnPlaylistChange && db.playlistDao().byId(id)?.enabled == true
            },
            delete = { id -> playlistRepository.delete(id) },
        )
    }
    /** The phone page's channel and group routes, through the same repositories as the TV's editor. */
    private val channelsApi: io.github.loopholetv.phone.ChannelsApi by lazy {
        io.github.loopholetv.phone.ChannelsApi(db, channelEdits, favourites, profiles = { profileRepository.liveNow() }) { currentProfile() }
    }
    /** The phone page's recordings and reminders, through the same schedule and runner as the TV's Recordings screen. */
    private val recordingsApi: io.github.loopholetv.phone.RecordingsApi by lazy {
        io.github.loopholetv.phone.RecordingsApi(
            db, scheduleRepository,
            stop = { id -> recordingRunner.stop(id) },
            deleteWithFile = { id -> recordingRunner.delete(id) },
            space = {
                val s = settingsStore.current()
                val store = storageFactory.current(s)
                io.github.loopholetv.phone.RecordingSpace(
                    s.recordStorage,
                    store?.let { io.github.loopholetv.record.storage.freeBytesWithin { it.freeBytes() } },
                )
            },
        )
    }
    // --- End of the phone page -------------------------------------------------------------------

    // --- Copying a setup between TVs -----------------------------------------------------------

    /** The name this TV is known by to other TVs and phones, and in the backups it writes. */
    private suspend fun tvName(): String =
        settingsStore.current().castTvName ?: io.github.loopholetv.data.settings.defaultTvName(appContext)

    private val setupExporter: io.github.loopholetv.setup.SetupExporter by lazy {
        io.github.loopholetv.setup.SetupExporter(db, settingsStore, localM3u)
    }

    /** Replaces this TV's setup with a copied one, or a restored backup. */
    private val setupImporter: io.github.loopholetv.setup.SetupImporter by lazy {
        io.github.loopholetv.setup.SetupImporter(
            db, settingsStore, localM3u,
            // No playlist add, update or delete runs while the playlists are replaced.
            serialize = playlistRepository::exclusive,
            // The copied playlists' titles are new to this TV: look them up too.
            onReplaced = {
                // The files of the playlists that were replaced go too.
                runCatching { sweepUploads(keepTemps = true) }
                io.github.loopholetv.work.afterSetupReplaced({ recordAlarms.rearm() }) { kickTmdbIfKey() }
            },
            // The copied PIN and locks start locked, before the copy is reported done.
            startLocked = parentalLock::startLocked,
            lockForImport = parentalLock::lockForImport,
            marks = syncMarks,
            profiles = profileRepository,
            merger = profileMerger,
            activeProfile = ::currentProfile,
            isKids = { profiles.isKids.value },
            kidsAtExit = { profiles.kidsAtExit.value },
            leaveMissingProfile = { profileSwitcher.switchTo(io.github.loopholetv.data.profile.ProfileId.MAIN) },
            refreshKids = { profiles.refresh() },
        )
    }

    /** What follows a replaced setup: the old portal sessions are forgotten and everything updates. */
    private val afterSetupImport: suspend (io.github.loopholetv.setup.SetupImportResult.Ok) -> Unit = { result ->
        io.github.loopholetv.setup.afterSetupImported(
            result,
            invalidateSession = stalkerSessions::invalidate,
            refreshAll = { refreshCoordinator.refreshAll() },
        )
    }

    /**
     * Copies this TV's setup to or from another TV over the cast server, which runs only while
     * Loophole is on screen. Its routes are added once, here, and stay across server restarts.
     */
    internal val setupController: io.github.loopholetv.setup.SetupController by lazy {
        io.github.loopholetv.setup.SetupController(
            scope = castScope,
            server = castServer,
            table = peerTable,
            http = http,
            export = setupExporter::export,
            import = setupImporter::import,
            stageFile = localM3u::newTemp,
            clock = android.os.SystemClock::elapsedRealtime,
            selfId = { castSelfId.await() },
            // The name this TV announces to the others.
            selfName = { castController.selfAnnounce().name },
            onImported = afterSetupImport,
            hasPlaylists = { db.setupDao().hasPlaylists() },
            hasPin = parentalLock::hasPin,
            isUnlocked = { parentalLock.isUnlocked },
            checkPin = parentalLock::check,
            holds = holds,
        ).also { it.register() }
    }

    /** Copying this TV's setup to or from another TV, for the setup screens. */
    val setup: io.github.loopholetv.setup.SetupView get() = setupController

    /**
     * Linking this TV with another over the cast server (a 4-digit code, as for copying a setup).
     * Its routes are added once, here, and stay across server restarts.
     */
    internal val linkController: io.github.loopholetv.link.LinkController by lazy {
        io.github.loopholetv.link.LinkController(
            scope = castScope,
            server = castServer,
            table = peerTable,
            http = http,
            store = linkGroupStore,
            selfId = { castSelfId.await() },
            // The name this TV announces to the others.
            selfName = { castController.selfAnnounce().name },
            clock = android.os.SystemClock::elapsedRealtime,
            holds = holds,
        ).also { it.register() }
    }

    /** Linking this TV with another, for the link screens and the TVs menu. */
    val link: io.github.loopholetv.link.LinkView get() = linkController

    // --- Backing up to a file --------------------------------------------------------------------

    private val backupScope: kotlinx.coroutines.CoroutineScope by lazy {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO + backgroundErrorHandler())
    }

    /** The places a backup can be saved. */
    val backupTargets: io.github.loopholetv.backup.BackupTargets by lazy { io.github.loopholetv.backup.BackupTargets(appContext) }

    /** Saving this TV's setup to a file and restoring it. */
    val backupService: io.github.loopholetv.backup.BackupService by lazy {
        io.github.loopholetv.backup.BackupService(
            export = setupExporter::export,
            import = setupImporter::import,
            afterImport = afterSetupImport,
            create = backupTargets::create,
            tvName = { tvName() },
            stage = localM3u::newTemp,
            scope = backupScope,
        )
    }
}
