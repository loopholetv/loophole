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
import io.github.loopholetv.data.db.AppDatabase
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
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import io.github.loopholetv.data.xtream.XtreamClient
import io.github.loopholetv.player.HistoryRecorder
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackManager
import io.github.loopholetv.work.RefreshScheduler
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency graph; one per process, created by [LoopholeApp]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val db: AppDatabase by lazy {
        Room.databaseBuilder(appContext, AppDatabase::class.java, "loophole.db")
            // AUTOMATIC falls back to TRUNCATE on low-RAM devices (Fire TV sticks), where a long
            // playlist refresh transaction would then block every read; WAL keeps readers going.
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(LOCK_STATE_SEED)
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
            onAdded = { kickTmdbIfKey() },
        )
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
        )
    }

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
        )
    }

    val favourites: FavouritesRepository by lazy { FavouritesRepository(db) }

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

    val vodLibrary: VodLibraryRepository by lazy { VodLibraryRepository(db, vod) { java.time.Instant.now() } }

    val scopedChannels: ScopedChannels by lazy { ScopedChannels(db.channelDao(), db.favouriteDao()) }

    /** Background/startup updates through the shared repositories (same Mutexes as Settings). */
    val refreshCoordinator: RefreshCoordinator by lazy {
        RefreshCoordinator(playlistRepository, epgRepository, settingsStore, onPlaylistRefreshed = { kickTmdbIfKey() })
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
    val historyRecorder: HistoryRecorder by lazy { HistoryRecorder(playback.state, db.channelDao()::byId, history::record) }

    /** Writes channel/group/playlist edits into the channel table's derived columns. */
    val channelOverlay: io.github.loopholetv.data.repo.ChannelOverlay by lazy { io.github.loopholetv.data.repo.ChannelOverlay(db) }

    /** The user's channel, group and playlist edits (each one transaction). */
    val channelEdits: io.github.loopholetv.data.repo.ChannelEdits by lazy { io.github.loopholetv.data.repo.ChannelEdits(db, channelOverlay) }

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
    val parentalReady: kotlinx.coroutines.Deferred<Unit> by lazy { parentalScope.async { parentalLock.startLocked() } }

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
        io.github.loopholetv.player.SleepTimer(mainScope, onExpire = { playback.stop() })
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
    private val castSelfId: kotlinx.coroutines.Deferred<String> by lazy {
        castScope.async(kotlinx.coroutines.Dispatchers.IO) { settingsStore.castSelfId().also { castSelfIdLoaded = it } }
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
        io.github.loopholetv.cast.net.LocalHttpServer(castScope)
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
            ),
        ).also {
            playlistApi.register(it)
            channelsApi.register(it)
            tmdbApi.register(it)
            backupApi.register(it)
        }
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
        )
    }
    /** The phone page's channel and group routes, through the same repositories as the TV's editor. */
    private val channelsApi: io.github.loopholetv.phone.ChannelsApi by lazy {
        io.github.loopholetv.phone.ChannelsApi(db, channelEdits, favourites)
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
            onReplaced = { io.github.loopholetv.work.afterSetupReplaced({ recordAlarms.rearm() }) { kickTmdbIfKey() } },
            // The copied PIN and locks start locked, before the copy is reported done.
            startLocked = parentalLock::startLocked,
            lockForImport = parentalLock::lockForImport,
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
        ).also { it.register() }
    }

    /** Copying this TV's setup to or from another TV, for the setup screens. */
    val setup: io.github.loopholetv.setup.SetupView get() = setupController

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
