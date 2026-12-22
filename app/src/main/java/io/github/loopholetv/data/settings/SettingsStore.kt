package io.github.loopholetv.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.loopholetv.phone.PairedPhone
import io.github.loopholetv.phone.PairingStore
import io.github.loopholetv.phone.decodePairings
import io.github.loopholetv.phone.encodePairings
import io.github.loopholetv.util.takeCodePoints
import io.github.loopholetv.record.REMINDER_LEAD_CHOICES
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.vod.VodFilter
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * For UI collectors: a read failure the corruption handler doesn't cover (e.g. an IOException
 * from the disk) gives the defaults instead of crashing the app.
 */
fun Flow<AppSettings>.orDefaultsOnError(): Flow<AppSettings> = catch { emit(AppSettings()) }

/** DataStore-backed [AppSettings]. Preference key names are persisted: never rename. */
class SettingsStore(private val store: DataStore<Preferences>) : VodFillFlags, PairingStore {

    val settings: Flow<AppSettings> = flow {
        migrate()
        emitAll(store.data.map { it.toSettings() }.distinctUntilChanged())
    }

    suspend fun current(): AppSettings = settings.first()

    /** Atomic read-modify-write: concurrent updates are serialized by DataStore. */
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            prefs.applyPastDaysMigration()
            prefs.write(transform(prefs.toSettings()))
        }
    }

    /**
     * This TV's id for casting: a random UUID made on first use and kept from then on. Created
     * inside one edit, so concurrent first calls agree. Not part of [AppSettings].
     */
    suspend fun castSelfId(): String {
        var id = ""
        store.edit { prefs ->
            val stored = prefs[CAST_SELF_ID]?.takeIf { it.isNotBlank() }
            id = stored ?: UUID.randomUUID().toString().also { prefs[CAST_SELF_ID] = it }
        }
        return id
    }

    /** The Sort & filter choice of Movies ([TitleKind.FILM]) or Series. Not part of [AppSettings], so not copied by Copy setup. */
    fun vodFilter(kind: TitleKind): Flow<VodFilter> =
        store.data.map { VodFilter.decode(it[vodFilterKey(kind)]) }.distinctUntilChanged()

    /** Remembers [f] for [kind]; the default choice removes the stored one. */
    suspend fun setVodFilter(kind: TitleKind, f: VodFilter) {
        store.edit { prefs ->
            if (f.isDefault) prefs.remove(vodFilterKey(kind)) else prefs[vodFilterKey(kind)] = f.encode()
        }
    }

    private fun vodFilterKey(kind: TitleKind) = if (kind == TitleKind.FILM) VOD_FILTER_MOVIES else VOD_FILTER_SERIES

    /** Whether the one-off film and show fill after the update is done (or was never needed). Not part of [AppSettings]. */
    override suspend fun isFilled(): Boolean = store.data.first()[VOD_FILLED] == true

    override suspend fun markFilled(skipped: Set<Long>) {
        store.edit {
            it[VOD_FILLED] = true
            it[VOD_FILL_SKIPPED] = skipped.mapTo(HashSet()) { id -> id.toString() }
        }
    }

    /** Playlists the fill left out because they were turned off, still to refresh when turned on. */
    override suspend fun skipped(): Set<Long> =
        store.data.first()[VOD_FILL_SKIPPED].orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    override suspend fun clearSkipped(id: Long) {
        store.edit { it[VOD_FILL_SKIPPED] = it[VOD_FILL_SKIPPED].orEmpty() - id.toString() }
    }

    /** Paired phones, as hashes only. Not part of [AppSettings], so a copy to another TV never carries them. */
    override suspend fun pairedPhones(): List<PairedPhone> = decodePairings(store.data.first()[PHONE_PAIRINGS])

    override val pairedCount: Flow<Int> =
        store.data.map { decodePairings(it[PHONE_PAIRINGS]).size }.distinctUntilChanged()

    override suspend fun savePairedPhones(list: List<PairedPhone>) {
        store.edit { if (list.isEmpty()) it.remove(PHONE_PAIRINGS) else it[PHONE_PAIRINGS] = encodePairings(list) }
    }

    /** The port the phone page last listened on. Not part of [AppSettings]. */
    override suspend fun phonePort(): Int? = store.data.first()[PHONE_PORT]

    override suspend fun savePhonePort(port: Int) {
        store.edit { it[PHONE_PORT] = port }
    }

    /** One-off upgrade step, run before the first read. */
    private suspend fun migrate() {
        if (store.data.first()[EPG_PAST_DAYS_AUTO_APPLIED] == true) return
        store.edit { it.applyPastDaysMigration() }
    }

    /**
     * Earlier versions defaulted past guide days to 0. An unset or 0 value becomes automatic once;
     * any other stored value is kept. A marker stops this from running again, so 0 can be chosen later.
     */
    private fun MutablePreferences.applyPastDaysMigration() {
        if (this[EPG_PAST_DAYS_AUTO_APPLIED] == true) return
        val stored = this[EPG_PAST_DAYS]
        if (stored == null || stored == 0) this[EPG_PAST_DAYS] = AUTO_PAST_DAYS
        this[EPG_PAST_DAYS_AUTO_APPLIED] = true
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            playlistUpdateHours = this[PLAYLIST_HOURS].validOr(AppSettings.INTERVAL_HOURS, d.playlistUpdateHours),
            playlistUpdateOnStart = this[PLAYLIST_ON_START] ?: d.playlistUpdateOnStart,
            epgUpdateHours = this[EPG_HOURS].validOr(AppSettings.INTERVAL_HOURS, d.epgUpdateHours),
            epgUpdateOnStart = this[EPG_ON_START] ?: d.epgUpdateOnStart,
            epgUpdateOnPlaylistChange = this[EPG_ON_PLAYLIST_CHANGE] ?: d.epgUpdateOnPlaylistChange,
            epgPastDays = this[EPG_PAST_DAYS].validOr(AppSettings.PAST_DAYS, d.epgPastDays),
            epgStoreDescriptions = this[EPG_DESCRIPTIONS] ?: d.epgStoreDescriptions,
            lastChannelOnStart = this[LAST_CHANNEL_ON_START] ?: d.lastChannelOnStart,
            confirmExit = this[CONFIRM_EXIT] ?: d.confirmExit,
            checkForUpdates = this[CHECK_FOR_UPDATES] ?: d.checkForUpdates,
            lastGuideScope = this[LAST_GUIDE_SCOPE],
            activeProfile = this[ACTIVE_PROFILE] ?: d.activeProfile,
            kidsAtExit = this[KIDS_AT_EXIT] ?: d.kidsAtExit,
            profilesHintShown = this[PROFILES_HINT_SHOWN] ?: d.profilesHintShown,
            userAgent = this[USER_AGENT]?.trim()?.takeIf { it.isNotEmpty() },
            udpProxy = this[UDP_PROXY]?.trim()?.takeIf { it.isNotEmpty() },
            castAllowJoin = this[CAST_ALLOW_JOIN] ?: d.castAllowJoin,
            syncEnabled = this[SYNC_ENABLED] ?: d.syncEnabled,
            openOnBoot = this[OPEN_ON_BOOT] ?: d.openOnBoot,
            openOnWake = this[OPEN_ON_WAKE] ?: d.openOnWake,
            castTvName = this[CAST_TV_NAME].cleanTvName(),
            onboardingSkipped = this[ONBOARDING_SKIPPED] ?: d.onboardingSkipped,
            playback = readPlayback(),
            remote = readRemote(),
            recordStorage = this[RECORD_STORAGE].validOr(d.recordStorage),
            smbHost = this[SMB_HOST] ?: d.smbHost,
            smbShare = this[SMB_SHARE] ?: d.smbShare,
            smbFolder = this[SMB_FOLDER] ?: d.smbFolder,
            smbUser = this[SMB_USER] ?: d.smbUser,
            smbPassword = this[SMB_PASSWORD] ?: d.smbPassword,
            smbDomain = this[SMB_DOMAIN] ?: d.smbDomain,
            nfsHost = this[NFS_HOST] ?: d.nfsHost,
            nfsExport = this[NFS_EXPORT] ?: d.nfsExport,
            nfsFolder = this[NFS_FOLDER] ?: d.nfsFolder,
            usbTreeUri = this[USB_TREE_URI] ?: d.usbTreeUri,
            reminderLeadMin = this[REMINDER_LEAD_MIN].validOr(REMINDER_LEAD_CHOICES, d.reminderLeadMin),
            reminderAutoSwitch = this[REMINDER_AUTO_SWITCH] ?: d.reminderAutoSwitch,
            padBeforeMin = this[PAD_BEFORE_MIN].validOr(AppSettings.PAD_CHOICES, d.padBeforeMin),
            padAfterMin = this[PAD_AFTER_MIN].validOr(AppSettings.PAD_CHOICES, d.padAfterMin),
            askedNotifications = this[ASKED_NOTIFICATIONS] ?: d.askedNotifications,
            tmdbKey = this[TMDB_KEY]?.trim() ?: d.tmdbKey,
            parental = readParental(),
            appearance = readAppearance(),
        )
    }

    private fun Preferences.readAppearance(): AppearanceSettings {
        val d = AppearanceSettings()
        return AppearanceSettings(
            theme = this[APPEARANCE_THEME].validOr(d.theme),
            textSize = this[APPEARANCE_TEXT_SIZE].validOr(d.textSize),
            rowHeight = this[APPEARANCE_ROW_HEIGHT].validOr(d.rowHeight),
            showLogos = this[APPEARANCE_SHOW_LOGOS] ?: d.showLogos,
            showNumbers = this[APPEARANCE_SHOW_NUMBERS] ?: d.showNumbers,
            panelOpacity = this[APPEARANCE_PANEL_OPACITY].validOr(d.panelOpacity),
            panelHideSeconds = this[APPEARANCE_PANEL_HIDE_SECONDS].validOr(PANEL_HIDE_SECONDS, d.panelHideSeconds),
            language = this[APPEARANCE_LANGUAGE].validOr(d.language),
        )
    }

    private fun Preferences.readParental(): ParentalSettings {
        val d = ParentalSettings()
        val hash = this[PARENTAL_PIN_HASH]?.takeIf { it.isNotBlank() }
        val salt = this[PARENTAL_PIN_SALT]?.takeIf { it.isNotBlank() }
        // One without the other can't check anything: no PIN.
        val both = hash != null && salt != null
        return ParentalSettings(
            pinHash = hash.takeIf { both },
            pinSalt = salt.takeIf { both },
            unlockMinutes = this[PARENTAL_UNLOCK_MINUTES].validOr(UNLOCK_CHOICES, d.unlockMinutes),
            settingsLock = this[PARENTAL_SETTINGS_LOCK].validOr(d.settingsLock),
        )
    }

    private fun Preferences.readRemote(): RemoteSettings {
        val d = RemoteSettings()
        return RemoteSettings(
            mediaKeysSeek = this[CATCHUP_MEDIA_KEYS_SEEK] ?: d.mediaKeysSeek,
            rwRewindsLive = this[CATCHUP_RW_REWINDS_LIVE] ?: d.rwRewindsLive,
            leftRightSeek = this[CATCHUP_LEFT_RIGHT_SEEK] ?: d.leftRightSeek,
            leftRewindsLive = this[CATCHUP_LEFT_REWINDS_LIVE] ?: d.leftRewindsLive,
            bindings = decodeBindings(this[KEY_BINDINGS]),
        )
    }

    private fun Preferences.readPlayback(): PlaybackSettings {
        val d = PlaybackSettings()
        val ds = d.subtitleStyle
        return PlaybackSettings(
            bufferPreset = this[BUFFER_PRESET].validOr(d.bufferPreset),
            videoDecoder = this[VIDEO_DECODER].validOr(d.videoDecoder),
            colourMode = this[COLOUR_MODE].validOr(d.colourMode),
            audioDecoder = this[AUDIO_DECODER].validOr(d.audioDecoder),
            autoFrameRate = this[AUTO_FRAME_RATE] ?: d.autoFrameRate,
            preferSurround = this[PREFER_SURROUND] ?: d.preferSurround,
            passthrough = this[AUDIO_PASSTHROUGH].validOr(d.passthrough),
            decodeDtsToPcm = this[DECODE_DTS_PCM] ?: d.decodeDtsToPcm,
            tunneling = this[TUNNELED_PLAYBACK] ?: d.tunneling,
            audioLanguage = this[AUDIO_LANGUAGE].languageOrNull(),
            subtitleLanguage = this[SUBTITLE_LANGUAGE].languageOrNull(),
            audioDelayMs = this[AUDIO_DELAY_MS]?.let(::normaliseAudioDelay) ?: d.audioDelayMs,
            subtitleStyle = SubtitleStyle(
                size = this[SUBTITLE_SIZE].validOr(ds.size),
                colour = this[SUBTITLE_COLOUR].validOr(ds.colour),
                background = this[SUBTITLE_BACKGROUND].validOr(ds.background),
                edge = this[SUBTITLE_EDGE].validOr(ds.edge),
            ),
            pipOnHome = this[PIP_ON_HOME] ?: d.pipOnHome,
            autoPlayNext = this[AUTO_PLAY_NEXT] ?: d.autoPlayNext,
            pauseLive = this[PAUSE_LIVE] ?: d.pauseLive,
            pauseMinutes = this[PAUSE_MINUTES].validOr(d.pauseMinutes),
            pauseWhere = this[PAUSE_WHERE].validOr(d.pauseWhere),
        )
    }

    private fun MutablePreferences.write(s: AppSettings) {
        this[PLAYLIST_HOURS] = s.playlistUpdateHours
        this[PLAYLIST_ON_START] = s.playlistUpdateOnStart
        this[EPG_HOURS] = s.epgUpdateHours
        this[EPG_ON_START] = s.epgUpdateOnStart
        this[EPG_ON_PLAYLIST_CHANGE] = s.epgUpdateOnPlaylistChange
        this[EPG_PAST_DAYS] = s.epgPastDays
        this[EPG_DESCRIPTIONS] = s.epgStoreDescriptions
        this[LAST_CHANNEL_ON_START] = s.lastChannelOnStart
        this[CONFIRM_EXIT] = s.confirmExit
        this[CHECK_FOR_UPDATES] = s.checkForUpdates
        val scope = s.lastGuideScope
        if (scope == null) remove(LAST_GUIDE_SCOPE) else this[LAST_GUIDE_SCOPE] = scope
        this[ACTIVE_PROFILE] = s.activeProfile
        this[KIDS_AT_EXIT] = s.kidsAtExit
        this[PROFILES_HINT_SHOWN] = s.profilesHintShown
        putOrRemove(USER_AGENT, s.userAgent)
        putOrRemove(UDP_PROXY, s.udpProxy)
        this[CAST_ALLOW_JOIN] = s.castAllowJoin
        this[SYNC_ENABLED] = s.syncEnabled
        this[OPEN_ON_BOOT] = s.openOnBoot
        this[OPEN_ON_WAKE] = s.openOnWake
        putOrRemove(CAST_TV_NAME, s.castTvName.cleanTvName())
        this[ONBOARDING_SKIPPED] = s.onboardingSkipped
        writePlayback(s.playback)
        writeRemote(s.remote)
        this[RECORD_STORAGE] = s.recordStorage.name
        this[SMB_HOST] = s.smbHost
        this[SMB_SHARE] = s.smbShare
        this[SMB_FOLDER] = s.smbFolder
        this[SMB_USER] = s.smbUser
        this[SMB_PASSWORD] = s.smbPassword
        this[SMB_DOMAIN] = s.smbDomain
        this[NFS_HOST] = s.nfsHost
        this[NFS_EXPORT] = s.nfsExport
        this[NFS_FOLDER] = s.nfsFolder
        this[USB_TREE_URI] = s.usbTreeUri
        this[REMINDER_LEAD_MIN] = s.reminderLeadMin
        this[REMINDER_AUTO_SWITCH] = s.reminderAutoSwitch
        this[PAD_BEFORE_MIN] = s.padBeforeMin
        this[PAD_AFTER_MIN] = s.padAfterMin
        this[ASKED_NOTIFICATIONS] = s.askedNotifications
        putOrRemove(TMDB_KEY, s.tmdbKey)
        writeParental(s.parental)
        writeAppearance(s.appearance)
    }

    private fun MutablePreferences.writeAppearance(a: AppearanceSettings) {
        this[APPEARANCE_THEME] = a.theme.name
        this[APPEARANCE_TEXT_SIZE] = a.textSize.name
        this[APPEARANCE_ROW_HEIGHT] = a.rowHeight.name
        this[APPEARANCE_SHOW_LOGOS] = a.showLogos
        this[APPEARANCE_SHOW_NUMBERS] = a.showNumbers
        this[APPEARANCE_PANEL_OPACITY] = a.panelOpacity.name
        this[APPEARANCE_PANEL_HIDE_SECONDS] = a.panelHideSeconds
        this[APPEARANCE_LANGUAGE] = a.language.name
    }

    private fun MutablePreferences.writeParental(p: ParentalSettings) {
        putOrRemove(PARENTAL_PIN_HASH, p.pinHash)
        putOrRemove(PARENTAL_PIN_SALT, p.pinSalt)
        this[PARENTAL_UNLOCK_MINUTES] = p.unlockMinutes
        this[PARENTAL_SETTINGS_LOCK] = p.settingsLock.name
    }

    private fun MutablePreferences.writeRemote(r: RemoteSettings) {
        this[CATCHUP_MEDIA_KEYS_SEEK] = r.mediaKeysSeek
        this[CATCHUP_RW_REWINDS_LIVE] = r.rwRewindsLive
        this[CATCHUP_LEFT_RIGHT_SEEK] = r.leftRightSeek
        this[CATCHUP_LEFT_REWINDS_LIVE] = r.leftRewindsLive
        // Only customised buttons are stored, so untouched ones keep following the defaults.
        if (r.bindings == KeyBindings.DEFAULT) remove(KEY_BINDINGS) else this[KEY_BINDINGS] = encodeBindings(r.bindings)
    }

    private fun MutablePreferences.writePlayback(p: PlaybackSettings) {
        this[BUFFER_PRESET] = p.bufferPreset.name
        this[VIDEO_DECODER] = p.videoDecoder.name
        this[COLOUR_MODE] = p.colourMode.name
        this[AUDIO_DECODER] = p.audioDecoder.name
        this[AUTO_FRAME_RATE] = p.autoFrameRate
        this[PREFER_SURROUND] = p.preferSurround
        this[AUDIO_PASSTHROUGH] = p.passthrough.name
        this[DECODE_DTS_PCM] = p.decodeDtsToPcm
        this[TUNNELED_PLAYBACK] = p.tunneling
        putOrRemove(AUDIO_LANGUAGE, p.audioLanguage)
        putOrRemove(SUBTITLE_LANGUAGE, p.subtitleLanguage)
        this[AUDIO_DELAY_MS] = normaliseAudioDelay(p.audioDelayMs)
        this[SUBTITLE_SIZE] = p.subtitleStyle.size.name
        this[SUBTITLE_COLOUR] = p.subtitleStyle.colour.name
        this[SUBTITLE_BACKGROUND] = p.subtitleStyle.background.name
        this[SUBTITLE_EDGE] = p.subtitleStyle.edge.name
        this[PIP_ON_HOME] = p.pipOnHome
        this[AUTO_PLAY_NEXT] = p.autoPlayNext
        this[PAUSE_LIVE] = p.pauseLive
        this[PAUSE_MINUTES] = p.pauseMinutes.name
        this[PAUSE_WHERE] = p.pauseWhere.name
    }

    /** Blank and null both remove the key. */
    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value.isNullOrBlank()) remove(key) else this[key] = value.trim()
    }

    private fun Int?.validOr(allowed: List<Int>, default: Int): Int =
        if (this != null && this in allowed) this else default

    /** Trimmed and capped at [MAX_TV_NAME_LENGTH] code points; blank is null. */
    private fun String?.cleanTvName(): String? =
        this?.trim()?.takeCodePoints(MAX_TV_NAME_LENGTH)?.trim()?.takeIf { it.isNotEmpty() }

    /** A stored enum name; unknown or missing names give [default]. */
    private inline fun <reified E : Enum<E>> String?.validOr(default: E): E =
        enumValues<E>().firstOrNull { it.name == this } ?: default

    /** A stored language code from [PLAYBACK_LANGUAGES]; anything else (blank included) is null. */
    private fun String?.languageOrNull(): String? {
        val code = this?.trim()
        return PLAYBACK_LANGUAGES.firstOrNull { it.code == code }?.code
    }

    private companion object {
        val PLAYLIST_HOURS = intPreferencesKey("playlist_update_hours")
        val PLAYLIST_ON_START = booleanPreferencesKey("playlist_update_on_start")
        val EPG_HOURS = intPreferencesKey("epg_update_hours")
        val EPG_ON_START = booleanPreferencesKey("epg_update_on_start")
        val EPG_ON_PLAYLIST_CHANGE = booleanPreferencesKey("epg_update_on_playlist_change")
        val EPG_PAST_DAYS = intPreferencesKey("epg_past_days")
        val EPG_DESCRIPTIONS = booleanPreferencesKey("epg_store_descriptions")
        val LAST_CHANNEL_ON_START = booleanPreferencesKey("last_channel_on_start")
        val CONFIRM_EXIT = booleanPreferencesKey("confirm_exit")
        val CHECK_FOR_UPDATES = booleanPreferencesKey("check_for_updates")
        val LAST_GUIDE_SCOPE = stringPreferencesKey("last_guide_scope")
        val ACTIVE_PROFILE = stringPreferencesKey("active_profile")
        val KIDS_AT_EXIT = booleanPreferencesKey("kids_at_exit")
        val PROFILES_HINT_SHOWN = booleanPreferencesKey("profiles_hint_shown")
        val USER_AGENT = stringPreferencesKey("user_agent")
        val UDP_PROXY = stringPreferencesKey("udp_proxy")
        val CAST_ALLOW_JOIN = booleanPreferencesKey("cast_allow_join")
        val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")
        val OPEN_ON_BOOT = booleanPreferencesKey("open_on_boot")
        val OPEN_ON_WAKE = booleanPreferencesKey("open_on_wake")
        val CAST_TV_NAME = stringPreferencesKey("cast_tv_name")
        val ONBOARDING_SKIPPED = booleanPreferencesKey("onboarding_skipped")
        val CAST_SELF_ID = stringPreferencesKey("cast_self_id")
        val BUFFER_PRESET = stringPreferencesKey("buffer_preset")
        val VIDEO_DECODER = stringPreferencesKey("video_decoder")
        val COLOUR_MODE = stringPreferencesKey("colour_mode")
        val AUDIO_DECODER = stringPreferencesKey("audio_decoder")
        val AUTO_FRAME_RATE = booleanPreferencesKey("auto_frame_rate")
        val AUTO_PLAY_NEXT = booleanPreferencesKey("auto_play_next")
        val PREFER_SURROUND = booleanPreferencesKey("prefer_surround")
        val AUDIO_PASSTHROUGH = stringPreferencesKey("audio_passthrough")
        val DECODE_DTS_PCM = booleanPreferencesKey("decode_dts_pcm")
        val TUNNELED_PLAYBACK = booleanPreferencesKey("tunneled_playback")
        val AUDIO_LANGUAGE = stringPreferencesKey("audio_language")
        val SUBTITLE_LANGUAGE = stringPreferencesKey("subtitle_language")
        val AUDIO_DELAY_MS = intPreferencesKey("audio_delay_ms")
        val SUBTITLE_SIZE = stringPreferencesKey("subtitle_size")
        val SUBTITLE_COLOUR = stringPreferencesKey("subtitle_colour")
        val SUBTITLE_BACKGROUND = stringPreferencesKey("subtitle_background")
        val SUBTITLE_EDGE = stringPreferencesKey("subtitle_edge")
        val PAUSE_LIVE = booleanPreferencesKey("pause_live")
        val PAUSE_MINUTES = stringPreferencesKey("pause_minutes")
        val PAUSE_WHERE = stringPreferencesKey("pause_where")
        val PIP_ON_HOME = booleanPreferencesKey("pip_on_home")
        val CATCHUP_MEDIA_KEYS_SEEK = booleanPreferencesKey("catchup_media_keys_seek")
        val CATCHUP_RW_REWINDS_LIVE = booleanPreferencesKey("catchup_rw_rewinds_live")
        val CATCHUP_LEFT_RIGHT_SEEK = booleanPreferencesKey("catchup_left_right_seek")
        val CATCHUP_LEFT_REWINDS_LIVE = booleanPreferencesKey("catchup_left_rewinds_live")
        val KEY_BINDINGS = stringPreferencesKey("key_bindings")
        val VOD_FILLED = booleanPreferencesKey("vod_filled")
        val VOD_FILL_SKIPPED = stringSetPreferencesKey("vod_fill_skipped")
        val PHONE_PAIRINGS = stringPreferencesKey("phone_pairings")
        val PHONE_PORT = intPreferencesKey("phone_port")
        val APPEARANCE_THEME = stringPreferencesKey("appearance_theme")
        val APPEARANCE_TEXT_SIZE = stringPreferencesKey("appearance_text_size")
        val APPEARANCE_ROW_HEIGHT = stringPreferencesKey("appearance_row_height")
        val APPEARANCE_SHOW_LOGOS = booleanPreferencesKey("appearance_show_logos")
        val APPEARANCE_SHOW_NUMBERS = booleanPreferencesKey("appearance_show_numbers")
        val APPEARANCE_PANEL_OPACITY = stringPreferencesKey("appearance_panel_opacity")
        val APPEARANCE_PANEL_HIDE_SECONDS = intPreferencesKey("appearance_panel_hide_seconds")
        val APPEARANCE_LANGUAGE = stringPreferencesKey("appearance_language")
        val RECORD_STORAGE = stringPreferencesKey("record_storage")
        val SMB_HOST = stringPreferencesKey("smb_host")
        val SMB_SHARE = stringPreferencesKey("smb_share")
        val SMB_FOLDER = stringPreferencesKey("smb_folder")
        val SMB_USER = stringPreferencesKey("smb_user")
        val SMB_PASSWORD = stringPreferencesKey("smb_password")
        val SMB_DOMAIN = stringPreferencesKey("smb_domain")
        val NFS_HOST = stringPreferencesKey("nfs_host")
        val NFS_EXPORT = stringPreferencesKey("nfs_export")
        val NFS_FOLDER = stringPreferencesKey("nfs_folder")
        val USB_TREE_URI = stringPreferencesKey("usb_tree_uri")
        val REMINDER_LEAD_MIN = intPreferencesKey("reminder_lead_min")
        val REMINDER_AUTO_SWITCH = booleanPreferencesKey("reminder_auto_switch")
        val PAD_BEFORE_MIN = intPreferencesKey("pad_before_min")
        val PAD_AFTER_MIN = intPreferencesKey("pad_after_min")
        val ASKED_NOTIFICATIONS = booleanPreferencesKey("asked_notifications")
        val TMDB_KEY = stringPreferencesKey("tmdbKey")
        val PARENTAL_PIN_HASH = stringPreferencesKey("parental_pin_hash")
        val PARENTAL_PIN_SALT = stringPreferencesKey("parental_pin_salt")
        val PARENTAL_UNLOCK_MINUTES = intPreferencesKey("parental_unlock_minutes")
        val PARENTAL_SETTINGS_LOCK = stringPreferencesKey("parental_settings_lock")
        val VOD_FILTER_MOVIES = stringPreferencesKey("vodFilterMovies")
        val VOD_FILTER_SERIES = stringPreferencesKey("vodFilterSeries")
        val EPG_PAST_DAYS_AUTO_APPLIED = booleanPreferencesKey("epg_past_days_auto_applied")
    }
}
