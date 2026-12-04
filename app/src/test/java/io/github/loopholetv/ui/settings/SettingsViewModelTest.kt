package io.github.loopholetv.ui.settings

import io.github.loopholetv.update.cardFor
import io.github.loopholetv.data.db.EpgSourceEntity
import io.github.loopholetv.data.db.EpgStatusEntity
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.repo.ImportError
import io.github.loopholetv.data.repo.ImportResult
import io.github.loopholetv.data.repo.VOD_NOT_UPDATED
import io.github.loopholetv.data.settings.AUTO_PAST_DAYS
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.BufferPreset
import io.github.loopholetv.data.settings.GuideAction
import io.github.loopholetv.data.settings.KeyBindings
import io.github.loopholetv.data.settings.PlayerAction
import android.view.KeyEvent
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.data.xtream.NEVER_EXPIRES
import io.github.loopholetv.data.xtream.XtreamCredentials
import io.github.loopholetv.R
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.knownMessage
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.record.storage.RecordingStorage
import io.github.loopholetv.record.storage.NFS_REFUSED_MESSAGE
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.record.storage.StorageResult
import io.github.loopholetv.record.storage.UnavailableStorage
import io.github.loopholetv.phone.PhoneJob
import io.github.loopholetv.phone.PhoneJobKind
import io.github.loopholetv.phone.PhoneJobPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import io.github.loopholetv.update.Release
import io.github.loopholetv.update.SemVer
import io.github.loopholetv.update.UpdateAction
import io.github.loopholetv.update.UpdateStatus
import io.github.loopholetv.update.availableText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun playlist(
        id: Long,
        name: String = "List $id",
        type: PlaylistType = PlaylistType.M3U,
        url: String? = "http://example.com/list$id.m3u",
        epgUrls: String = "",
        xtream: XtreamCredentials? = null,
        enabled: Boolean = true,
        lastRefreshedAt: Instant? = null,
        lastError: String? = null,
    ) = PlaylistEntity(
        id = id,
        name = name,
        type = type,
        url = url,
        xtreamServer = xtream?.server,
        xtreamUser = xtream?.username,
        xtreamPass = xtream?.password,
        epgUrlsFromSource = epgUrls,
        manualEpgUrl = null,
        lastRefreshedAt = lastRefreshedAt,
        lastError = lastError,
        enabled = enabled,
    )

    private class Fakes(initial: List<PlaylistEntity>) {
        val playlists = MutableStateFlow(initial)
        val counts = MutableStateFlow(initial.associate { it.id to 3 })
        val statuses = MutableStateFlow<Map<Long, EpgStatusEntity?>>(emptyMap())
        var refreshPlaylist: suspend (Long, (Int) -> Unit) -> ImportResult = { id, _ -> ImportResult.Success(id, 3) }
        var refreshEpg: suspend (Long, (Int) -> Unit) -> EpgStatusEntity =
            { id, _ -> EpgStatusEntity(id, Instant.EPOCH, 0, ok = true, message = null) }
        val deleted = mutableListOf<Long>()
        val renamed = mutableListOf<Pair<Long, String>>()
        val enabledSet = mutableListOf<Pair<Long, Boolean>>()
        val uaSet = mutableListOf<Pair<Long, String?>>()
        val optionsSet = mutableListOf<Triple<Long, Int?, Boolean?>>()
        var refreshAll: suspend ((Long, Int) -> Unit) -> Map<Long, ImportResult> = { emptyMap() }
        var refreshAllCalls = 0
        val sources = MutableStateFlow<Map<Long, List<EpgSourceEntity>>>(emptyMap())
        val removedSources = mutableListOf<Long>()
        val useSourceSet = mutableListOf<Pair<Long, Boolean>>()
        val playing = MutableStateFlow<Long?>(null)
        private var nextSourceId = 100L
        var stops = 0
        /** Playback stops and playlist on/off writes, in call order. */
        val events = mutableListOf<String>()
        val playlistRefreshes = mutableListOf<Long>()
        val epgRefreshes = mutableListOf<Long>()
        val settings = MutableStateFlow(AppSettings())
        var clears = 0

        var maxCatchupDays: Int? = null

        var updateChecks = 0
        val updateStatus = MutableStateFlow<UpdateStatus>(UpdateStatus.None)
        val performed = mutableListOf<UpdateAction>()
        val phoneJob = MutableStateFlow<PhoneJob?>(null)
        val pairedPhones = MutableStateFlow(0)
        var forgetPhones: suspend () -> Unit = { pairedPhones.value = 0 }
        val linked = MutableStateFlow(false)
        val linkedTvs = MutableStateFlow<List<io.github.loopholetv.sync.LinkedTvStatus>>(emptyList())
        var unlinks = 0
        var unlink: suspend () -> Unit = { unlinks++; linked.value = false }
        var storage: RecordingStorage? = null
        var internalFree: Long? = null
        val connectionsSet = mutableListOf<Pair<Long, Int?>>()
        val formatSet = mutableListOf<Pair<Long, String?>>()
        val vod = MutableStateFlow<Map<Long, VodCounts>>(emptyMap())
        val xtreamVodSet = mutableListOf<Pair<Long, Boolean>>()
        val tmdbStatus = MutableStateFlow(io.github.loopholetv.data.tmdb.KeyStatus.NONE)
        val tmdbCalls = mutableListOf<String>()

        fun vm(pipSupported: Boolean = false, permissions: () -> PermissionStates = { PermissionStates() }) = SettingsViewModel(
            playlists = playlists,
            channelCounts = counts,
            vodCounts = vod,
            epgStatus = { id -> statuses.map { it[id] } },
            refreshPlaylist = { id, p -> playlistRefreshes += id; refreshPlaylist(id, p) },
            deletePlaylist = { id -> deleted += id; playlists.update { l -> l.filterNot { it.id == id } } },
            refreshEpg = { id, p -> epgRefreshes += id; refreshEpg(id, p) },
            stopPlayback = { stops++; events += "stop" },
            xtreamEpgUrl = { c -> "${c.server}/xmltv.php?username=${c.username}&password=${c.password}" },
            zone = ZoneId.of("UTC"),
            settings = settings,
            updateSettings = { t -> settings.update(t) },
            checkForUpdatesNow = { updateChecks++ },
            updateStatus = updateStatus,
            performUpdateAction = { performed += it },
            clearEpg = { clears++ },
            rename = { id, n -> renamed += id to n },
            setEnabled = { id, on -> enabledSet += id to on; events += "enabled:$id=$on" },
            setPlaylistUserAgent = { id, ua -> uaSet += id to ua },
            setUpdateOptions = { id, h, s -> optionsSet += Triple(id, h, s) },
            refreshAll = { p -> refreshAllCalls++; refreshAll(p) },
            epgSources = { id -> sources.map { it[id].orEmpty() } },
            addEpgSource = { id, url ->
                sources.update { m ->
                    val l = m[id].orEmpty()
                    m + (id to l + EpgSourceEntity(nextSourceId++, id, url, l.size))
                }
            },
            removeEpgSource = { sid ->
                removedSources += sid
                sources.update { m -> m.mapValues { (_, l) -> l.filterNot { it.id == sid } } }
            },
            setUseSourceEpg = { id, use -> useSourceSet += id to use; playlists.update { l -> l.map { if (it.id == id) it.copy(useSourceEpg = use) else it } } },
            playingPlaylistId = playing,
            pipSupported = pipSupported,
            maxCatchupDays = { maxCatchupDays },
            defaultTvName = "Default TV",
            phoneJob = phoneJob,
            pairedPhones = pairedPhones,
            forgetPairedPhones = { forgetPhones() },
            linked = linked,
            linkedTvs = linkedTvs,
            unlinkThisTv = { unlink() },
            permissions = permissions,
            storageFor = { storage },
            internalFreeBytes = { internalFree },
            setConnectionsAllowed = { id, n -> connectionsSet += id to n },
            setXtreamFormat = { id, f -> formatSet += id to f },
            setXtreamVod = { id, on -> xtreamVodSet += id to on },
            tmdbStatus = tmdbStatus,
            saveTmdbKey = { k -> tmdbCalls += "save:$k" },
            removeTmdbKey = { tmdbCalls += "remove" },
            recheckTmdbKey = { tmdbCalls += "recheck" },
        )
    }

    @Test fun linkedTvsSectionPresent() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        assertFalse(vm.state.value.linked)
        assertEquals(emptyList<io.github.loopholetv.sync.LinkedTvStatus>(), vm.state.value.linkedTvs)

        val tv = io.github.loopholetv.sync.LinkedTvStatus("tv-1", "Living room", io.github.loopholetv.sync.LinkedTvState.IN_STEP, 5L)
        f.linked.value = true
        f.linkedTvs.value = listOf(tv)

        assertTrue(vm.state.value.linked)
        assertEquals(listOf(tv), vm.state.value.linkedTvs)
        // The section sits right after Phone in the list.
        assertEquals(SECTIONS.indexOf(SettingsPage.Phone) + 1, SECTIONS.indexOf(SettingsPage.LinkedTvs))
    }

    @Test fun syncSwitchWritesTheSetting() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        assertTrue(vm.state.value.options.syncEnabled)

        vm.setSyncEnabled(false)
        assertFalse(f.settings.value.syncEnabled)
        assertFalse(vm.state.value.options.syncEnabled)

        vm.setSyncEnabled(true)
        assertTrue(f.settings.value.syncEnabled)
    }

    @Test fun unlinkAsksFirstAndForgetsOnConfirm() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.linked.value = true
        val vm = f.vm()

        vm.requestUnlink()
        assertTrue(vm.unlinkPrompt.value)
        assertEquals(0, f.unlinks)
        vm.cancelUnlink()
        assertFalse(vm.unlinkPrompt.value)
        assertEquals(0, f.unlinks)

        vm.requestUnlink()
        vm.confirmUnlink()
        assertFalse(vm.unlinkPrompt.value)
        assertEquals(1, f.unlinks)
        // Asking again does nothing without the question open.
        vm.confirmUnlink()
        assertEquals(1, f.unlinks)
    }

    @Test fun unlinkNeedsALinkedTv() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.requestUnlink()
        assertFalse(vm.unlinkPrompt.value)
    }

    @Test fun failedUnlinkSaysSo() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.linked.value = true
        f.unlink = { throw java.io.IOException("disk") }
        val vm = f.vm()
        vm.requestUnlink()
        vm.confirmUnlink()
        assertEquals(io.github.loopholetv.i18n.UiText.Res(io.github.loopholetv.R.string.link_unlink_failed), vm.state.value.unlinkError)
        // Asking again clears the old message.
        vm.requestUnlink()
        assertEquals(null, vm.state.value.unlinkError)
    }

    @Test fun tmdbKeyStatusAndActionsGoThroughTheService() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        assertEquals(io.github.loopholetv.data.tmdb.KeyStatus.NONE, vm.state.value.tmdbStatus)
        f.tmdbStatus.value = io.github.loopholetv.data.tmdb.KeyStatus.WORKING
        assertEquals(io.github.loopholetv.data.tmdb.KeyStatus.WORKING, vm.state.value.tmdbStatus)
        vm.saveTmdbKey("abc")
        vm.recheckTmdbKey()
        vm.removeTmdbKey()
        assertEquals(listOf("save:abc", "recheck", "remove"), f.tmdbCalls)
    }

    @Test fun storageTestShowsResult() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.testStorage()
        assertEquals("Pick a network folder or a USB drive", vm.state.value.storageTest.text?.resolve(EnglishTexts))

        f.storage = object : RecordingStorage by UnavailableStorage("smb://h/s", UiText.Raw("NAS")) {
            override suspend fun test(): StorageResult = StorageResult.Ok
        }
        vm.testStorage()
        assertEquals("Works", vm.state.value.storageTest.text?.resolve(EnglishTexts))
        assertFalse(vm.state.value.storageTest.failed)

        f.storage = UnavailableStorage("smb://h/s", UiText.Raw("NAS"), reason = NFS_REFUSED_MESSAGE)
        vm.testStorage()
        assertEquals(NFS_REFUSED_MESSAGE, vm.state.value.storageTest.text?.resolve(EnglishTexts))
        assertTrue(vm.state.value.storageTest.failed)
    }

    @Test fun changingTheStorageClearsAnOldTestResult() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.storage = UnavailableStorage("x", UiText.Raw("x"), reason = "Nope")
        val vm = f.vm()
        vm.testStorage()
        assertEquals("Nope", vm.state.value.storageTest.text?.resolve(EnglishTexts))
        vm.setStorageKind(StorageKind.NFS)
        assertNull(vm.state.value.storageTest.text)
    }

    @Test fun aTestStillRunningWhenTheStorageChangesIsIgnored() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val gate = kotlinx.coroutines.CompletableDeferred<StorageResult>()
        var tests = 0
        f.storage = object : RecordingStorage by UnavailableStorage("smb://h/s", UiText.Raw("NAS")) {
            override suspend fun test(): StorageResult {
                tests++
                return gate.await()
            }
        }
        val vm = f.vm()
        vm.testStorage()
        assertTrue(vm.state.value.storageTest.running)
        // A second press while it runs does nothing.
        vm.testStorage()
        assertEquals(1, tests)
        vm.setStorageKind(StorageKind.NFS)
        assertFalse(vm.state.value.storageTest.running)
        gate.complete(StorageResult.Failed("Old NAS"))
        testScheduler.advanceUntilIdle()
        assertNull(vm.state.value.storageTest.text)
        // A new test can run.
        vm.testStorage()
        assertEquals(2, tests)
    }

    @Test fun aTestWhoseStorageChangedUnderItIsDropped() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val gate = kotlinx.coroutines.CompletableDeferred<StorageResult>()
        f.storage = object : RecordingStorage by UnavailableStorage("smb://h/s", UiText.Raw("NAS")) {
            // Ignores cancellation, as a blocking network call does.
            override suspend fun test(): StorageResult = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
        }
        val vm = f.vm()
        vm.testStorage()
        // Changed elsewhere than through this page (a setup copy, say): the job still runs to the end.
        f.settings.update { it.copy(recordStorage = StorageKind.NFS) }
        gate.complete(StorageResult.Ok)
        testScheduler.advanceUntilIdle()
        assertNull(vm.state.value.storageTest.text)
        assertFalse(vm.state.value.storageTest.running)
    }

    @Test fun aNewerFreeSpaceReadReplacesOneStillRunning() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val first = kotlinx.coroutines.CompletableDeferred<Long?>()
        var reads = 0
        f.storage = object : RecordingStorage by UnavailableStorage("smb://h/s", UiText.Raw("NAS")) {
            override suspend fun freeBytes(): Long? = if (++reads == 1) first.await() else 2_000L
        }
        val vm = f.vm()
        testScheduler.advanceUntilIdle()
        vm.refreshStorageInfo()
        vm.refreshStorageInfo()
        testScheduler.advanceUntilIdle()
        first.complete(1_000L)
        testScheduler.advanceUntilIdle()
        assertEquals(2_000L, vm.state.value.freeBytes)
    }

    @Test fun internalListedLastWithFreeSpace() = runTest {
        assertEquals(
            listOf(StorageKind.SMB, StorageKind.NFS, StorageKind.USB, StorageKind.INTERNAL),
            RC_WHERE_CHOICES,
        )
        val internal = storageKindText(EnglishTexts, StorageKind.INTERNAL, 3L * 1024 * 1024 * 1024)
        assertEquals("Internal storage (small on most TVs) · 3.0 GB free", internal)
        assertEquals("Internal storage (small on most TVs)", storageKindText(EnglishTexts, StorageKind.INTERNAL, null))
        assertEquals("Network folder (SMB)", storageKindText(EnglishTexts, StorageKind.SMB, 1))

        val f = Fakes(listOf(playlist(1)))
        f.internalFree = 5_000_000_000L
        val vm = f.vm()
        vm.refreshStorageInfo()
        assertEquals(5_000_000_000L, vm.state.value.internalFreeBytes)
    }

    @Test fun recordingsRowsFollowTheStorageChoice() {
        fun rows(kind: StorageKind) = recordingsRows(kind).map { EnglishTexts.get(it) }
        val rest = listOf(
            "Test", "Free space", "Remind me before", "Switch automatically", "Start early", "End late",
            "Pop-ups over other apps", "Keep recording in standby",
        )
        assertEquals(listOf("Where to record") + rest, rows(StorageKind.NONE))
        assertEquals(
            listOf("Where to record", "Host", "Share", "Folder", "User", "Password", "Domain") + rest,
            rows(StorageKind.SMB),
        )
        assertEquals(listOf("Where to record", "Host", "Export", "Folder") + rest, rows(StorageKind.NFS))
    }

    @Test fun smbFormSavesSettings() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setStorageKind(StorageKind.SMB)
        vm.saveSmb(SmbForm(" nas.local ", "tv", " Rec ", "me", "pw", "HOME"))
        val s = f.settings.value
        assertEquals(StorageKind.SMB, s.recordStorage)
        assertEquals("nas.local", s.smbHost)
        assertEquals("tv", s.smbShare)
        assertEquals("Rec", s.smbFolder)
        assertEquals("me", s.smbUser)
        assertEquals("pw", s.smbPassword)
        assertEquals("HOME", s.smbDomain)
        assertEquals(SmbForm(s.smbHost, s.smbShare, s.smbFolder, s.smbUser, s.smbPassword, s.smbDomain), vm.state.value.options.smbForm())
    }

    @Test fun nfsFormSavesSettingsAndUsbStoresTheTree() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.saveNfs(NfsForm("10.0.0.2 ", " /export/tv", "Rec"))
        assertEquals(StorageKind.NFS, f.settings.value.recordStorage)
        assertEquals("10.0.0.2", f.settings.value.nfsHost)
        assertEquals("/export/tv", f.settings.value.nfsExport)
        vm.setUsbTree("content://tree/usb")
        assertEquals(StorageKind.USB, f.settings.value.recordStorage)
        assertEquals("content://tree/usb", f.settings.value.usbTreeUri)
    }

    @Test fun connectionsAllowedAutoShowsAccountValue() = runTest {
        val f = Fakes(listOf(playlist(1), playlist(2)))
        f.playlists.update { l -> l.map { if (it.id == 1L) it.copy(accountMaxConnections = 3) else it } }
        val vm = f.vm()
        val rows = vm.state.value.playlists.associateBy { it.id }
        assertEquals("Auto (3)", connectionsText(EnglishTexts, rows.getValue(1).connectionsAllowed, rows.getValue(1).autoConnections))
        assertEquals("Auto (1)", connectionsText(EnglishTexts, rows.getValue(2).connectionsAllowed, rows.getValue(2).autoConnections))
        assertEquals(listOf<Int?>(null, 1, 2, 3, 4, 5), RC_CONNECTION_CHOICES)
        assertEquals("2", connectionsText(EnglishTexts, 2, 3))

        vm.setConnectionsAllowed(1, 2)
        vm.setConnectionsAllowed(1, null)
        assertEquals(listOf<Pair<Long, Int?>>(1L to 2, 1L to null), f.connectionsSet)
    }

    @Test fun streamFormatRowOnlyForXtream() = runTest {
        val creds = XtreamCredentials("http://example.test:8080", "u", "p")
        val f = Fakes(listOf(playlist(1), playlist(2, type = PlaylistType.XTREAM, url = null, xtream = creds)))
        f.playlists.update { l -> l.map { if (it.id == 2L) it.copy(xtreamFormat = "hls") else it } }
        val vm = f.vm()
        val rows = vm.state.value.playlists.associateBy { it.id }
        assertEquals(false, rows.getValue(1).isXtream)
        assertEquals(true, rows.getValue(2).isXtream)
        assertEquals("HLS", streamFormatText(rows.getValue(2).xtreamFormat))
        assertEquals("MPEG-TS", streamFormatText(null))
        assertEquals(listOf<String?>(null, "hls"), RC_STREAM_FORMAT_CHOICES)

        vm.setXtreamFormat(2, "hls")
        vm.setXtreamFormat(2, null)
        vm.setXtreamFormat(2, "bogus")
        assertEquals(listOf<Pair<Long, String?>>(2L to "hls", 2L to null), f.formatSet)
    }

    private val creds = XtreamCredentials("http://example.test:8080", "u", "p")

    private fun xtream(id: Long, xtreamVod: Boolean = true, vodError: String? = null, lastError: String? = null, vodUpdatedAt: Instant? = null) =
        playlist(id, type = PlaylistType.XTREAM, url = null, xtream = creds, lastRefreshedAt = Instant.parse("2026-11-09T14:05:00Z"), lastError = lastError)
            .copy(xtreamVod = xtreamVod, vodError = vodError, vodUpdatedAt = vodUpdatedAt)

    @Test fun filmsAndSeriesRowOnlyForXtream() = runTest {
        val f = Fakes(listOf(playlist(1), xtream(2), xtream(3, xtreamVod = false)))
        val rows = f.vm().state.value.playlists.associateBy { it.id }
        assertEquals("Films and series", EnglishTexts.get(R.string.record_films_and_series))
        assertEquals("Update now", EnglishTexts.get(R.string.record_update_now_action))
        assertFalse(rows.getValue(1).isXtream)
        assertTrue(rows.getValue(2).isXtream)
        assertTrue(rows.getValue(2).xtreamVod)
        assertFalse(rows.getValue(3).xtreamVod)
        assertEquals("Off", onOff(EnglishTexts, rows.getValue(3).xtreamVod))
    }

    @Test fun turningFilmsAndSeriesOffCallsRepository() = runTest {
        val f = Fakes(listOf(xtream(2)))
        val vm = f.vm()
        vm.setXtreamVod(2, false)
        vm.setXtreamVod(2, true)
        assertEquals(listOf(2L to false, 2L to true), f.xtreamVodSet)
    }

    @Test fun vodErrorShownAsExtraLine() = runTest {
        val f = Fakes(
            listOf(
                xtream(1, vodError = VOD_NOT_UPDATED),
                xtream(2),
                // A playlist that stopped being Xtream can still hold an old VOD error: never shown.
                playlist(3, lastRefreshedAt = Instant.parse("2026-11-09T14:05:00Z")).copy(vodError = VOD_NOT_UPDATED),
            ),
        )
        val rows = f.vm().state.value.playlists.associateBy { it.id }
        assertEquals("Updated 9 Nov 14:05", rows.getValue(1).statusText.en())
        assertFalse(rows.getValue(1).statusIsError)
        assertEquals("Films and series couldn't be updated", rows.getValue(1).vodStatusText.en())
        assertNull(rows.getValue(2).vodStatusText.en())
        assertNull(rows.getValue(3).vodStatusText.en())
        // The playlists list keeps its one-line summary.
        assertEquals("3 channels · On · Updated 9 Nov 14:05", rows.getValue(1).secondaryText.en())
    }

    @Test fun vodLineHiddenWhileUpdatingOrOnError() = runTest {
        val f = Fakes(listOf(xtream(1, vodError = VOD_NOT_UPDATED), xtream(2, vodError = VOD_NOT_UPDATED, lastError = "Server returned HTTP 500")))
        val gate = CompletableDeferred<ImportResult>()
        f.refreshPlaylist = { _, _ -> gate.await() }
        val vm = f.vm()
        assertTrue(vm.state.value.playlists.single { it.id == 2L }.statusIsError)
        assertNull(vm.state.value.playlists.single { it.id == 2L }.vodStatusText.en())

        vm.updatePlaylist(1)
        assertTrue(vm.state.value.playlists.single { it.id == 1L }.busy)
        assertNull(vm.state.value.playlists.single { it.id == 1L }.vodStatusText.en())
        gate.complete(ImportResult.Failure(ImportError.Unreachable, "raw"))
        val failed = vm.state.value.playlists.single { it.id == 1L }
        assertTrue(failed.statusIsError)
        assertNull(failed.vodStatusText.en())
    }

    @Test fun updateNowOfferedOnlyWhenUseful() = runTest {
        val at = Instant.parse("2026-11-09T14:05:00Z")
        val f = Fakes(
            listOf(
                playlist(1),
                xtream(2), // never updated
                xtream(3, xtreamVod = false),
                xtream(4, vodUpdatedAt = at),
                xtream(5, vodUpdatedAt = at), // a live-only account: updated, with no titles
                xtream(6, vodUpdatedAt = at, vodError = VOD_NOT_UPDATED),
            ),
        )
        f.vod.value = mapOf(4L to VodCounts(films = 10), 6L to VodCounts(shows = 2))
        val gate = CompletableDeferred<ImportResult>()
        f.refreshPlaylist = { _, _ -> gate.await() }
        val vm = f.vm()
        val offered = { vm.state.value.playlists.filter { it.offerVodUpdate }.map { it.id } }
        assertEquals(listOf(2L, 6L), offered())

        vm.updatePlaylist(2)
        assertEquals(listOf(6L), offered())
        assertEquals(listOf(2L), f.playlistRefreshes)
        gate.complete(ImportResult.Success(2, 3))
        assertEquals(listOf(2L, 6L), offered())
    }

    @Test fun permissionStatesAreReadAgainOnDemand() = runTest {
        var granted = false
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm(permissions = { PermissionStates(overlay = granted, batteryUnrestricted = granted) })
        assertFalse(vm.state.value.permissions.overlay)
        granted = true
        vm.refreshPermissions()
        assertTrue(vm.state.value.permissions.overlay)
        assertTrue(vm.state.value.permissions.batteryUnrestricted)
    }

    @Test fun settingsPageKeyAndRoute() {
        assertEquals(SettingsPage.Recordings, SettingsPage.fromKey("recordings"))
        assertEquals("recordings", SettingsPage.Recordings.key)
        assertEquals(SettingsPage.Details, SettingsPage.fromKey("details"))
        assertEquals("settings", io.github.loopholetv.ui.nav.Routes.settings())
        assertEquals("settings?page=recordings", io.github.loopholetv.ui.nav.Routes.settings(SettingsPage.Recordings.key))
    }

    @Test fun generalCheckNowCallsUpdater() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.vm().checkForUpdatesNow()
        assertEquals(1, f.updateChecks)
    }

    @Test fun generalShowsTheFoundUpdateAndItsAction() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        assertEquals(UpdateStatus.None, vm.state.value.updateStatus)
        val release = Release(SemVer(9, 9, 9), "https://example.org/a.apk", 1L)
        f.updateStatus.value = UpdateStatus.Available(release)
        val card = cardFor(EnglishTexts, vm.state.value.updateStatus)!!
        assertEquals(availableText(EnglishTexts, release), card.message)
        assertEquals("Update", card.buttons.first().first)
        vm.performUpdate(card.buttons.first().second)
        assertEquals(listOf(UpdateAction.UPDATE), f.performed)
    }

    @Test fun deletingLastPlaylistDeletesAndStopsPlayback() = runTest {
        val f = Fakes(listOf(playlist(1, name = "Home")))
        val vm = f.vm()
        vm.requestDelete(1)
        assertEquals("Home", vm.state.value.confirmDelete?.name)
        vm.confirmDelete()
        assertEquals(listOf(1L), f.deleted)
        assertNull(vm.state.value.confirmDelete)
        assertEquals(1, f.stops)
        assertTrue(vm.state.value.playlists.isEmpty())
    }

    @Test fun deletingOneOfTwoStaysInSettings() = runTest {
        val f = Fakes(listOf(playlist(1), playlist(2)))
        val vm = f.vm()
        vm.requestDelete(2)
        vm.confirmDelete()
        assertEquals(listOf(2L), f.deleted)
        assertEquals(listOf(1L), vm.state.value.playlists.map { it.id })
    }

    @Test fun cancelDeleteKeepsPlaylist() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.requestDelete(1)
        vm.cancelDelete()
        assertNull(vm.state.value.confirmDelete)
        assertTrue(f.deleted.isEmpty())
        assertEquals(0, f.stops)
    }

    @Test fun deleteStopsPlayback() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.requestDelete(1)
        vm.confirmDelete()
        assertEquals(1, f.stops)
    }

    @Test fun epgStatusTextFormatted() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.statuses.value = mapOf(1L to EpgStatusEntity(1, Instant.parse("2026-11-07T21:05:00Z"), 42, ok = true, message = null))
        val vm = f.vm()
        assertEquals(
            "EPG is successfully updated for 42 channels on 7/11/26 9:05 PM",
            vm.state.value.epg.single().statusText.en(),
        )
        assertFalse(vm.state.value.epg.single().statusIsError)
    }

    // On Settings → EPG itself "No TV guide source. Add one in Settings → EPG." makes no
    // sense, and it stayed after a link was saved: with simply no source yet nothing is shown.
    @Test fun noSourceStatusIsNotShownOnTheEpgPage() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val msg = "No TV guide source. Add one in Settings → EPG."
        f.statuses.value = mapOf(1L to EpgStatusEntity(1, null, 0, ok = false, message = msg))
        val vm = f.vm()
        val epg = vm.state.value.epg.single()
        assertEquals(null, epg.statusText.en())
        assertFalse(epg.statusIsError)
    }

    @Test fun noSourceAfterAnEarlierSuccessShowsNothingInRedEither() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val msg = "No TV guide source. Add one in Settings → EPG."
        // fail() keeps the last success time; still no red line.
        f.statuses.value = mapOf(1L to EpgStatusEntity(1, Instant.parse("2026-11-07T21:05:00Z"), 3, ok = false, message = msg))
        val epg = f.vm().state.value.epg.single()
        assertEquals(null, epg.statusText.en())
        assertFalse(epg.statusIsError)
    }

    @Test fun realUpdateFailureIsStillShownInRed() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.statuses.value = mapOf(1L to EpgStatusEntity(1, null, 0, ok = false, message = "Couldn't reach the TV guide server."))
        val epg = f.vm().state.value.epg.single()
        assertEquals("Couldn't reach the TV guide server.", epg.statusText.en())
        assertTrue(epg.statusIsError)
    }

    @Test fun failedStatusShowsRedactedMessage() = runTest {
        val creds = XtreamCredentials("http://srv.example:8080", "alice77", "s3cretPass")
        val f = Fakes(listOf(playlist(1, type = PlaylistType.XTREAM, url = null, xtream = creds)))
        f.statuses.value = mapOf(
            1L to EpgStatusEntity(
                1, null, 0, ok = false,
                message = "Failed http://srv.example:8080/xmltv.php?username=alice77&password=s3cretPass",
            ),
        )
        val vm = f.vm()
        val epg = vm.state.value.epg.single()
        val text = epg.statusText.en().orEmpty()
        assertTrue(epg.statusIsError)
        assertTrue(text, text.startsWith("Failed http://srv.example:8080/xmltv.php"))
        assertFalse(text, "alice77" in text)
        assertFalse(text, "s3cretPass" in text)
    }

    @Test fun epgSourcesAreRedacted() = runTest {
        val creds = XtreamCredentials("http://srv.example:8080", "alice77", "s3cretPass")
        val f = Fakes(
            listOf(
                playlist(1, type = PlaylistType.XTREAM, url = null, xtream = creds),
                playlist(2, epgUrls = "http://epg.example/guide.xml.gz?user=carol99&pass=hunter22"),
            ),
        )
        f.sources.value = mapOf(1L to listOf(EpgSourceEntity(7, 1, "http://bob:pw123@guide.example/epg.xml?token=abc123xyz", 0)))
        val vm = f.vm()
        val epg = vm.state.value.epg
        val text = (epg.flatMap { it.ownGuide } + epg.flatMap { e -> e.sources.map { it.url } }).joinToString("\n")
        for (secret in listOf("alice77", "s3cretPass", "bob", "pw123", "abc123xyz", "carol99", "hunter22")) {
            assertFalse("$secret leaked in:\n$text", secret in text)
        }
        assertTrue(text, "http://srv.example:8080/xmltv.php" in text)
        assertTrue(text, "guide.example/epg.xml" in text)
        assertEquals(listOf(7L), epg[0].sources.map { it.id })
    }

    @Test fun updateTriggersRefreshWithProgress() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val gate = CompletableDeferred<ImportResult>()
        var report: (Int) -> Unit = {}
        f.refreshPlaylist = { _, p -> report = p; gate.await() }
        val vm = f.vm()
        vm.updatePlaylist(1)
        assertEquals(listOf(1L), f.playlistRefreshes)
        assertEquals(PlaylistOp.Updating(0), vm.state.value.playlists.single().op)
        report(250)
        assertEquals(PlaylistOp.Updating(250), vm.state.value.playlists.single().op)
        assertEquals("Updating… 250 channels", vm.state.value.playlists.single().statusText.en())
        vm.updatePlaylist(1) // ignored while running
        assertEquals(1, f.playlistRefreshes.size)
        gate.complete(ImportResult.Success(1, 300))
        assertEquals(PlaylistOp.Updated(300), vm.state.value.playlists.single().op)
    }

    @Test fun updateFailureShowsMessage() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.refreshPlaylist = { _, _ ->
            ImportResult.Failure(ImportError.AuthFailed, "Server refused access (HTTP 403)")
        }
        val vm = f.vm()
        vm.updatePlaylist(1)
        val text = (vm.state.value.playlists.single().op as PlaylistOp.Failed).message.en()!!
        assertEquals("The server rejected the username or password.", text)
        assertTrue(vm.state.value.playlists.single().op is PlaylistOp.Failed)
    }

    @Test fun anUpdateStoppedByACopiedSetupShowsNoErrorAndNoGuideUpdate() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.refreshPlaylist = { _, _ -> ImportResult.Stopped }
        val vm = f.vm()
        vm.updatePlaylist(1)
        assertEquals(PlaylistOp.Idle, vm.state.value.playlists.single().op)
        assertTrue(f.epgRefreshes.isEmpty())
    }

    @Test fun updateAllStoppedByACopiedSetupShowsNoError() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.refreshAll = { mapOf(1L to ImportResult.Stopped) }
        val vm = f.vm()
        vm.updateAll()
        assertEquals(PlaylistOp.Idle, vm.state.value.playlists.single().op)
    }

    @Test fun updateFailureNeverShowsRawMessage() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.refreshPlaylist = { _, _ ->
            ImportResult.Failure(ImportError.Http(403), "Server returned HTTP 403 for http://h/u/johnsmith/letmein/m3u")
        }
        val vm = f.vm()
        vm.updatePlaylist(1)
        val text = (vm.state.value.playlists.single().op as PlaylistOp.Failed).message.en()!!
        assertEquals("The server returned an error (403).", text)
        assertFalse("johnsmith" in text || "letmein" in text)
    }

    @Test fun epgSuccessWithPartialFailureAppendsMessage() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.statuses.value = mapOf(
            1L to EpgStatusEntity(1, Instant.parse("2026-11-07T21:05:00Z"), 42, ok = true, message = "(1 of 2 guide sources failed)"),
        )
        val vm = f.vm()
        assertEquals(
            "EPG is successfully updated for 42 channels on 7/11/26 9:05 PM (1 of 2 guide sources failed)",
            vm.state.value.epg.single().statusText.en(),
        )
        assertFalse(vm.state.value.epg.single().statusIsError)
    }

    @Test fun updateEpgShowsProgressThenStoredStatus() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val gate = CompletableDeferred<EpgStatusEntity>()
        f.refreshEpg = { _, _ -> gate.await() }
        val vm = f.vm()
        vm.updateEpg(1)
        assertEquals(listOf(1L), f.epgRefreshes)
        assertTrue(vm.state.value.epg.single().updating)
        assertEquals("Updating guide…", vm.state.value.epg.single().statusText.en())
        val done = EpgStatusEntity(1, Instant.parse("2026-01-02T03:04:00Z"), 7, ok = true, message = null)
        f.statuses.value = mapOf(1L to done)
        gate.complete(done)
        assertFalse(vm.state.value.epg.single().updating)
        assertEquals("EPG is successfully updated for 7 channels on 2/1/26 3:04 AM", vm.state.value.epg.single().statusText.en())
    }

    @Test fun accountRowsShowWhatIsKnown() = runTest {
        val f = Fakes(listOf(playlist(1, type = PlaylistType.XTREAM), playlist(2, type = PlaylistType.XTREAM)))
        f.playlists.update { l ->
            l.map {
                if (it.id == 1L) {
                    it.copy(accountStatus = "Active", accountExpiresAt = Instant.parse("2030-03-04T10:00:00Z"), accountMaxConnections = 2)
                } else it
            }
        }
        val rows = f.vm().state.value.playlists.associateBy { it.id }
        assertEquals(listOf("Account" to "Active", "Expires" to "4 Mar 2030", "Connections" to "2"), rows.getValue(1).accountRows.en())
        assertEquals(emptyList<Pair<String, String>>(), rows.getValue(2).accountRows.en())
    }

    @Test fun unlimitedShowsNever() = runTest {
        val f = Fakes(listOf(playlist(1, type = PlaylistType.STALKER)))
        f.playlists.update { l -> l.map { it.copy(accountStatus = "Active", accountExpiresAt = NEVER_EXPIRES) } }
        assertEquals(listOf("Account" to "Active", "Expires" to "Never"), f.vm().state.value.playlists.single().accountRows.en())
    }

    @Test fun m3uPlaylistShowsNoAccountRows() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.playlists.update { l -> l.map { it.copy(accountStatus = "Active", accountMaxConnections = 2) } }
        assertEquals(emptyList<Pair<String, String>>(), f.vm().state.value.playlists.single().accountRows.en())
    }

    @Test fun channelCountShown() = runTest {
        val f = Fakes(listOf(playlist(1, name = "Home")))
        f.counts.value = mapOf(1L to 1234)
        val vm = f.vm()
        val row = vm.state.value.playlists.single()
        assertEquals("Home", row.name)
        assertTrue(row.secondaryText.en(), row.secondaryText.en()!!.startsWith("1,234 channels · "))
    }

    @Test fun optionsReflectStore() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        assertEquals(AppSettings(), vm.state.value.options)
        f.settings.value = AppSettings(epgUpdateHours = 6)
        assertEquals(6, vm.state.value.options.epgUpdateHours)
    }

    @Test fun setOptionWritesThroughStore() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setOption { it.copy(confirmExit = false) }
        assertFalse(f.settings.value.confirmExit)
        assertFalse(vm.state.value.options.confirmExit)
    }

    @Test fun intervalAndDaysText() {
        assertEquals("Off", intervalText(EnglishTexts, 0))
        assertEquals("Every 12 hours", intervalText(EnglishTexts, 12))
        assertEquals("None", pastDaysText(EnglishTexts, 0))
        assertEquals("1 day", pastDaysText(EnglishTexts, 1))
        assertEquals("Automatic", pastDaysText(EnglishTexts, AUTO_PAST_DAYS))
        assertEquals("5 days", pastDaysText(EnglishTexts, 5))
        assertEquals("On", onOff(EnglishTexts, true))
        assertEquals("Off", onOff(EnglishTexts, false))
    }

    @Test fun clearEpgNeedsConfirmation() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.requestClearEpg()
        assertTrue(vm.state.value.confirmClearEpg)
        assertEquals(0, f.clears)
        vm.confirmClearEpg()
        assertEquals(1, f.clears)
        assertFalse(vm.state.value.confirmClearEpg)
        assertTrue(vm.state.value.epgCleared)
    }

    @Test fun cancelClearEpgDoesNothing() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.requestClearEpg()
        vm.cancelClearEpg()
        assertFalse(vm.state.value.confirmClearEpg)
        assertFalse(vm.state.value.epgCleared)
        assertEquals(0, f.clears)
    }

    @Test fun playlistUpdateChainsEpgWhenOptionOn() = runTest {
        // refreshPlaylist is RefreshCoordinator.refreshPlaylist(chainEpg = false): the VM always
        // updates the guide after a manual update (no recent-skip) and shows its progress.
        val f = Fakes(listOf(playlist(1)))
        val gate = CompletableDeferred<EpgStatusEntity>()
        f.refreshEpg = { _, _ -> gate.await() }
        val vm = f.vm()
        vm.updatePlaylist(1)
        assertEquals(listOf(1L), f.playlistRefreshes)
        assertEquals(listOf(1L), f.epgRefreshes)
        assertTrue(vm.state.value.epg.single().updating)
        assertEquals("Updating guide…", vm.state.value.epg.single().statusText.en())
        gate.complete(EpgStatusEntity(1, Instant.EPOCH, 0, ok = true, message = null))
    }

    @Test fun playlistUpdateDoesNotChainEpgWhenOff() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.settings.value = AppSettings(epgUpdateOnPlaylistChange = false)
        val vm = f.vm()
        vm.updatePlaylist(1)
        assertTrue(f.epgRefreshes.isEmpty())
    }

    @Test fun turnedOffPlaylistUpdateDoesNotChainEpg() = runTest {
        // A manual update of a turned-off playlist works, but its guide isn't updated.
        val f = Fakes(listOf(playlist(1).copy(enabled = false)))
        val vm = f.vm()
        vm.updatePlaylist(1)
        assertEquals(listOf(1L), f.playlistRefreshes)
        assertTrue(f.epgRefreshes.isEmpty())
    }

    @Test fun failedPlaylistUpdateDoesNotChainEpg() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.refreshPlaylist = { _, _ -> ImportResult.Failure(ImportError.Unexpected, "") }
        val vm = f.vm()
        vm.updatePlaylist(1)
        assertTrue(f.epgRefreshes.isEmpty())
    }

    // --- Playing playlist, update all and interval choices ---

    @Test fun disablingPlayingPlaylistStopsPlayback() = runTest {
        val f = Fakes(listOf(playlist(1), playlist(2)))
        f.playing.value = 2
        val vm = f.vm()
        vm.setEnabled(2, false)
        assertEquals(1, f.stops)
        assertEquals(listOf(2L to false), f.enabledSet)
        // Playback stops before the playlist is turned off.
        assertEquals(listOf("stop", "enabled:2=false"), f.events)
    }

    @Test fun disablingOtherPlaylistKeepsPlayback() = runTest {
        val f = Fakes(listOf(playlist(1), playlist(2)))
        f.playing.value = 1
        val vm = f.vm()
        vm.setEnabled(2, false)
        vm.setEnabled(1, true)
        assertEquals(0, f.stops)
        assertEquals(listOf(2L to false, 1L to true), f.enabledSet)
    }

    @Test fun updateAllCallsCoordinatorAndShowsProgress() = runTest {
        val f = Fakes(listOf(playlist(1, name = "Home"), playlist(2, name = "Sport")))
        val gate = CompletableDeferred<Unit>()
        var report: (Long, Int) -> Unit = { _, _ -> }
        f.refreshAll = { p ->
            report = p
            gate.await()
            mapOf(1L to ImportResult.Success(1, 1360), 2L to ImportResult.Failure(ImportError.AuthFailed, "raw http://x/u/p"))
        }
        val vm = f.vm()
        vm.updateAll()
        assertEquals(1, f.refreshAllCalls)
        assertTrue(vm.state.value.updatingAll)
        report(1, 250)
        assertEquals("Updating Home… 250 channels", vm.state.value.updateAllText.en())
        report(2, 1360)
        assertEquals("Updating Sport… 1,360 channels", vm.state.value.updateAllText.en())
        vm.updateAll() // ignored while running
        assertEquals(1, f.refreshAllCalls)
        gate.complete(Unit)
        assertFalse(vm.state.value.updatingAll)
        assertNull(vm.state.value.updateAllText.en())
        val rows = vm.state.value.playlists
        assertEquals(PlaylistOp.Updated(1360), rows[0].op)
        assertEquals(PlaylistOp.Failed(knownMessage("The server rejected the username or password.")), rows[1].op)
        // The coordinator chains the EPG itself; the VM must not add a second refresh.
        assertTrue(f.epgRefreshes.isEmpty())
    }

    @Test fun intervalChoicesStartWithSameAsDefault() {
        val choices = playlistIntervalChoices(EnglishTexts, AppSettings())
        assertEquals("Same as default (Every 24 hours)", choices.first().second)
        assertNull(choices.first().first)
        assertEquals(listOf<Int?>(null) + AppSettings.INTERVAL_HOURS, choices.map { it.first })
        assertEquals("Off", choices[1].second)
        val onStart = playlistOnStartChoices(EnglishTexts, AppSettings(playlistUpdateOnStart = false))
        assertEquals(listOf("Same as default (Off)", "On", "Off"), onStart.map { it.second })
        assertEquals(listOf(null, true, false), onStart.map { it.first })
    }

    @Test fun pickingSameAsDefaultStoresNull() = runTest {
        val p = playlist(1).copy(updateHours = 6, updateOnStart = false)
        val f = Fakes(listOf(p))
        val vm = f.vm()
        vm.setPlaylistInterval(1, null)
        assertEquals(Triple(1L, null, false), f.optionsSet.last())
        vm.setPlaylistOnStart(1, null)
        // Each pick keeps the other option's stored value (the fake doesn't write back).
        assertEquals(Triple(1L, 6, null), f.optionsSet.last())
        vm.setPlaylistInterval(1, 0)
        assertEquals(Triple(1L, 0, false), f.optionsSet.last())
    }

    @Test fun playlistUserAgentBlankStoredAsNull() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setPlaylistUserAgent(1, "  VLC/3.0  ")
        vm.setPlaylistUserAgent(1, "   ")
        assertEquals(listOf(1L to "VLC/3.0", 1L to null), f.uaSet)
        assertEquals("Default", userAgentText(EnglishTexts, null))
        assertEquals("VLC/3.0", userAgentText(EnglishTexts, "VLC/3.0"))
    }

    @Test fun nonAsciiUserAgentIsNotSaved() = runTest {
        // The dialog's Save is disabled for it (UserAgents.isAcceptable); the VM refuses it too.
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setPlaylistUserAgent(1, "Café/1.0")
        vm.setGeneralUserAgent("Café/1.0")
        assertTrue(f.uaSet.isEmpty())
        assertNull(f.settings.value.userAgent)
    }

    @Test fun generalUserAgentBlankClears() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setGeneralUserAgent(" Kodi/20 ")
        assertEquals("Kodi/20", f.settings.value.userAgent)
        vm.setGeneralUserAgent(" ")
        assertNull(f.settings.value.userAgent)
        assertEquals("Default (Loophole/1.2.3)", generalUserAgentText(EnglishTexts, null, "1.2.3"))
        assertEquals("Kodi/20", generalUserAgentText(EnglishTexts, "Kodi/20", "1.2.3"))
    }

    @Test fun udpProxyInvalidShowsHintAndIsNotSaved() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.settings.value = AppSettings(udpProxy = "10.0.0.1:4022")
        val vm = f.vm()
        vm.setUdpProxy("not a proxy")
        assertEquals("Use the form 192.168.1.1:4022", vm.state.value.udpProxyError?.resolve(EnglishTexts))
        assertEquals("10.0.0.1:4022", f.settings.value.udpProxy)
        vm.setUdpProxy("")
        assertNull(f.settings.value.udpProxy)
        assertNull(vm.state.value.udpProxyError)
    }

    @Test fun udpProxyNormalisedOnSave() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setUdpProxy("http://192.168.1.1:4022/")
        assertEquals("192.168.1.1:4022", f.settings.value.udpProxy)
        assertNull(vm.state.value.udpProxyError)
    }

    @Test fun epgSourcesListedAddAndRemove() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.sources.value = mapOf(1L to listOf(EpgSourceEntity(5, 1, "http://example.test/migrated.xml", 0)))
        val vm = f.vm()
        assertEquals(listOf("http://example.test/migrated.xml"), vm.state.value.epg.single().sources.map { it.url })
        vm.addEpgSource(1, "  http://example.test/two.xml ")
        vm.addEpgSource(1, "   ") // blank never deletes and never adds
        assertEquals(
            listOf("http://example.test/migrated.xml", "http://example.test/two.xml"),
            vm.state.value.epg.single().sources.map { it.url },
        )
        vm.requestRemoveEpgSource(5)
        vm.confirmRemoveEpgSource()
        assertEquals(listOf(5L), f.removedSources)
        assertEquals(listOf("http://example.test/two.xml"), vm.state.value.epg.single().sources.map { it.url })
    }

    @Test fun turningOffOwnGuide() = runTest {
        val f = Fakes(
            listOf(
                playlist(1, epgUrls = "http://example.test/own.xml"),
                playlist(2, type = PlaylistType.M3U_FILE, url = "/sdcard/Download/a.m3u"),
                playlist(3, type = PlaylistType.M3U_FILE, url = "/sdcard/Download/b.m3u", epgUrls = "http://example.test/b.xml"),
            ),
        )
        val vm = f.vm()
        val epg = vm.state.value.epg
        assertEquals(listOf(true, false, true), epg.map { it.showOwnGuide })
        assertTrue(epg[0].useOwnGuide)
        assertEquals(listOf("http://example.test/own.xml"), epg[0].ownGuide)
        vm.setUseOwnGuide(1, false)
        assertEquals(listOf(1L to false), f.useSourceSet)
        assertFalse(vm.state.value.epg[0].useOwnGuide)
    }

    @Test fun renameBlankIgnored() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.rename(1, "   ")
        vm.rename(1, "  Living room ")
        assertEquals(listOf(1L to "Living room"), f.renamed)
    }

    @Test fun rowSecondaryText() = runTest {
        val f = Fakes(
            listOf(
                playlist(1, lastRefreshedAt = Instant.parse("2026-11-09T14:05:00Z")),
                playlist(2, enabled = false),
                playlist(3, lastRefreshedAt = Instant.parse("2026-11-09T14:05:00Z"), lastError = "Server returned HTTP 500 for http://h/u/p"),
                playlist(4, lastError = "Couldn't open the file. Using the copy from 9 Nov."),
            ),
        )
        f.counts.value = mapOf(1L to 1360, 2L to 1, 3L to 0, 4L to 12)
        val vm = f.vm()
        val rows = vm.state.value.playlists
        assertEquals("1,360 channels · On · Updated 9 Nov 14:05", rows[0].secondaryText.en())
        assertEquals("1 channel · Off · Not updated yet", rows[1].secondaryText.en())
        // A failed edit or update (e.g. a type change) is never shown as a success; raw text never shows.
        assertEquals("0 channels · On · Last update failed", rows[2].secondaryText.en())
        assertEquals("12 channels · On · Couldn't open the file. Using the copy from 9 Nov.", rows[3].secondaryText.en())
    }

    @Test fun rowSecondaryShowsSessionProgressAndFailure() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.counts.value = mapOf(1L to 3)
        val gate = CompletableDeferred<ImportResult>()
        var report: (Int) -> Unit = {}
        f.refreshPlaylist = { _, p -> report = p; gate.await() }
        val vm = f.vm()
        vm.updatePlaylist(1)
        report(2500)
        assertEquals("3 channels · On · Updating… 2,500 channels", vm.state.value.playlists.single().secondaryText.en())
        gate.complete(ImportResult.Failure(ImportError.Unreachable, "raw"))
        assertEquals(
            "3 channels · On · Couldn't reach the server. Check the address and your internet connection.",
            vm.state.value.playlists.single().secondaryText.en(),
        )
    }

    @Test fun pagesSurviveSaveAndRestore() {
        val pages = listOf(
            SettingsPage.Sections, SettingsPage.General, SettingsPage.Playlists, SettingsPage.Playlist(7),
            SettingsPage.Editor(42), SettingsPage.Epg, SettingsPage.Playback, SettingsPage.About,
        )
        for (p in pages) assertEquals(p, SettingsPage.fromKey(p.key))
        assertEquals("playlist:7", SettingsPage.Playlist(7).key)
        assertEquals(SettingsPage.Sections, SettingsPage.fromKey("nonsense"))
        assertEquals(SettingsPage.Sections, SettingsPage.fromKey("playlist:x"))
    }

    // --- Guide link removal and portal error copy ---

    @Test fun removingGuideLinkAsksFirst() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.sources.value = mapOf(1L to listOf(EpgSourceEntity(5, 1, "http://example.test/migrated.xml", 0)))
        val vm = f.vm()
        vm.requestRemoveEpgSource(5)
        assertEquals(EpgSourceUi(5, "http://example.test/migrated.xml"), vm.state.value.confirmRemoveSource)
        assertTrue(f.removedSources.isEmpty())
        vm.cancelRemoveEpgSource()
        assertNull(vm.state.value.confirmRemoveSource)
        assertTrue(f.removedSources.isEmpty())
        vm.confirmRemoveEpgSource() // nothing pending: ignored
        assertTrue(f.removedSources.isEmpty())
        vm.requestRemoveEpgSource(5)
        vm.confirmRemoveEpgSource()
        assertEquals(listOf(5L), f.removedSources)
        assertNull(vm.state.value.confirmRemoveSource)
        assertTrue(vm.state.value.epg.single().sources.isEmpty())
    }

    @Test fun unknownSourceIdDoesNotAsk() = runTest {
        val vm = Fakes(listOf(playlist(1))).vm()
        vm.requestRemoveEpgSource(99)
        assertNull(vm.state.value.confirmRemoveSource)
    }

    @Test fun portalFailureShowsPortalCopy() = runTest {
        val f = Fakes(listOf(playlist(1, type = PlaylistType.STALKER), playlist(2)))
        f.refreshPlaylist = { id, _ ->
            if (id == 1L) ImportResult.Failure(ImportError.AuthFailed, "The portal refused this MAC address or login.")
            else ImportResult.Failure(ImportError.AuthFailed, "raw http://h/u/p")
        }
        val vm = f.vm()
        vm.updatePlaylist(1)
        vm.updatePlaylist(2)
        val rows = vm.state.value.playlists
        assertEquals(PlaylistOp.Failed(knownMessage("The portal refused this MAC address or login.")), rows[0].op)
        assertEquals(PlaylistOp.Failed(knownMessage("The server rejected the username or password.")), rows[1].op)
    }

    @Test fun storedPortalErrorShownAsIs() = runTest {
        val f = Fakes(listOf(playlist(1, type = PlaylistType.STALKER, lastError = "Couldn't reach the portal.")))
        f.counts.value = mapOf(1L to 2)
        val row = f.vm().state.value.playlists.single()
        assertEquals("2 channels · On · Couldn't reach the portal.", row.secondaryText.en())
        assertTrue(row.statusIsError)
    }

    @Test fun statusIsErrorForStoredAndSessionFailuresOnly() = runTest {
        val f = Fakes(
            listOf(
                playlist(1, lastRefreshedAt = Instant.parse("2026-11-09T14:05:00Z")),
                playlist(2, lastError = "Server returned HTTP 500"),
                playlist(3, lastError = "Couldn't open the file. Using the copy from 9 Nov."),
                playlist(4),
            ),
        )
        f.refreshPlaylist = { _, _ -> ImportResult.Failure(ImportError.Unreachable, "") }
        val vm = f.vm()
        assertEquals(listOf(false, true, false, false), vm.state.value.playlists.map { it.statusIsError })
        vm.updatePlaylist(4)
        assertTrue(vm.state.value.playlists[3].statusIsError)
    }

    @Test fun updateAllThatThrowsRestoresRows() = runTest {
        val f = Fakes(listOf(playlist(1, lastRefreshedAt = Instant.parse("2026-11-09T14:05:00Z"))))
        f.refreshAll = { p -> p(1, 40); error("boom http://h/u/p") }
        val vm = f.vm()
        vm.updateAll()
        val ui = vm.state.value
        assertFalse(ui.updatingAll)
        assertNull(ui.updateAllText.en())
        assertEquals(PlaylistOp.Idle, ui.playlists.single().op)
        assertTrue(ui.playlists.single().statusText.en(), ui.playlists.single().statusText.en()!!.startsWith("Updated "))
    }

    @Test fun udpProxyErrorClearedOnRequest() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setUdpProxy("not a proxy")
        assertEquals(UiText.Res(R.string.settings_general_udp_proxy_invalid), vm.state.value.udpProxyError)
        vm.clearUdpProxyError()
        assertNull(vm.state.value.udpProxyError)
    }

    // --- Playback page ---

    @Test fun playbackSectionEnabledAndKeyed() {
        assertEquals(SettingsPage.Playback, SettingsPage.fromKey("playback"))
        assertEquals("playback", SettingsPage.Playback.key)
        assertFalse("Playback" in DISABLED_SECTIONS.map { EnglishTexts.get(it) })
    }

    @Test fun setAppearancePersists() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setAppearance { it.copy(theme = io.github.loopholetv.data.settings.AppTheme.LIGHT, showNumbers = false) }
        val a = f.settings.value.appearance
        assertEquals(io.github.loopholetv.data.settings.AppTheme.LIGHT, a.theme)
        assertFalse(a.showNumbers)
        assertEquals(
            io.github.loopholetv.data.settings.AppearanceSettings(
                theme = io.github.loopholetv.data.settings.AppTheme.LIGHT, showNumbers = false,
            ),
            a,
        )
        assertEquals(a, vm.state.value.options.appearance)
    }

    @Test fun pickingBufferWritesPreset() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setPlayback { it.copy(bufferPreset = BufferPreset.LARGE) }
        assertEquals(BufferPreset.LARGE, f.settings.value.playback.bufferPreset)
        assertEquals(BufferPreset.LARGE, vm.state.value.options.playback.bufferPreset)
        // Other settings are untouched.
        assertEquals(AppSettings().copy(playback = PlaybackSettings(bufferPreset = BufferPreset.LARGE)), f.settings.value)
    }

    @Test fun subtitleLanguageOffStoresNull() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        val choices = subtitleLanguageChoices(EnglishTexts)
        vm.setPlayback { it.copy(subtitleLanguage = choices.first { c -> c.second == "German" }.first) }
        assertEquals("de", f.settings.value.playback.subtitleLanguage)
        vm.setPlayback { it.copy(subtitleLanguage = choices.first().first) }
        assertNull(f.settings.value.playback.subtitleLanguage)
    }

    @Test fun playbackPageTogglesAutoPlayNext() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        assertTrue(f.settings.value.playback.autoPlayNext)
        vm.setPlayback { it.copy(autoPlayNext = !it.autoPlayNext) }
        assertFalse(f.settings.value.playback.autoPlayNext)
        vm.setPlayback { it.copy(autoPlayNext = !it.autoPlayNext) }
        assertTrue(f.settings.value.playback.autoPlayNext)
    }

    @Test fun togglesWriteThrough() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setPlayback { it.copy(autoFrameRate = !it.autoFrameRate) }
        vm.setPlayback { it.copy(preferSurround = !it.preferSurround) }
        vm.setPlayback { it.copy(decodeDtsToPcm = !it.decodeDtsToPcm) }
        vm.setPlayback { it.copy(tunneling = !it.tunneling) }
        vm.setPlayback { it.copy(pipOnHome = !it.pipOnHome) }
        val p = f.settings.value.playback
        assertTrue(p.autoFrameRate)
        assertFalse(p.preferSurround)
        assertTrue(p.decodeDtsToPcm)
        assertTrue(p.tunneling)
        assertTrue(p.pipOnHome)
        vm.setPlayback { it.copy(tunneling = !it.tunneling) }
        assertFalse(f.settings.value.playback.tunneling)
    }

    @Test fun pipSupportComesFromTheDevice() {
        val f = Fakes(listOf(playlist(1)))
        assertFalse(f.vm().pipSupported)
        assertTrue(f.vm(pipSupported = true).pipSupported)
    }

    @Test fun choiceTextFallsBackForUnknownValues() {
        val intervals = playlistIntervalChoices(EnglishTexts, AppSettings())
        assertEquals("Every 7 hours", choiceText(intervals, 7) { intervalText(EnglishTexts, it ?: 0) })
        assertEquals("Off", choiceText(intervals, 0) { intervalText(EnglishTexts, it ?: 0) })
    }

    // --- Remote control page ---

    @Test fun remoteSectionEnabled() {
        assertEquals(listOf("Other"), DISABLED_SECTIONS.map { EnglishTexts.get(it) })
        assertEquals(SettingsPage.Remote, SettingsPage.fromKey("remote"))
        assertEquals(SettingsPage.RemoteButtons(BindingContext.GUIDE), SettingsPage.fromKey("remoteButtons:guide"))
        assertEquals(SettingsPage.Sections, SettingsPage.fromKey("remoteButtons:other"))
    }

    @Test fun remoteTogglesPersist() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setRemote { it.copy(leftRewindsLive = true) }
        assertTrue(f.settings.value.remote.leftRewindsLive)
        assertTrue(vm.state.value.options.remote.leftRewindsLive)
    }

    @Test fun captureRejectsArrowsAndAcceptsRed() = runTest {
        val vm = Fakes(listOf(playlist(1))).vm()
        assertFalse(vm.captureKey(BindingContext.PLAYER, KeyEvent.KEYCODE_DPAD_LEFT))
        assertFalse(vm.captureKey(BindingContext.GUIDE, KeyEvent.KEYCODE_BACK))
        assertTrue(vm.captureKey(BindingContext.PLAYER, KeyEvent.KEYCODE_PROG_RED))
    }

    @Test fun nothingOnDefaultKeyIsOverride() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setBinding(KeyEvent.KEYCODE_MEDIA_REWIND, PlayerAction.NONE)
        assertEquals(PlayerAction.NONE, f.settings.value.remote.bindings.player(KeyEvent.KEYCODE_MEDIA_REWIND))
        vm.requestResetBindings()
        vm.confirmResetBindings()
        assertEquals(KeyBindings.DEFAULT, f.settings.value.remote.bindings)
    }

    @Test fun nothingOnAddedKeyRemovesIt() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setBinding(KeyEvent.KEYCODE_PROG_RED, PlayerAction.FAVOURITE)
        vm.setBinding(KeyEvent.KEYCODE_PROG_RED, GuideAction.SEARCH)
        assertEquals(PlayerAction.FAVOURITE, f.settings.value.remote.bindings.player(KeyEvent.KEYCODE_PROG_RED))
        assertEquals(GuideAction.SEARCH, f.settings.value.remote.bindings.guide(KeyEvent.KEYCODE_PROG_RED))
        vm.setBinding(KeyEvent.KEYCODE_PROG_RED, PlayerAction.NONE)
        vm.setBinding(KeyEvent.KEYCODE_PROG_RED, GuideAction.NONE)
        assertEquals(KeyBindings.DEFAULT, f.settings.value.remote.bindings)
    }

    @Test fun resetAsksFirst() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        vm.setBinding(KeyEvent.KEYCODE_PROG_RED, PlayerAction.FAVOURITE)
        vm.requestResetBindings()
        assertTrue(vm.resetPrompt.value)
        assertEquals(PlayerAction.FAVOURITE, f.settings.value.remote.bindings.player(KeyEvent.KEYCODE_PROG_RED))
        vm.cancelResetBindings()
        assertFalse(vm.resetPrompt.value)
        assertEquals(PlayerAction.FAVOURITE, f.settings.value.remote.bindings.player(KeyEvent.KEYCODE_PROG_RED))
        vm.requestResetBindings()
        vm.confirmResetBindings()
        assertFalse(vm.resetPrompt.value)
        assertEquals(KeyBindings.DEFAULT, f.settings.value.remote.bindings)
    }

    @Test fun automaticPastDaysFollowsArchive() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.maxCatchupDays = 5
        assertEquals(5, f.vm().state.value.automaticPastDays)
        f.maxCatchupDays = 30
        assertEquals(7, f.vm().state.value.automaticPastDays)
        f.maxCatchupDays = null
        assertEquals(0, f.vm().state.value.automaticPastDays)
    }

    @Test fun setTvNameUpdatesUi() = runTest {
        val f = Fakes(emptyList())
        val vm = f.vm()
        vm.setTvName("  Lounge ")
        assertEquals("Lounge", f.settings.value.castTvName)
        assertEquals("Lounge", vm.state.value.tvName)
        vm.setTvName("  ")
        assertNull(f.settings.value.castTvName)
    }

    @Test fun tvNameFallsBackToDefault() = runTest {
        val f = Fakes(emptyList())
        val vm = f.vm()
        assertEquals("Default TV", vm.state.value.tvName)
    }

    @Test fun storedTvNameSurvivesColdStart() = runTest {
        val f = Fakes(emptyList())
        f.settings.value = AppSettings(castTvName = "Den")
        assertEquals("Den", f.vm().state.value.tvName)
    }

    @Test fun phoneJobShowsUpdatingOnItsRow() = runTest {
        val f = Fakes(listOf(playlist(1), playlist(2)))
        val vm = f.vm()
        f.phoneJob.value = PhoneJob(1, PhoneJobKind.REFRESH, 2, "List 2", PhoneJobPhase.LoadingChannels(250))
        assertEquals(PlaylistOp.Idle, vm.state.value.playlists[0].op)
        assertEquals(PlaylistOp.Updating(250), vm.state.value.playlists[1].op)
        assertEquals("Updating… 250 channels", vm.state.value.playlists[1].statusText.en())
        // Busy while the phone's load runs: no delete meanwhile.
        vm.requestDelete(2)
        assertNull(vm.state.value.confirmDelete)
        f.phoneJob.value = f.phoneJob.value!!.copy(phase = PhoneJobPhase.LoadingGuide(10))
        assertEquals(PlaylistOp.Updating(3), vm.state.value.playlists[1].op)
        f.phoneJob.value = f.phoneJob.value!!.copy(phase = PhoneJobPhase.Done(2))
        assertEquals(PlaylistOp.Idle, vm.state.value.playlists[1].op)
    }

    @Test fun phoneAddShowsUpdatingOnceItHasItsPlaylist() = runTest {
        val f = Fakes(listOf(playlist(1)))
        val vm = f.vm()
        f.phoneJob.value = PhoneJob(1, PhoneJobKind.ADD, null, "New", PhoneJobPhase.LoadingChannels(0))
        assertEquals(PlaylistOp.Idle, vm.state.value.playlists.single().op)
        f.playlists.value = listOf(playlist(1), playlist(7))
        f.phoneJob.value = f.phoneJob.value!!.copy(playlistId = 7, phase = PhoneJobPhase.LoadingChannels(40))
        assertEquals(PlaylistOp.Updating(40), vm.state.value.playlists[1].op)
    }

    @Test fun forgetPairedPhonesClearsCount() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.pairedPhones.value = 2
        val vm = f.vm()
        assertEquals(2, vm.state.value.pairedPhones)
        assertEquals("2 phones paired", pairedPhonesText(EnglishTexts, 2))
        assertEquals("1 phone paired", pairedPhonesText(EnglishTexts, 1))
        assertEquals("No phones paired", pairedPhonesText(EnglishTexts, 0))
        vm.requestForgetPhones()
        assertTrue(vm.forgetPhonesPrompt.value)
        vm.cancelForgetPhones()
        assertFalse(vm.forgetPhonesPrompt.value)
        assertEquals(2, vm.state.value.pairedPhones)
        vm.requestForgetPhones()
        vm.confirmForgetPhones()
        assertFalse(vm.forgetPhonesPrompt.value)
        assertEquals(0, vm.state.value.pairedPhones)
        // Nothing to forget: no question.
        vm.requestForgetPhones()
        assertFalse(vm.forgetPhonesPrompt.value)
    }

    @Test fun forgetPairedPhonesFailureShowsOnTheRow() = runTest {
        val f = Fakes(listOf(playlist(1)))
        f.pairedPhones.value = 2
        f.forgetPhones = { throw java.io.IOException("disk full") }
        val vm = f.vm()
        assertNull(vm.state.value.forgetPhonesError)
        vm.requestForgetPhones()
        vm.confirmForgetPhones()
        assertEquals("Couldn't forget paired phones. Try again.", vm.state.value.forgetPhonesError?.resolve(EnglishTexts))
        assertEquals(2, vm.state.value.pairedPhones)
        // Trying again and succeeding clears the error.
        f.forgetPhones = { f.pairedPhones.value = 0 }
        vm.requestForgetPhones()
        vm.confirmForgetPhones()
        assertNull(vm.state.value.forgetPhonesError)
        assertEquals(0, vm.state.value.pairedPhones)
    }
}

private fun UiText?.en(): String? = this?.resolve(EnglishTexts)

private fun List<Pair<UiText, UiText>>.en(): List<Pair<String, String>> = map { it.first.resolve(EnglishTexts) to it.second.resolve(EnglishTexts) }
