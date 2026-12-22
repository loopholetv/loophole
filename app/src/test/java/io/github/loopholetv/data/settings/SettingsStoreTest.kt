package io.github.loopholetv.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.loopholetv.phone.PairedPhone
import io.github.loopholetv.record.storage.StorageKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun dataStore(
        scope: CoroutineScope,
        file: File = File(tmp.root, "settings.preferences_pb"),
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
    ) { file }

    @Test
    fun defaultsWhenEmpty() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(AppSettings(), store.current())
    }

    @Test
    fun openOnSettingsRoundTripDefaultOff() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertFalse(store.current().openOnBoot)
        assertFalse(store.current().openOnWake)
        store.update { it.copy(openOnBoot = true) }
        assertEquals(true to false, store.current().let { it.openOnBoot to it.openOnWake })
        store.update { it.copy(openOnWake = true, openOnBoot = false) }
        assertEquals(false to true, store.current().let { it.openOnBoot to it.openOnWake })
    }

    @Test
    fun remoteDefaults() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(RemoteSettings(), store.current().remote)
        assertEquals(AUTO_PAST_DAYS, store.current().epgPastDays)
    }

    @Test
    fun settingsSaveWithUntouchedButtonsWritesNoBindings() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        store.update { it.copy(confirmExit = !it.confirmExit) }
        val key = stringPreferencesKey("key_bindings")
        assertEquals(null, ds.data.first()[key])
    }

    @Test
    fun resettingButtonsRemovesStoredBindings() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        val key = stringPreferencesKey("key_bindings")
        val custom = KeyBindings(player = mapOf(183 to PlayerAction.FAVOURITE), guide = emptyMap())
        store.update { it.copy(remote = it.remote.copy(bindings = custom)) }
        assertEquals(true, ds.data.first()[key] != null)
        assertEquals(custom, store.current().remote.bindings)
        store.update { it.copy(remote = it.remote.copy(bindings = KeyBindings.DEFAULT)) }
        assertEquals(null, ds.data.first()[key])
        assertEquals(KeyBindings.DEFAULT, store.current().remote.bindings)
    }

    @Test
    fun remoteRoundTrip() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val remote = RemoteSettings(
            mediaKeysSeek = false,
            rwRewindsLive = false,
            leftRightSeek = false,
            leftRewindsLive = true,
            bindings = KeyBindings(
                player = mapOf(183 to PlayerAction.FAVOURITE, 89 to PlayerAction.NONE),
                guide = mapOf(184 to GuideAction.NOW),
            ),
        )
        store.update { it.copy(remote = remote) }
        assertEquals(remote, store.current().remote)
    }

    @Test
    fun pastDaysZeroBecomesAutoOnce() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit { it[intPreferencesKey("epg_past_days")] = 0 }
        val store = SettingsStore(ds)
        assertEquals(AUTO_PAST_DAYS, store.current().epgPastDays)
        store.update { it.copy(epgPastDays = 0) }
        assertEquals(0, store.current().epgPastDays)
    }

    @Test
    fun updateBeforeFirstReadKeepsChosenZero() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit { it[intPreferencesKey("epg_past_days")] = 0 }
        SettingsStore(ds).update { it.copy(epgPastDays = 0) }
        assertEquals(0, SettingsStore(ds).current().epgPastDays)
        assertEquals(true, ds.data.first()[androidx.datastore.preferences.core.booleanPreferencesKey("epg_past_days_auto_applied")])
    }

    @Test
    fun pastDaysOtherValueKept() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit { it[intPreferencesKey("epg_past_days")] = 3 }
        val store = SettingsStore(ds)
        assertEquals(3, store.current().epgPastDays)
        assertEquals(true, ds.data.first()[androidx.datastore.preferences.core.booleanPreferencesKey("epg_past_days_auto_applied")])
        store.update { it.copy(epgPastDays = 0) }
        assertEquals(0, store.current().epgPastDays)
    }

    @Test
    fun updateRoundTripsEveryField() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val changed = AppSettings(
            playlistUpdateHours = 6,
            playlistUpdateOnStart = false,
            epgUpdateHours = 48,
            epgUpdateOnStart = false,
            epgUpdateOnPlaylistChange = false,
            epgPastDays = 7,
            epgStoreDescriptions = false,
            lastChannelOnStart = true,
            confirmExit = false,
            checkForUpdates = false,
            lastGuideScope = "group:42",
        )
        store.update { changed }
        assertEquals(changed, store.current())
    }

    @Test
    fun activeProfileAndKidsAtExitRoundTripWithDefaults() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals("main", store.current().activeProfile)
        assertFalse(store.current().kidsAtExit)
        store.update { it.copy(activeProfile = "0123456789abcdef", kidsAtExit = true) }
        assertEquals("0123456789abcdef", store.current().activeProfile)
        assertEquals(true, store.current().kidsAtExit)
        assertFalse(store.current().toString().contains("0123456789abcdef"))
    }

    @Test
    fun recordSettingsRoundTrip() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val changed = AppSettings(
            recordStorage = StorageKind.NFS, smbHost = "h", smbShare = "s", smbFolder = "f", smbUser = "u",
            smbPassword = "p", smbDomain = "d", nfsHost = "nh", nfsExport = "/e", nfsFolder = "nf",
            usbTreeUri = "content://t", reminderLeadMin = 5, reminderAutoSwitch = true, padBeforeMin = 10, padAfterMin = 30, askedNotifications = true,
        )
        store.update { changed }
        assertEquals(changed, store.current())
    }

    @Test
    fun invalidReminderLeadAndPaddingReadAsDefaults() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit {
            it[intPreferencesKey("reminder_lead_min")] = 3
            it[intPreferencesKey("pad_before_min")] = 4
            it[stringPreferencesKey("record_storage")] = "TAPE"
        }
        val s = SettingsStore(ds).current()
        assertEquals(1, s.reminderLeadMin)
        assertEquals(1, s.padBeforeMin)
        assertEquals(StorageKind.NONE, s.recordStorage)
    }

    @Test
    fun tmdbKeyRoundTripsAndIsNotInToString() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        val key = "0123456789abcdef0123456789abcdef"
        store.update { it.copy(tmdbKey = key) }
        assertEquals(key, store.current().tmdbKey)
        // The persisted name is fixed.
        assertEquals(key, ds.data.first()[stringPreferencesKey("tmdbKey")])
        assertFalse(store.current().toString().contains(key))
        store.update { it.copy(tmdbKey = "") }
        assertEquals("", store.current().tmdbKey)
    }

    @Test
    fun smbPasswordNotInToString() {
        val text = AppSettings(smbPassword = "hunter2-secret", smbUser = "bob").toString()
        assertFalse(text, text.contains("hunter2-secret"))
    }

    @Test
    fun invalidStoredValuesReadAsDefaults() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit {
            it[intPreferencesKey("epg_past_days")] = 4
            it[intPreferencesKey("epg_update_hours")] = -1
            it[intPreferencesKey("playlist_update_hours")] = 5
        }
        val s = SettingsStore(ds).current()
        assertEquals(AUTO_PAST_DAYS, s.epgPastDays)
        assertEquals(12, s.epgUpdateHours)
        assertEquals(24, s.playlistUpdateHours)
    }

    @Test
    fun corruptFileFallsBackToDefaults() = runTest {
        val file = File(tmp.root, "corrupt.preferences_pb")
        file.writeBytes(byteArrayOf(0x7f, 0x01, 0x02, 0x55, 0x13, 0x00, 0x66))
        val store = SettingsStore(dataStore(backgroundScope, file))
        assertEquals(AppSettings(), store.current())
    }

    @Test
    fun concurrentUpdatesBothApply() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        listOf(
            async { store.update { it.copy(confirmExit = false) } },
            async { store.update { it.copy(epgPastDays = 3) } },
        ).awaitAll()
        val s = store.current()
        assertEquals(false, s.confirmExit)
        assertEquals(3, s.epgPastDays)
    }

    @Test
    fun readFailureFallsBackToDefaults() = runTest {
        // A non-corruption IOException (e.g. disk error) must not crash the UI collecting this.
        val failing = kotlinx.coroutines.flow.flow<AppSettings> { throw java.io.IOException("disk") }
        assertEquals(listOf(AppSettings()), failing.orDefaultsOnError().toList())
    }

    @Test
    fun userAgentAndProxyDefaultNullAndRoundTrip() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(null, store.current().userAgent)
        assertEquals(null, store.current().udpProxy)
        store.update { it.copy(userAgent = "VLC/3", udpProxy = "192.168.1.1:4022") }
        assertEquals("VLC/3", store.current().userAgent)
        assertEquals("192.168.1.1:4022", store.current().udpProxy)
        store.update { it.copy(userAgent = null, udpProxy = null) }
        assertEquals(null, store.current().userAgent)
        assertEquals(null, store.current().udpProxy)
    }

    @Test
    fun paddedValuesAreTrimmedOnWriteAndRead() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        store.update { it.copy(userAgent = " VLC ", udpProxy = " h:1 ") }
        assertEquals("VLC", store.current().userAgent)
        assertEquals("h:1", store.current().udpProxy)
        ds.edit { it[androidx.datastore.preferences.core.stringPreferencesKey("user_agent")] = "  X  " }
        assertEquals("X", store.current().userAgent)
    }

    @Test
    fun playbackDefaults() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(PlaybackSettings(), store.current().playback)
    }

    @Test
    fun pauseLiveDefaultsToOffThirtyMinutesOnThisTv() = runTest {
        val p = SettingsStore(dataStore(backgroundScope)).current().playback
        assertEquals(false, p.pauseLive)
        assertEquals(PauseWindow.THIRTY, p.pauseMinutes)
        assertEquals(PauseWhere.TV, p.pauseWhere)
    }

    @Test
    fun anUnknownStoredPauseChoiceFallsBackToTheDefault() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit {
            it[androidx.datastore.preferences.core.stringPreferencesKey("pause_minutes")] = "FORTY"
            it[androidx.datastore.preferences.core.stringPreferencesKey("pause_where")] = "NAS"
        }
        val p = SettingsStore(ds).current().playback
        assertEquals(PauseWindow.THIRTY, p.pauseMinutes)
        assertEquals(PauseWhere.TV, p.pauseWhere)
    }

    @Test
    fun playbackRoundTrip() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val playback = PlaybackSettings(
            bufferPreset = BufferPreset.LARGE,
            videoDecoder = DecoderChoice.SOFTWARE,
            colourMode = ColourMode.STANDARD,
            audioDecoder = DecoderChoice.SOFTWARE,
            autoFrameRate = true,
            preferSurround = false,
            passthrough = Passthrough.OFF,
            decodeDtsToPcm = true,
            tunneling = true,
            audioLanguage = "de",
            subtitleLanguage = "fr",
            audioDelayMs = -350,
            subtitleStyle = SubtitleStyle(
                size = SubtitleSize.EXTRA_LARGE,
                colour = SubtitleColour.YELLOW,
                background = SubtitleBackground.BLACK,
                edge = SubtitleEdge.SHADOW,
            ),
            pipOnHome = true,
            autoPlayNext = false,
            pauseLive = true,
            pauseMinutes = PauseWindow.TWENTY,
            pauseWhere = PauseWhere.USB,
        )
        store.update { it.copy(playback = playback, confirmExit = false) }
        val s = store.current()
        assertEquals(playback, s.playback)
        assertEquals(false, s.confirmExit)

        // Back to defaults: optional languages are removed, not kept.
        store.update { it.copy(playback = PlaybackSettings()) }
        assertEquals(PlaybackSettings(), store.current().playback)
    }

    @Test
    fun autoPlayNextDefaultsOnAndPersists() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(true, store.current().playback.autoPlayNext)
        store.update { it.copy(playback = it.playback.copy(autoPlayNext = false)) }
        assertEquals(false, store.current().playback.autoPlayNext)
        store.update { it.copy(playback = it.playback.copy(autoPlayNext = true)) }
        assertEquals(true, store.current().playback.autoPlayNext)
    }

    @Test
    fun invalidPlaybackValuesFallBack() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit {
            it[stringPreferencesKey("buffer_preset")] = "HUGE"
            it[stringPreferencesKey("video_decoder")] = "hardware"
            it[stringPreferencesKey("audio_passthrough")] = ""
            it[stringPreferencesKey("audio_language")] = "xx"
            it[stringPreferencesKey("subtitle_language")] = "  "
            it[intPreferencesKey("audio_delay_ms")] = 37
            it[stringPreferencesKey("subtitle_size")] = "TINY"
            it[stringPreferencesKey("subtitle_colour")] = "RED"
            it[stringPreferencesKey("subtitle_background")] = "GREY"
            it[stringPreferencesKey("subtitle_edge")] = "GLOW"
        }
        val p = SettingsStore(ds).current().playback
        assertEquals(BufferPreset.NORMAL, p.bufferPreset)
        assertEquals(DecoderChoice.HARDWARE, p.videoDecoder)
        assertEquals(Passthrough.AUTO, p.passthrough)
        assertEquals(null, p.audioLanguage)
        assertEquals(null, p.subtitleLanguage)
        assertEquals(50, p.audioDelayMs)
        assertEquals(SubtitleStyle(), p.subtitleStyle)

        ds.edit { it[intPreferencesKey("audio_delay_ms")] = 5000 }
        assertEquals(1000, SettingsStore(ds).current().playback.audioDelayMs)
    }

    @Test
    fun blankUserAgentStoredAsNull() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        store.update { it.copy(userAgent = "   ", udpProxy = "") }
        assertEquals(null, store.current().userAgent)
        assertEquals(null, store.current().udpProxy)
        ds.edit {
            it[androidx.datastore.preferences.core.stringPreferencesKey("user_agent")] = " "
            it[androidx.datastore.preferences.core.stringPreferencesKey("udp_proxy")] = ""
        }
        assertEquals(null, store.current().userAgent)
        assertEquals(null, store.current().udpProxy)
    }

    @Test
    fun skipFlagPersists() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(false, store.current().onboardingSkipped)
        store.update { it.copy(onboardingSkipped = true) }
        assertEquals(true, store.current().onboardingSkipped)
        store.update { it.copy(onboardingSkipped = false) }
        assertEquals(false, store.current().onboardingSkipped)
    }

    @Test
    fun castDefaults() = runTest {
        val s = SettingsStore(dataStore(backgroundScope)).current()
        assertEquals(true, s.castAllowJoin)
        assertEquals(null, s.castTvName)
    }

    @Test
    fun syncDefaultsToOnAndRoundTrips() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(true, store.current().syncEnabled)
        store.update { it.copy(syncEnabled = false) }
        assertEquals(false, store.current().syncEnabled)
        store.update { it.copy(syncEnabled = true) }
        assertEquals(true, store.current().syncEnabled)
    }

    @Test
    fun castRoundTrip() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        store.update { it.copy(castAllowJoin = false, castTvName = "Lounge") }
        assertEquals(false, store.current().castAllowJoin)
        assertEquals("Lounge", store.current().castTvName)
        store.update { it.copy(castTvName = null) }
        assertEquals(null, store.current().castTvName)
    }

    @Test
    fun tvNameTrimsAndBlankIsNull() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        store.update { it.copy(castTvName = "  Den  ") }
        assertEquals("Den", store.current().castTvName)
        store.update { it.copy(castTvName = "   ") }
        assertEquals(null, store.current().castTvName)
    }

    @Test
    fun tvNameCappedAt40() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        store.update { it.copy(castTvName = "x".repeat(60)) }
        assertEquals("x".repeat(40), store.current().castTvName)
    }

    @Test
    fun tvNameHasNoTrailingSpaceAfterCap() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        store.update { it.copy(castTvName = "x".repeat(39) + "   y") }
        assertEquals("x".repeat(39), store.current().castTvName)
    }

    @Test
    fun rawLongStoredTvNameReadsBackCapped() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit { it[stringPreferencesKey("cast_tv_name")] = "z".repeat(60) }
        assertEquals("z".repeat(40), SettingsStore(ds).current().castTvName)
    }

    @Test
    fun tvNameCapNeverSplitsAnEmoji() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val tv = "\ud83d\udcfa"
        store.update { it.copy(castTvName = "x".repeat(39) + tv + tv) }
        assertEquals("x".repeat(39) + tv, store.current().castTvName)
        store.update { it.copy(castTvName = tv.repeat(50)) }
        assertEquals(tv.repeat(40), store.current().castTvName)
    }

    @Test
    fun castSelfIdIsStable() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        val first = store.castSelfId()
        assertEquals(first, java.util.UUID.fromString(first).toString())
        assertEquals(first, store.castSelfId())
        assertEquals(first, ds.data.first()[stringPreferencesKey("cast_self_id")])
        store.update { it.copy(confirmExit = !it.confirmExit) }
        assertEquals(first, SettingsStore(ds).castSelfId())
    }

    @Test
    fun concurrentFirstCastSelfIdCallsAgree() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val ids = List(8) { async { store.castSelfId() } }.awaitAll()
        assertEquals(1, ids.toSet().size)
    }

    @Test
    fun fillFlagKeepsTheSkippedPlaylists() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(false, store.isFilled())
        assertEquals(emptySet<Long>(), store.skipped())

        store.markFilled(setOf(4L, 7L))
        store.clearSkipped(4L)

        assertEquals(true, store.isFilled())
        assertEquals(setOf(7L), store.skipped())
    }

    @Test
    fun pairedPhonesAndPortRoundTripOutsideAppSettings() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(emptyList<PairedPhone>(), store.pairedPhones())
        assertEquals(null, store.phonePort())
        val phones = listOf(PairedPhone("ab12", "Chrome on Android", 7L))
        store.savePairedPhones(phones)
        store.savePhonePort(8123)
        assertEquals(phones, store.pairedPhones())
        assertEquals(1, store.pairedCount.first())
        assertEquals(8123, store.phonePort())
        store.update { it.copy(confirmExit = !it.confirmExit) }
        assertEquals(phones, store.pairedPhones())
        store.savePairedPhones(emptyList())
        assertEquals(0, store.pairedCount.first())
    }

    @Test
    fun vodFilterIsKeptPerScreenOutsideSettings() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        val films = io.github.loopholetv.data.vod.VodFilter(
            genres = setOf(28),
            sort = io.github.loopholetv.data.vod.VodSort.RATING,
        )
        assertEquals(io.github.loopholetv.data.vod.VodFilter(), store.vodFilter(io.github.loopholetv.data.vod.TitleKind.FILM).first())
        store.setVodFilter(io.github.loopholetv.data.vod.TitleKind.FILM, films)
        assertEquals(films, store.vodFilter(io.github.loopholetv.data.vod.TitleKind.FILM).first())
        assertEquals(io.github.loopholetv.data.vod.VodFilter(), store.vodFilter(io.github.loopholetv.data.vod.TitleKind.SHOW).first())
        assertEquals(films.encode(), ds.data.first()[stringPreferencesKey("vodFilterMovies")])
        assertEquals(AppSettings(), store.current())
        // A restart reads it back; Clear removes it.
        assertEquals(films, SettingsStore(ds).vodFilter(io.github.loopholetv.data.vod.TitleKind.FILM).first())
        store.setVodFilter(io.github.loopholetv.data.vod.TitleKind.FILM, io.github.loopholetv.data.vod.VodFilter())
        assertEquals(null, ds.data.first()[stringPreferencesKey("vodFilterMovies")])
    }

    @Test
    fun parentalRoundTripsAndMasks() = runTest {
        val ds = dataStore(backgroundScope)
        val store = SettingsStore(ds)
        assertEquals(ParentalSettings(), store.current().parental)
        val written = ParentalSettings(
            pinHash = "HASHVALUE0123456789abcdefghijklmnopqrstuv=", pinSalt = "SALTVALUE0123456789abcd==",
            unlockMinutes = 60, settingsLock = SettingsLock.PLAYLISTS_EPG,
        )
        store.update { it.copy(parental = written) }
        assertEquals(written, store.current().parental)

        val text = store.current().toString() + written.toString()
        assertFalse(text.contains("HASHVALUE"))
        assertFalse(text.contains("SALTVALUE"))

        ds.edit { it[intPreferencesKey("parental_unlock_minutes")] = 7 }
        assertEquals(15, store.current().parental.unlockMinutes)
        ds.edit { it[stringPreferencesKey("parental_settings_lock")] = "NOPE" }
        assertEquals(SettingsLock.OFF, store.current().parental.settingsLock)
    }

    @Test
    fun appearanceDefaultsAreToday() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(
            AppearanceSettings(AppTheme.DARK_TEAL, TextSize.NORMAL, GuideRowHeight.NORMAL, true, true, PanelOpacity.LIGHT, 5),
            store.current().appearance,
        )
    }

    @Test
    fun appearanceRoundTrips() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        val chosen = AppearanceSettings(
            AppTheme.LIGHT, TextSize.EXTRA_LARGE, GuideRowHeight.COMPACT, false, false, PanelOpacity.STRONG, 15,
        )
        store.update { it.copy(appearance = chosen) }
        assertEquals(chosen, store.current().appearance)
    }

    @Test
    fun unknownStoredAppearanceFallsBack() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit {
            it[stringPreferencesKey("appearance_theme")] = "SEPIA"
            it[stringPreferencesKey("appearance_text_size")] = "HUGE"
            it[intPreferencesKey("appearance_panel_hide_seconds")] = 7
        }
        val a = SettingsStore(ds).current().appearance
        assertEquals(AppTheme.DARK_TEAL, a.theme)
        assertEquals(TextSize.NORMAL, a.textSize)
        assertEquals(DEFAULT_PANEL_HIDE_SECONDS, a.panelHideSeconds)
    }

    @Test
    fun languageDefaultsToFollowTheTv() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        assertEquals(AppLanguage.FOLLOW_TV, store.current().appearance.language)
    }

    @Test
    fun languageRoundTrips() = runTest {
        val store = SettingsStore(dataStore(backgroundScope))
        store.update { it.copy(appearance = it.appearance.copy(language = AppLanguage.ARABIC)) }
        assertEquals(AppLanguage.ARABIC, store.current().appearance.language)
    }

    @Test
    fun unknownStoredLanguageFallsBack() = runTest {
        val ds = dataStore(backgroundScope)
        ds.edit { it[stringPreferencesKey("appearance_language")] = "KLINGON" }
        assertEquals(AppLanguage.FOLLOW_TV, SettingsStore(ds).current().appearance.language)
    }
}
