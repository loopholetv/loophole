package io.github.loopholetv.setup

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.data.db.GroupSort
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.parental.PinHasher
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileName
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.data.settings.AspectMode
import io.github.loopholetv.data.settings.BufferPreset
import io.github.loopholetv.data.settings.PANEL_HIDE_SECONDS
import io.github.loopholetv.data.settings.PanelOpacity
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.data.settings.RemoteSettings
import io.github.loopholetv.data.settings.SettingsLock
import io.github.loopholetv.data.settings.SubtitleBackground
import io.github.loopholetv.data.settings.SubtitleColour
import io.github.loopholetv.data.settings.SubtitleEdge
import io.github.loopholetv.data.settings.SubtitleSize
import io.github.loopholetv.data.settings.SubtitleStyle
import io.github.loopholetv.data.settings.UNLOCK_CHOICES
import io.github.loopholetv.data.settings.decodeBindings
import io.github.loopholetv.data.settings.encodeBindings
import io.github.loopholetv.record.REMINDER_LEAD_CHOICES
import io.github.loopholetv.record.storage.StorageKind
import okio.Buffer
import okio.BufferedSink
import okio.ByteString.Companion.decodeBase64
import okio.Sink
import okio.Timeout
import okio.buffer
import okio.sink
import okio.source
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Largest local playlist file a setup carries; a bigger one is left out and counted. */
const val MAX_SETUP_FILE_BYTES = 20 * 1024 * 1024

/**
 * Most file content one setup carries in all, so the encoded bundle stays well under the transfer
 * limit and within a TV's heap; files past it are left out and counted like large ones.
 */
const val MAX_SETUP_TOTAL_FILE_BYTES = 40 * 1024 * 1024

/**
 * A TV's setup as sent to another TV. Channels and programmes are not in it: they come from the
 * refresh after the import. Playlists are referred to by their position in [playlists], and
 * channels by the stable key edits and favourites already use, so both re-attach on the new TV.
 *
 * Holds playlist addresses, logins and file contents: [toString] (here and in every part) never
 * prints them.
 */
data class SetupBundle(
    val version: Int = VERSION,
    /** The sending TV's name, for the outcome message. */
    val fromName: String,
    val playlists: List<SetupPlaylist>,
    /** Every favourite in the user's order. */
    val favourites: List<SetupFavourite>,
    val settings: SetupSettings,
    /** Local-file playlists the sending TV left out (too large or unreadable). */
    val skippedFiles: Int = 0,
    /** The sending TV's live profiles; empty in a version 2 bundle, where every favourite is the original profile's. */
    val profiles: List<SetupProfile> = emptyList(),
) {
    override fun toString() =
        "SetupBundle(version=$version, playlists=${playlists.size}, favourites=${favourites.size}, profiles=${profiles.size}, skippedFiles=$skippedFiles)" // not UI text

    companion object {
        /** The version written. */
        const val VERSION = 3

        /** The oldest version still read: it has no profiles. */
        const val MIN_VERSION = 2
    }
}

/**
 * One playlist with its logins and its own settings. For [PlaylistType.M3U_FILE] the address is
 * not sent (it means nothing on another TV): [file] carries the contents instead.
 */
data class SetupPlaylist(
    val name: String,
    val type: PlaylistType,
    val url: String? = null,
    val xtreamServer: String? = null,
    val xtreamUser: String? = null,
    val xtreamPass: String? = null,
    /** The older single guide link column, carried as stored. */
    val manualEpgUrl: String? = null,
    val enabled: Boolean = true,
    val userAgent: String? = null,
    val updateHours: Int? = null,
    val updateOnStart: Boolean? = null,
    val useSourceEpg: Boolean = true,
    val mac: String? = null,
    val portalLogin: String? = null,
    val portalPassword: String? = null,
    val portalSerial: String? = null,
    val portalDeviceId: String? = null,
    val portalDeviceId2: String? = null,
    val portalSignature: String? = null,
    /** Streams this TV may open at once on the provider; null follows the account. */
    val connectionsAllowed: Int? = null,
    /** Xtream live stream format: `hls`, or null for MPEG-TS. */
    val xtreamFormat: String? = null,
    /** Xtream "Films and series"; absent from an older TV's bundle, so on. */
    val xtreamVod: Boolean = true,
    val file: SetupFile? = null,
    /** Added guide links, in order. */
    val guideLinks: List<String> = emptyList(),
    val channelEdits: List<SetupChannelEdit> = emptyList(),
    val groupEdits: List<SetupGroupEdit> = emptyList(),
    /** The locked shows (a show with no lock has no row). */
    val showLocks: List<SetupShowLock> = emptyList(),
) {
    override fun toString() =
        "SetupPlaylist(type=$type, file=${file != null}, guideLinks=${guideLinks.size}, " + // not UI text
            "channelEdits=${channelEdits.size}, groupEdits=${groupEdits.size}, showLocks=${showLocks.size})" // not UI text
}

/**
 * A local playlist file's contents: in memory, or (for large setups) staged in a temp file so it
 * is never held whole in memory. A staged file belongs to the bundle: the import moves it into
 * place, or [SetupBundle.discardFiles] removes it.
 */
class SetupFile private constructor(private val bytes: ByteArray?, internal val staged: File?, val size: Long) {
    constructor(bytes: ByteArray) : this(bytes, null, bytes.size.toLong())
    internal constructor(staged: File, size: Long) : this(null, staged, size)

    fun open(): InputStream = bytes?.inputStream() ?: requireNotNull(staged).inputStream()

    fun readBytes(): ByteArray = open().use { it.readBytes() }

    /** Compares contents (reads staged files: meant for tests). */
    override fun equals(other: Any?) = other is SetupFile && other.size == size && other.readBytes().contentEquals(readBytes())
    override fun hashCode() = size.hashCode()
    override fun toString() = "SetupFile(bytes=$size)"
}

/** Removes the bundle's staged files (when it won't be imported, or after sending it). */
fun SetupBundle.discardFiles() {
    playlists.forEach { p -> p.file?.staged?.let { runCatching { it.delete() } } }
}

/** The copied part of a channel's edits ([SetupFields.CHANNEL_EDIT_COPIED]); [key] is the channel's stable key. */
data class SetupChannelEdit(
    val key: String,
    val hidden: Boolean = false,
    val customName: String? = null,
    val customLogo: String? = null,
    val epgOverride: String? = null,
    val epgShiftMinutes: Int = 0,
    val position: Int? = null,
    val aspectMode: AspectMode? = null,
    /** Behind the PIN; a film's lock is an edit under its film key. */
    val locked: Boolean = false,
) {
    override fun toString() = "SetupChannelEdit(hidden=$hidden, renamed=${customName != null}, shift=$epgShiftMinutes, locked=$locked)"
}

/** A group's edits, keyed by its original title. */
data class SetupGroupEdit(
    val title: String,
    val hidden: Boolean = false,
    val customName: String? = null,
    val position: Int? = null,
    val sortMode: GroupSort = GroupSort.PLAYLIST,
    /** Behind the PIN. */
    val locked: Boolean = false,
) {
    override fun toString() = "SetupGroupEdit(hidden=$hidden, renamed=${customName != null}, sort=$sortMode, locked=$locked)"
}

/** A show behind the PIN, by its show key (the playlist is the one it sits under in [SetupPlaylist.showLocks]). */
data class SetupShowLock(val showKey: String) {
    override fun toString() = "SetupShowLock(<hidden>)"
}

/**
 * A favourite: [playlist] is a position in [SetupBundle.playlists]; [profile] is the id of the profile that holds it
 * (the original profile in a bundle that predates profiles).
 */
data class SetupFavourite(val playlist: Int, val key: String, val addedAtMs: Long, val profile: String = ProfileId.MAIN.value) {
    override fun toString() = "SetupFavourite(playlist=$playlist)"
}

/** A live profile as copied: its id, name (null for the original before it was renamed), colour and Kids flag. Names are the user's data: [toString] shows the flag only. */
data class SetupProfile(val id: String, val name: String?, val colour: Int, val kids: Boolean) {
    override fun toString() = "SetupProfile(kids=$kids)"
}

/**
 * The copied settings, field by field ([SetupFields] lists what is and isn't copied). [applyTo]
 * changes only these, so this TV's identity, personal state and hardware choices stay.
 */
data class SetupSettings(
    val playlistUpdateHours: Int,
    val playlistUpdateOnStart: Boolean,
    val lastChannelOnStart: Boolean,
    val confirmExit: Boolean,
    val checkForUpdates: Boolean,
    val userAgent: String?,
    val udpProxy: String?,
    val epgUpdateHours: Int,
    val epgUpdateOnStart: Boolean,
    val epgUpdateOnPlaylistChange: Boolean,
    val epgPastDays: Int,
    val epgStoreDescriptions: Boolean,
    val bufferPreset: BufferPreset,
    val audioLanguage: String?,
    val subtitleLanguage: String?,
    val subtitleStyle: SubtitleStyle,
    val pipOnHome: Boolean,
    val autoPlayNext: Boolean,
    val remote: RemoteSettings,
    /** Only SMB or NFS travel; anything else is [StorageKind.NONE]. */
    val recordStorage: StorageKind,
    val smbHost: String,
    val smbShare: String,
    val smbFolder: String,
    val smbUser: String,
    val smbPassword: String,
    val smbDomain: String,
    val nfsHost: String,
    val nfsExport: String,
    val nfsFolder: String,
    val reminderLeadMin: Int,
    val reminderAutoSwitch: Boolean,
    val padBeforeMin: Int,
    val padAfterMin: Int,
    /** Blank when the other TV has none (or the bundle is older): this TV then keeps its own. */
    val tmdbKey: String = "",
    /** The PIN's hash and salt, the unlock period and the Settings lock; [ParentalSettings.toString] leaves the hash and salt out. */
    val parental: ParentalSettings = ParentalSettings(),
    /** Null when the other TV sent none (an older bundle): this TV then keeps its own. */
    val theme: AppTheme? = null,
    val showLogos: Boolean? = null,
    val showNumbers: Boolean? = null,
    val panelOpacity: PanelOpacity? = null,
    val panelHideSeconds: Int? = null,
) {
    fun applyTo(s: AppSettings): AppSettings = s.copy(
        playlistUpdateHours = playlistUpdateHours,
        playlistUpdateOnStart = playlistUpdateOnStart,
        lastChannelOnStart = lastChannelOnStart,
        confirmExit = confirmExit,
        checkForUpdates = checkForUpdates,
        userAgent = userAgent,
        udpProxy = udpProxy,
        epgUpdateHours = epgUpdateHours,
        epgUpdateOnStart = epgUpdateOnStart,
        epgUpdateOnPlaylistChange = epgUpdateOnPlaylistChange,
        epgPastDays = epgPastDays,
        epgStoreDescriptions = epgStoreDescriptions,
        playback = s.playback.copy(
            bufferPreset = bufferPreset,
            audioLanguage = audioLanguage,
            subtitleLanguage = subtitleLanguage,
            subtitleStyle = subtitleStyle,
            pipOnHome = pipOnHome,
            autoPlayNext = autoPlayNext,
        ),
        remote = remote,
        reminderLeadMin = reminderLeadMin,
        reminderAutoSwitch = reminderAutoSwitch,
        padBeforeMin = padBeforeMin,
        padAfterMin = padAfterMin,
        tmdbKey = tmdbKey.trim().ifEmpty { s.tmdbKey },
        parental = parental,
        appearance = s.appearance.copy(
            theme = theme ?: s.appearance.theme,
            showLogos = showLogos ?: s.appearance.showLogos,
            showNumbers = showNumbers ?: s.appearance.showNumbers,
            panelOpacity = panelOpacity ?: s.appearance.panelOpacity,
            panelHideSeconds = panelHideSeconds ?: s.appearance.panelHideSeconds,
        ),
    ).let(::applyStorageTo)

    /**
     * Only a network folder travels, and only its own protocol's fields: without one (the other TV records
     * elsewhere, or the bundle is older than recording) this TV keeps its own storage and logins, and an SMB
     * folder leaves this TV's NFS settings alone (and the other way round).
     */
    private fun applyStorageTo(s: AppSettings): AppSettings = when (recordStorage) {
        StorageKind.SMB -> s.copy(
            recordStorage = recordStorage,
            smbHost = smbHost,
            smbShare = smbShare,
            smbFolder = smbFolder,
            smbUser = smbUser,
            smbPassword = smbPassword,
            smbDomain = smbDomain,
        )
        StorageKind.NFS -> s.copy(recordStorage = recordStorage, nfsHost = nfsHost, nfsExport = nfsExport, nfsFolder = nfsFolder)
        else -> s
    }

    override fun toString() = "SetupSettings(<hidden>)"

    companion object {
        fun from(s: AppSettings) = SetupSettings(
            playlistUpdateHours = s.playlistUpdateHours,
            playlistUpdateOnStart = s.playlistUpdateOnStart,
            lastChannelOnStart = s.lastChannelOnStart,
            confirmExit = s.confirmExit,
            checkForUpdates = s.checkForUpdates,
            userAgent = s.userAgent,
            udpProxy = s.udpProxy,
            epgUpdateHours = s.epgUpdateHours,
            epgUpdateOnStart = s.epgUpdateOnStart,
            epgUpdateOnPlaylistChange = s.epgUpdateOnPlaylistChange,
            epgPastDays = s.epgPastDays,
            epgStoreDescriptions = s.epgStoreDescriptions,
            bufferPreset = s.playback.bufferPreset,
            audioLanguage = s.playback.audioLanguage,
            subtitleLanguage = s.playback.subtitleLanguage,
            subtitleStyle = s.playback.subtitleStyle,
            pipOnHome = s.playback.pipOnHome,
            autoPlayNext = s.playback.autoPlayNext,
            remote = s.remote,
            recordStorage = s.recordStorage.takeIf { it == StorageKind.SMB || it == StorageKind.NFS } ?: StorageKind.NONE,
            // Only the folder in use travels: an unused SMB login never leaves this TV.
            smbHost = s.smbHost.ifSmb(s),
            smbShare = s.smbShare.ifSmb(s),
            smbFolder = s.smbFolder.ifSmb(s),
            smbUser = s.smbUser.ifSmb(s),
            smbPassword = s.smbPassword.ifSmb(s),
            smbDomain = s.smbDomain.ifSmb(s),
            nfsHost = s.nfsHost.ifNfs(s),
            nfsExport = s.nfsExport.ifNfs(s),
            nfsFolder = s.nfsFolder.ifNfs(s),
            reminderLeadMin = s.reminderLeadMin,
            reminderAutoSwitch = s.reminderAutoSwitch,
            padBeforeMin = s.padBeforeMin,
            padAfterMin = s.padAfterMin,
            tmdbKey = s.tmdbKey,
            parental = s.parental,
            theme = s.appearance.theme,
            showLogos = s.appearance.showLogos,
            showNumbers = s.appearance.showNumbers,
            panelOpacity = s.appearance.panelOpacity,
            panelHideSeconds = s.appearance.panelHideSeconds,
        )

        private fun String.ifSmb(s: AppSettings) = if (s.recordStorage == StorageKind.SMB) this else ""

        private fun String.ifNfs(s: AppSettings) = if (s.recordStorage == StorageKind.NFS) this else ""
    }
}

/** [this] with [other]'s recording storage: where to record, and the network folder logins. */
internal fun AppSettings.withStorageOf(other: AppSettings): AppSettings = copy(
    recordStorage = other.recordStorage,
    smbHost = other.smbHost,
    smbShare = other.smbShare,
    smbFolder = other.smbFolder,
    smbUser = other.smbUser,
    smbPassword = other.smbPassword,
    smbDomain = other.smbDomain,
    nfsHost = other.nfsHost,
    nfsExport = other.nfsExport,
    nfsFolder = other.nfsFolder,
)

/**
 * Every stored field, sorted into copied and not copied. A test fails when a new field is in
 * neither list, so each one is a deliberate choice.
 */
internal object SetupFields {
    val APP_COPIED = setOf(
        "playlistUpdateHours", "playlistUpdateOnStart", "lastChannelOnStart", "confirmExit", "checkForUpdates",
        "userAgent", "udpProxy", "epgUpdateHours", "epgUpdateOnStart", "epgUpdateOnPlaylistChange", "epgPastDays",
        "epgStoreDescriptions", "remote",
        // The storage kind travels only as SMB or NFS (otherwise as none).
        "recordStorage", "smbHost", "smbShare", "smbFolder", "smbUser", "smbPassword", "smbDomain",
        "nfsHost", "nfsExport", "nfsFolder", "reminderLeadMin", "reminderAutoSwitch", "padBeforeMin", "padAfterMin",
        // A blank key leaves the receiving TV's own in place.
        "tmdbKey",
        // The PIN's hash and salt, unlock period and Settings lock (split field by field below).
        "parental",
        // Split field by field below.
        "playback",
        // Split field by field below.
        "appearance",
    )

    /** This TV's identity and personal state, and the USB folder (a device-specific address). */
    val APP_NOT_COPIED = setOf("lastGuideScope", "activeProfile", "kidsAtExit", "profilesHintShown", "castAllowJoin", "castTvName", "onboardingSkipped", "usbTreeUri", "askedNotifications", "openOnBoot", "openOnWake")

    /** Whether this TV keeps favourites and My list in step with its linked TVs is each TV's own choice. */
    val LINK_NOT_COPIED = setOf("syncEnabled")

    val APPEARANCE_COPIED = setOf("theme", "showLogos", "showNumbers", "panelOpacity", "panelHideSeconds")

    /**
     * textSize, rowHeight: depend on this TV's screen size and distance.
     * language: each TV may be used by different people.
     */
    val APPEARANCE_NOT_COPIED = setOf("textSize", "rowHeight", "language")

    val PLAYBACK_COPIED = setOf("bufferPreset", "audioLanguage", "subtitleLanguage", "subtitleStyle", "pipOnHome", "autoPlayNext")

    /** Hardware-specific; the pause-live choices depend on this TV's own disk and USB drive. */
    val PLAYBACK_NOT_COPIED = setOf(
        "videoDecoder", "colourMode", "audioDecoder", "autoFrameRate", "preferSurround", "passthrough", "decodeDtsToPcm",
        "tunneling", "audioDelayMs", "pauseLive", "pauseMinutes", "pauseWhere",
    )

    /** Sent field by field; a new one must be added to the wire form too. */
    val SUBTITLE_STYLE_COPIED = setOf("size", "colour", "background", "edge")

    val REMOTE_COPIED = setOf("mediaKeysSeek", "rwRewindsLive", "leftRightSeek", "leftRewindsLive", "bindings")

    /** `url` is not sent for a local-file playlist: its contents are. */
    val PLAYLIST_COPIED = setOf(
        "name", "type", "url", "xtreamServer", "xtreamUser", "xtreamPass", "manualEpgUrl", "enabled", "userAgent", "updateHours",
        "updateOnStart", "useSourceEpg", "mac", "portalLogin", "portalPassword", "portalSerial", "portalDeviceId",
        "portalDeviceId2", "portalSignature",
        "connectionsAllowed", "xtreamFormat", "xtreamVod",
    )

    /**
     * The row id (new on import), values the next refresh or login fills in again, the key
     * carry-over flag and the portal session (each TV makes its own).
     */
    val PLAYLIST_NOT_COPIED = setOf(
        "id", "epgUrlsFromSource", "lastRefreshedAt", "lastError", "rekeyPending",
        "portalEndpoint", "portalToken", "xtreamTimeZone", "xtreamArchiveExt",
        "accountMaxConnections", "accountStatus", "accountExpiresAt", "vodError", "vodUpdatedAt",
    )

    val CHANNEL_EDIT_COPIED = setOf(
        "playlistId", "channelKey", "hidden", "customName", "customLogo", "epgOverride", "epgShiftMinutes",
        "position", "aspectMode", "locked",
    )

    /** Hardware-specific decoders, and the per-channel external player. */
    val CHANNEL_EDIT_NOT_COPIED = setOf("videoDecoder", "audioDecoder", "externalPlayer")

    val GROUP_EDIT_COPIED = setOf("playlistId", "groupTitle", "hidden", "customName", "position", "sortMode", "locked")

    /** Only a locked show has a row on the wire. */
    val SHOW_PREFS_COPIED = setOf("playlistId", "showKey", "locked")

    val PARENTAL_COPIED = setOf("pinHash", "pinSalt", "unlockMinutes", "settingsLock")

    /** A profile travels as its identity and look; the stamps, the creation time and the merge pointer are this TV's bookkeeping. */
    val PROFILE_COPIED = setOf("id", "name", "colour", "kids")
    val PROFILE_NOT_COPIED = setOf("deleted", "stamp", "stampNode", "createdAt", "mergedInto")

    /** A favourite's place is its order on the wire. Progress, My list, dismissals and history are not copied. */
    val FAVOURITE_COPIED = setOf("playlistId", "channelKey", "profileId", "addedAt")
    val FAVOURITE_NOT_COPIED = setOf("position")
}

/**
 * The setup's wire form: one JSON object written and read with Moshi's streaming API. File
 * contents are Base64.
 */
object SetupJson {
    /** Bytes per Base64 chunk; a multiple of 3, so the chunks join into one valid Base64 text. */
    private const val BASE64_CHUNK = 3 * 16 * 1024

    /** Base64 characters decoded at a time; a multiple of 4, so each chunk decodes on its own. */
    private const val BASE64_TEXT_CHUNK = 4 * 16 * 1024L

    private const val QUOTE = '"'.code.toByte()

    /**
     * Writes the JSON twice: once only to count its bytes, then into an array of exactly that
     * size. The peak is the bundle plus one copy of its text, never a buffer and a copy of it.
     */
    fun encode(b: SetupBundle): ByteArray {
        val counter = CountingSink()
        write(b, counter.buffer())
        require(counter.count <= Int.MAX_VALUE - 8) { "Setup too large" }
        val out = ByteArray(counter.count.toInt())
        write(b, ArrayOutputStream(out).sink().buffer())
        return out
    }

    private fun write(b: SetupBundle, sink: BufferedSink) {
        JsonWriter.of(sink).use { w -> writeBundle(w, b) }
    }

    /** Writes [b] as one JSON object at [w]'s position (nulls are written: readers need every key). */
    internal fun writeBundle(w: JsonWriter, b: SetupBundle) {
        w.serializeNulls = true
        w.beginObject()
        w.name("version").value(b.version.toLong())
        w.name("fromName").value(b.fromName)
        w.name("skippedFiles").value(b.skippedFiles.toLong())
        w.name("settings")
        writeSettings(w, b.settings)
        w.name("playlists").beginArray()
        b.playlists.forEach { writePlaylist(w, it) }
        w.endArray()
        w.name("favourites").beginArray()
        b.favourites.forEach { f ->
            w.beginObject()
            w.name("playlist").value(f.playlist.toLong())
            w.name("key").value(f.key)
            w.name("addedAt").value(f.addedAtMs)
            w.name("profile").value(f.profile)
            w.endObject()
        }
        w.endArray()
        w.name("profiles").beginArray()
        b.profiles.forEach { p ->
            w.beginObject()
            w.name("id").value(p.id)
            w.name("name").value(p.name)
            w.name("colour").value(p.colour.toLong())
            w.name("kids").value(p.kids)
            w.endObject()
        }
        w.endArray()
        w.endObject()
    }

    private class CountingSink : Sink {
        var count = 0L
            private set

        override fun write(source: Buffer, byteCount: Long) {
            count += byteCount
            source.skip(byteCount)
        }

        override fun flush() = Unit
        override fun timeout(): Timeout = Timeout.NONE
        override fun close() = Unit
    }

    /** Fills [array] exactly; a size mismatch means the two passes disagreed. */
    private class ArrayOutputStream(private val array: ByteArray) : OutputStream() {
        private var position = 0

        override fun write(b: Int) {
            if (position >= array.size) throw IOException("Setup size changed while writing") // not UI text
            array[position++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > array.size - position) throw IOException("Setup size changed while writing") // not UI text
            System.arraycopy(b, off, array, position, len)
            position += len
        }

        override fun close() {
            if (position != array.size) throw IOException("Setup size changed while writing") // not UI text
        }
    }

    /** [decode] from an array. */
    fun decode(
        bytes: ByteArray,
        stage: () -> Pair<File, OutputStream>?,
        maxFileBytes: Int = MAX_SETUP_FILE_BYTES,
        maxTotalFileBytes: Int = MAX_SETUP_TOTAL_FILE_BYTES,
    ): SetupBundle? = decode(bytes.inputStream(), stage, maxFileBytes, maxTotalFileBytes)

    /**
     * Reads a bundle from [input] (closed when done). Each file's contents are Base64-decoded in
     * chunks straight into a temp file from [stage] (null: none could be made), so neither a file
     * nor its text is ever held whole in memory. A file past [maxFileBytes], or past
     * [maxTotalFileBytes] with the earlier ones, is dropped as it is written and its playlist is
     * left out and counted in [SetupBundle.skippedFiles].
     *
     * Null on garbage, a missing or malformed field, or a version outside [SetupBundle.MIN_VERSION]..[SetupBundle.VERSION]
     * (checked first, before anything else is read). On null every staged temp is gone.
     */
    fun decode(
        input: InputStream,
        stage: () -> Pair<File, OutputStream>?,
        maxFileBytes: Int = MAX_SETUP_FILE_BYTES,
        maxTotalFileBytes: Int = MAX_SETUP_TOTAL_FILE_BYTES,
    ): SetupBundle? {
        var bundle: SetupBundle? = null
        try {
            JsonReader.of(input.source().buffer()).use { r ->
                val read = readBundleValue(r, stage, maxFileBytes, maxTotalFileBytes)
                if (read !is BundleRead.Ok) return null
                bundle = read.bundle
                if (r.peek() != JsonReader.Token.END_DOCUMENT) throw JsonDataException("trailing data") // not UI text
            }
        } catch (_: Exception) {
            // Trailing data, or the input failing as it is closed.
            bundle?.discardFiles()
            return null
        }
        return bundle
    }

    /** What [readBundleValue] found. */
    internal sealed interface BundleRead {
        data class Ok(val bundle: SetupBundle) : BundleRead

        /** The bundle's first key is a numeric version outside the readable range; nothing after it was read. */
        data class OtherVersion(val version: Long) : BundleRead

        data object Malformed : BundleRead

        /** An I/O error from the source or from staging a file (not malformed JSON, nor input ending early). */
        data class Failed(val error: IOException) : BundleRead
    }

    /**
     * Reads one bundle object at [r]'s position, staging file contents as [decode] does. The version
     * comes first: another one is reported as [BundleRead.OtherVersion] before anything else is read.
     * On any result but [BundleRead.Ok] every staged temp is gone.
     */
    internal fun readBundleValue(
        r: JsonReader,
        stage: () -> Pair<File, OutputStream>?,
        maxFileBytes: Int = MAX_SETUP_FILE_BYTES,
        maxTotalFileBytes: Int = MAX_SETUP_TOTAL_FILE_BYTES,
    ): BundleRead {
        val d = Decoding(stage, maxFileBytes.toLong(), maxTotalFileBytes.toLong())
        val read = try {
            readBundle(r, d)
        } catch (e: IOException) {
            // Malformed JSON (JsonEncodingException) or input that ends early is no setup; any other
            // I/O error is the source's or the disk's (a full disk, a failing source).
            if (e is JsonEncodingException || e is EOFException) BundleRead.Malformed else BundleRead.Failed(e)
        } catch (_: Exception) {
            // JsonDataException, NumberFormatException and the like: no setup this version can use.
            BundleRead.Malformed
        }
        if (read !is BundleRead.Ok) d.staged.forEach { runCatching { it.delete() } }
        return read
    }

    /** One decode's file staging. */
    private class Decoding(val stage: () -> Pair<File, OutputStream>?, val maxFile: Long, val maxTotal: Long) {
        val staged = ArrayList<File>()
        var total = 0L
    }

    /** Marks a file playlist whose contents were past the caps (compared by identity). */
    private val DROPPED = SetupFile(ByteArray(0))

    /** Leaves out the playlists whose file was dropped, and their favourites. */
    private fun SetupBundle.withoutDropped(): SetupBundle {
        val keep = playlists.indices.filter { playlists[it].file !== DROPPED }
        if (keep.size == playlists.size) return this
        val position = keep.withIndex().associate { (newIndex, oldIndex) -> oldIndex to newIndex }
        return copy(
            playlists = keep.map { playlists[it] },
            favourites = favourites.mapNotNull { f -> position[f.playlist]?.let { f.copy(playlist = it) } },
            skippedFiles = skippedFiles + (playlists.size - keep.size),
        )
    }

    /**
     * Leaves out the favourites of a profile the bundle does not list (the original profile when it lists none), so
     * every favourite names a profile the importer knows what to do with.
     */
    private fun SetupBundle.withKnownProfilesOnly(): SetupBundle {
        val known = if (profiles.isEmpty()) setOf(ProfileId.MAIN.value) else profiles.map { it.id }.toSet()
        return if (favourites.all { it.profile in known }) this else copy(favourites = favourites.filter { it.profile in known })
    }

    private fun SetupBundle.isConsistent(): Boolean =
        version in SetupBundle.MIN_VERSION..SetupBundle.VERSION &&
            skippedFiles >= 0 &&
            favourites.all { it.playlist in playlists.indices } &&
            playlists.all { (it.type == PlaylistType.M3U_FILE) == (it.file != null) }

    // --- writing ---

    private fun writeSettings(w: JsonWriter, s: SetupSettings) {
        w.beginObject()
        w.name("playlistUpdateHours").value(s.playlistUpdateHours.toLong())
        w.name("playlistUpdateOnStart").value(s.playlistUpdateOnStart)
        w.name("lastChannelOnStart").value(s.lastChannelOnStart)
        w.name("confirmExit").value(s.confirmExit)
        w.name("checkForUpdates").value(s.checkForUpdates)
        w.name("userAgent").value(s.userAgent)
        w.name("udpProxy").value(s.udpProxy)
        w.name("epgUpdateHours").value(s.epgUpdateHours.toLong())
        w.name("epgUpdateOnStart").value(s.epgUpdateOnStart)
        w.name("epgUpdateOnPlaylistChange").value(s.epgUpdateOnPlaylistChange)
        w.name("epgPastDays").value(s.epgPastDays.toLong())
        w.name("epgStoreDescriptions").value(s.epgStoreDescriptions)
        w.name("bufferPreset").value(s.bufferPreset.name)
        w.name("audioLanguage").value(s.audioLanguage)
        w.name("subtitleLanguage").value(s.subtitleLanguage)
        w.name("subtitleSize").value(s.subtitleStyle.size.name)
        w.name("subtitleColour").value(s.subtitleStyle.colour.name)
        w.name("subtitleBackground").value(s.subtitleStyle.background.name)
        w.name("subtitleEdge").value(s.subtitleStyle.edge.name)
        w.name("pipOnHome").value(s.pipOnHome)
        w.name("autoPlayNext").value(s.autoPlayNext)
        w.name("mediaKeysSeek").value(s.remote.mediaKeysSeek)
        w.name("rwRewindsLive").value(s.remote.rwRewindsLive)
        w.name("leftRightSeek").value(s.remote.leftRightSeek)
        w.name("leftRewindsLive").value(s.remote.leftRewindsLive)
        w.name("bindings").value(encodeBindings(s.remote.bindings))
        w.name("recordStorage").value(s.recordStorage.name)
        w.name("smbHost").value(s.smbHost)
        w.name("smbShare").value(s.smbShare)
        w.name("smbFolder").value(s.smbFolder)
        w.name("smbUser").value(s.smbUser)
        w.name("smbPassword").value(s.smbPassword)
        w.name("smbDomain").value(s.smbDomain)
        w.name("nfsHost").value(s.nfsHost)
        w.name("nfsExport").value(s.nfsExport)
        w.name("nfsFolder").value(s.nfsFolder)
        w.name("reminderLeadMin").value(s.reminderLeadMin.toLong())
        w.name("reminderAutoSwitch").value(s.reminderAutoSwitch)
        w.name("padBeforeMin").value(s.padBeforeMin.toLong())
        w.name("padAfterMin").value(s.padAfterMin.toLong())
        w.name("tmdbKey").value(s.tmdbKey)
        w.name("parentalPinHash").value(s.parental.pinHash)
        w.name("parentalPinSalt").value(s.parental.pinSalt)
        w.name("parentalUnlockMinutes").value(s.parental.unlockMinutes.toLong())
        w.name("parentalSettingsLock").value(s.parental.settingsLock.name)
        w.name("appearanceTheme").value(s.theme?.name)
        w.name("appearanceShowLogos").value(s.showLogos)
        w.name("appearanceShowNumbers").value(s.showNumbers)
        w.name("appearancePanelOpacity").value(s.panelOpacity?.name)
        w.name("appearancePanelHideSeconds").value(s.panelHideSeconds?.toLong())
        w.endObject()
    }

    private fun writePlaylist(w: JsonWriter, p: SetupPlaylist) {
        w.beginObject()
        w.name("name").value(p.name)
        w.name("type").value(p.type.name)
        w.name("url").value(p.url)
        w.name("xtreamServer").value(p.xtreamServer)
        w.name("xtreamUser").value(p.xtreamUser)
        w.name("xtreamPass").value(p.xtreamPass)
        w.name("manualEpgUrl").value(p.manualEpgUrl)
        w.name("enabled").value(p.enabled)
        w.name("userAgent").value(p.userAgent)
        w.name("updateHours").value(p.updateHours?.toLong())
        w.name("updateOnStart").value(p.updateOnStart)
        w.name("useSourceEpg").value(p.useSourceEpg)
        w.name("mac").value(p.mac)
        w.name("portalLogin").value(p.portalLogin)
        w.name("portalPassword").value(p.portalPassword)
        w.name("portalSerial").value(p.portalSerial)
        w.name("portalDeviceId").value(p.portalDeviceId)
        w.name("portalDeviceId2").value(p.portalDeviceId2)
        w.name("portalSignature").value(p.portalSignature)
        w.name("connectionsAllowed").value(p.connectionsAllowed?.toLong())
        w.name("xtreamFormat").value(p.xtreamFormat)
        w.name("xtreamVod").value(p.xtreamVod)
        w.name("file")
        val file = p.file
        if (file == null) {
            w.nullValue()
        } else {
            w.beginObject()
            w.name("data")
            writeBase64(w, file)
            w.endObject()
        }
        w.name("guideLinks").beginArray()
        p.guideLinks.forEach { w.value(it) }
        w.endArray()
        w.name("channelEdits").beginArray()
        p.channelEdits.forEach { e ->
            w.beginObject()
            w.name("key").value(e.key)
            w.name("hidden").value(e.hidden)
            w.name("customName").value(e.customName)
            w.name("customLogo").value(e.customLogo)
            w.name("epgOverride").value(e.epgOverride)
            w.name("epgShiftMinutes").value(e.epgShiftMinutes.toLong())
            w.name("position").value(e.position?.toLong())
            w.name("aspectMode").value(e.aspectMode?.name)
            w.name("locked").value(e.locked)
            w.endObject()
        }
        w.endArray()
        w.name("groupEdits").beginArray()
        p.groupEdits.forEach { g ->
            w.beginObject()
            w.name("title").value(g.title)
            w.name("hidden").value(g.hidden)
            w.name("customName").value(g.customName)
            w.name("position").value(g.position?.toLong())
            w.name("sortMode").value(g.sortMode.name)
            w.name("locked").value(g.locked)
            w.endObject()
        }
        w.endArray()
        w.name("showLocks").beginArray()
        p.showLocks.forEach { l ->
            w.beginObject()
            w.name("showKey").value(l.showKey)
            w.endObject()
        }
        w.endArray()
        w.endObject()
    }

    /** Streams the file's Base64 text in chunks (a staged file is read from disk as it goes). */
    private fun writeBase64(w: JsonWriter, file: SetupFile) {
        w.valueSink().use { sink ->
            sink.writeUtf8("\"")
            file.open().source().buffer().use { source ->
                var left = file.size
                while (left > 0) {
                    val n = minOf(BASE64_CHUNK.toLong(), left)
                    sink.writeUtf8(source.readByteString(n).base64())
                    left -= n
                }
            }
            sink.writeUtf8("\"")
        }
    }

    // --- reading ---

    private fun readBundle(r: JsonReader, d: Decoding): BundleRead {
        var fromName: String? = null
        var skipped = 0
        var settings: SetupSettings? = null
        var playlists: List<SetupPlaylist>? = null
        var favourites: List<SetupFavourite>? = null
        var profiles: List<SetupProfile?> = emptyList()
        r.beginObject()
        // The version comes first: another version is turned away before anything else is read.
        if (!r.hasNext() || r.nextName() != "version") return BundleRead.Malformed
        if (r.peek() != JsonReader.Token.NUMBER) return BundleRead.Malformed
        val version = r.nextLong()
        if (version !in SetupBundle.MIN_VERSION.toLong()..SetupBundle.VERSION.toLong()) return BundleRead.OtherVersion(version)
        while (r.hasNext()) {
            when (r.nextName()) {
                "version" -> throw JsonDataException("repeated version") // not UI text
                "fromName" -> fromName = r.string()
                "skippedFiles" -> skipped = r.nextInt()
                "settings" -> settings = readSettings(r)
                "playlists" -> playlists = r.list { readPlaylist(it, d) }
                "favourites" -> favourites = r.list { readFavourite(it) }
                "profiles" -> profiles = r.list { readProfile(it) }
                else -> r.skipValue()
            }
        }
        r.endObject()
        val bundle = SetupBundle(
            version = version.toInt(),
            fromName = fromName ?: return BundleRead.Malformed,
            playlists = playlists ?: return BundleRead.Malformed,
            favourites = favourites ?: return BundleRead.Malformed,
            settings = settings ?: return BundleRead.Malformed,
            skippedFiles = skipped,
            profiles = profiles.filterNotNull().distinctBy { it.id },
        ).withKnownProfilesOnly().withoutDropped()
        return if (bundle.isConsistent()) BundleRead.Ok(bundle) else BundleRead.Malformed
    }

    private fun readSettings(r: JsonReader): SetupSettings {
        val v = r.fields()
        val d = AppSettings()
        val dp = d.playback
        val ds = dp.subtitleStyle
        val dr = d.remote
        return SetupSettings(
            playlistUpdateHours = v.int("playlistUpdateHours") ?: d.playlistUpdateHours,
            playlistUpdateOnStart = v.bool("playlistUpdateOnStart") ?: d.playlistUpdateOnStart,
            lastChannelOnStart = v.bool("lastChannelOnStart") ?: d.lastChannelOnStart,
            confirmExit = v.bool("confirmExit") ?: d.confirmExit,
            checkForUpdates = v.bool("checkForUpdates") ?: d.checkForUpdates,
            userAgent = v.string("userAgent"),
            udpProxy = v.string("udpProxy"),
            epgUpdateHours = v.int("epgUpdateHours") ?: d.epgUpdateHours,
            epgUpdateOnStart = v.bool("epgUpdateOnStart") ?: d.epgUpdateOnStart,
            epgUpdateOnPlaylistChange = v.bool("epgUpdateOnPlaylistChange") ?: d.epgUpdateOnPlaylistChange,
            epgPastDays = v.int("epgPastDays") ?: d.epgPastDays,
            epgStoreDescriptions = v.bool("epgStoreDescriptions") ?: d.epgStoreDescriptions,
            bufferPreset = v.enum("bufferPreset", dp.bufferPreset),
            audioLanguage = v.string("audioLanguage"),
            subtitleLanguage = v.string("subtitleLanguage"),
            subtitleStyle = SubtitleStyle(
                size = v.enum<SubtitleSize>("subtitleSize", ds.size),
                colour = v.enum<SubtitleColour>("subtitleColour", ds.colour),
                background = v.enum<SubtitleBackground>("subtitleBackground", ds.background),
                edge = v.enum<SubtitleEdge>("subtitleEdge", ds.edge),
            ),
            pipOnHome = v.bool("pipOnHome") ?: dp.pipOnHome,
            autoPlayNext = v.bool("autoPlayNext") ?: dp.autoPlayNext,
            remote = RemoteSettings(
                mediaKeysSeek = v.bool("mediaKeysSeek") ?: dr.mediaKeysSeek,
                rwRewindsLive = v.bool("rwRewindsLive") ?: dr.rwRewindsLive,
                leftRightSeek = v.bool("leftRightSeek") ?: dr.leftRightSeek,
                leftRewindsLive = v.bool("leftRewindsLive") ?: dr.leftRewindsLive,
                bindings = decodeBindings(v.string("bindings")),
            ),
            recordStorage = v.enum("recordStorage", StorageKind.NONE).takeIf { it == StorageKind.SMB || it == StorageKind.NFS }
                ?: StorageKind.NONE,
            smbHost = v.string("smbHost") ?: d.smbHost,
            smbShare = v.string("smbShare") ?: d.smbShare,
            smbFolder = v.string("smbFolder") ?: d.smbFolder,
            smbUser = v.string("smbUser") ?: d.smbUser,
            smbPassword = v.string("smbPassword") ?: d.smbPassword,
            smbDomain = v.string("smbDomain") ?: d.smbDomain,
            nfsHost = v.string("nfsHost") ?: d.nfsHost,
            nfsExport = v.string("nfsExport") ?: d.nfsExport,
            nfsFolder = v.string("nfsFolder") ?: d.nfsFolder,
            reminderLeadMin = v.int("reminderLeadMin")?.takeIf { it in REMINDER_LEAD_CHOICES } ?: d.reminderLeadMin,
            reminderAutoSwitch = v.bool("reminderAutoSwitch") ?: d.reminderAutoSwitch,
            padBeforeMin = v.int("padBeforeMin")?.takeIf { it in AppSettings.PAD_CHOICES } ?: d.padBeforeMin,
            padAfterMin = v.int("padAfterMin")?.takeIf { it in AppSettings.PAD_CHOICES } ?: d.padAfterMin,
            tmdbKey = v.string("tmdbKey") ?: d.tmdbKey,
            parental = readParental(v),
            theme = v.enumOrNull<AppTheme>("appearanceTheme"),
            showLogos = v.bool("appearanceShowLogos"),
            showNumbers = v.bool("appearanceShowNumbers"),
            panelOpacity = v.enumOrNull<PanelOpacity>("appearancePanelOpacity"),
            panelHideSeconds = v.int("appearancePanelHideSeconds")?.takeIf { it in PANEL_HIDE_SECONDS },
        )
    }

    /**
     * Strict: a bundle that doesn't carry every parental field is no bundle, so a copy can't quietly
     * leave this TV without the sender's PIN or with a PIN that opens nothing.
     */
    private fun readParental(v: Fields): ParentalSettings {
        val hash = v.requireKey("parentalPinHash").string("parentalPinHash")
        val salt = v.requireKey("parentalPinSalt").string("parentalPinSalt")
        // The two go together, and what is there must be Base64 of a PIN hash (32 bytes) and its salt (16).
        if ((hash == null) != (salt == null)) throw JsonDataException("PIN hash and salt") // not UI text
        if (hash != null && hash.decodeBase64()?.size != PinHasher.HASH_BYTES) throw JsonDataException("PIN hash") // not UI text
        if (salt != null && salt.decodeBase64()?.size != PinHasher.SALT_BYTES) throw JsonDataException("PIN salt") // not UI text
        val minutes = v.requireKey("parentalUnlockMinutes").int("parentalUnlockMinutes")
            ?.takeIf { it in UNLOCK_CHOICES } ?: throw JsonDataException("unlock minutes") // not UI text
        val lock = v.requireKey("parentalSettingsLock").string("parentalSettingsLock")
            ?.let { name -> SettingsLock.entries.firstOrNull { it.name == name } } ?: throw JsonDataException("settings lock") // not UI text
        return ParentalSettings(pinHash = hash, pinSalt = salt, unlockMinutes = minutes, settingsLock = lock)
    }

    private fun readPlaylist(r: JsonReader, d: Decoding): SetupPlaylist {
        val fields = HashMap<String, Any?>()
        var file: SetupFile? = null
        var links: List<String> = emptyList()
        var channelEdits: List<SetupChannelEdit> = emptyList()
        var groupEdits: List<SetupGroupEdit> = emptyList()
        var showLocks: List<SetupShowLock>? = null
        r.beginObject()
        while (r.hasNext()) {
            when (val name = r.nextName()) {
                "file" -> file = if (r.peek() == JsonReader.Token.NULL) r.nextNull() else readFile(r, d)
                "guideLinks" -> links = r.list { it.string() ?: throw JsonDataException("null link") } // not UI text
                "channelEdits" -> channelEdits = r.list { readChannelEdit(it) }
                "groupEdits" -> groupEdits = r.list { readGroupEdit(it) }
                "showLocks" -> showLocks = r.list { readShowLock(it) }
                else -> fields[name] = r.scalar()
            }
        }
        r.endObject()
        val v = Fields(fields)
        return SetupPlaylist(
            name = v.string("name") ?: throw JsonDataException("no name"), // not UI text
            type = PlaylistType.entries.firstOrNull { it.name == v.string("type") } ?: throw JsonDataException("type"),
            url = v.string("url"),
            xtreamServer = v.string("xtreamServer"),
            xtreamUser = v.string("xtreamUser"),
            xtreamPass = v.string("xtreamPass"),
            manualEpgUrl = v.string("manualEpgUrl"),
            enabled = v.bool("enabled") ?: true,
            userAgent = v.string("userAgent"),
            updateHours = v.int("updateHours"),
            updateOnStart = v.bool("updateOnStart"),
            useSourceEpg = v.bool("useSourceEpg") ?: true,
            mac = v.string("mac"),
            portalLogin = v.string("portalLogin"),
            portalPassword = v.string("portalPassword"),
            portalSerial = v.string("portalSerial"),
            portalDeviceId = v.string("portalDeviceId"),
            portalDeviceId2 = v.string("portalDeviceId2"),
            portalSignature = v.string("portalSignature"),
            connectionsAllowed = v.int("connectionsAllowed"),
            xtreamFormat = v.string("xtreamFormat")?.takeIf { it == "hls" },
            xtreamVod = v.bool("xtreamVod") ?: true,
            file = file,
            guideLinks = links,
            channelEdits = channelEdits,
            groupEdits = groupEdits,
            showLocks = showLocks ?: throw JsonDataException("no showLocks"), // not UI text
        )
    }

    private fun readFile(r: JsonReader, d: Decoding): SetupFile {
        var file: SetupFile? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "data" -> {
                    if (file != null) throw JsonDataException("repeated data") // not UI text
                    file = stageBase64(r, d)
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        return file ?: throw JsonDataException("no data") // not UI text
    }

    /** Decodes the Base64 value into a new temp file; [DROPPED] (temp removed) past the caps. */
    private fun stageBase64(r: JsonReader, d: Decoding): SetupFile {
        val (temp, out) = d.stage() ?: throw IOException("No temp file") // not UI text
        d.staged += temp
        val budget = minOf(d.maxFile, d.maxTotal - d.total)
        val written = out.use { readBase64(r, it, budget) }
        if (written < 0) {
            temp.delete()
            d.staged -= temp
            return DROPPED
        }
        d.total += written
        return SetupFile(temp, written)
    }

    /**
     * Decodes a Base64 string value chunk by chunk from the raw JSON into [out], so neither the
     * text nor the contents are ever held whole. Returns the bytes written, or -1 once they would
     * pass [budget] (writing stops; the rest is still read and checked). Base64 needs no JSON
     * escapes; anything else in it is malformed.
     */
    private fun readBase64(r: JsonReader, out: OutputStream, budget: Long): Long {
        if (r.peek() != JsonReader.Token.STRING) throw JsonDataException("expected Base64") // not UI text
        r.nextSource().use { raw ->
            if (raw.readByte() != QUOTE) throw JsonDataException("expected Base64") // not UI text
            var written = 0L
            var over = false
            while (true) {
                // Looks no further than one chunk ahead, so at most a chunk is buffered.
                val end = raw.indexOf(QUOTE, 0, BASE64_TEXT_CHUNK)
                val n = when {
                    end >= 0 -> end
                    raw.request(BASE64_TEXT_CHUNK) -> BASE64_TEXT_CHUNK
                    else -> throw JsonDataException("unterminated")
                }
                if (n % 4 != 0L) throw JsonDataException("bad Base64") // not UI text
                if (n > 0) {
                    val chunk = raw.readUtf8(n).decodeBase64() ?: throw JsonDataException("bad Base64") // not UI text
                    if (!over && written + chunk.size > budget) over = true
                    if (!over) {
                        chunk.write(out)
                        written += chunk.size
                    }
                }
                if (end >= 0) break
            }
            raw.readByte()
            if (!raw.exhausted()) throw JsonDataException("trailing data") // not UI text
            return if (over) -1 else written
        }
    }

    private fun readChannelEdit(r: JsonReader): SetupChannelEdit {
        val v = r.fields()
        return SetupChannelEdit(
            key = v.string("key") ?: throw JsonDataException("no key"), // not UI text
            hidden = v.bool("hidden") ?: false,
            customName = v.string("customName"),
            customLogo = v.string("customLogo"),
            epgOverride = v.string("epgOverride"),
            epgShiftMinutes = v.int("epgShiftMinutes") ?: 0,
            position = v.int("position"),
            aspectMode = v.string("aspectMode")?.let { s -> AspectMode.entries.firstOrNull { it.name == s } },
            locked = v.requireKey("locked").bool("locked") ?: throw JsonDataException("locked"),
        )
    }

    private fun readGroupEdit(r: JsonReader): SetupGroupEdit {
        val v = r.fields()
        return SetupGroupEdit(
            title = v.string("title") ?: throw JsonDataException("no title"), // not UI text
            hidden = v.bool("hidden") ?: false,
            customName = v.string("customName"),
            position = v.int("position"),
            sortMode = v.enum("sortMode", GroupSort.PLAYLIST),
            locked = v.requireKey("locked").bool("locked") ?: throw JsonDataException("locked"),
        )
    }

    private fun readShowLock(r: JsonReader): SetupShowLock {
        val v = r.fields()
        return SetupShowLock(v.string("showKey") ?: throw JsonDataException("no showKey")) // not UI text
    }

    private fun readFavourite(r: JsonReader): SetupFavourite {
        val v = r.fields()
        return SetupFavourite(
            playlist = v.int("playlist") ?: throw JsonDataException("no playlist"), // not UI text
            key = v.string("key") ?: throw JsonDataException("no key"), // not UI text
            addedAtMs = v.long("addedAt") ?: 0,
            // A missing profile is the original one's; an id that is not valid never matches a listed profile.
            profile = v.string("profile")?.let { ProfileId.parse(it)?.value ?: "" } ?: ProfileId.MAIN.value,
        )
    }

    /** A profile record that is not usable (a bad id, name or colour) is null: it is left out and the bundle still reads. */
    private fun readProfile(r: JsonReader): SetupProfile? {
        val v = r.fields()
        val id = v.string("id")?.let(ProfileId::parse) ?: return null
        // The length in characters is checked where the profile is stored; here only what keeps a message bounded.
        val clean = v.string("name")?.trim()?.also { if (it.isEmpty() || it.length > ProfileName.MAX_UNITS) return null }
        if (clean == null && id != ProfileId.MAIN) return null
        val colour = v.int("colour")?.takeIf { it in ProfileRepository.COLOURS } ?: return null
        return SetupProfile(id.value, clean, colour, v.bool("kids") ?: false)
    }

    private fun <T> JsonReader.list(item: (JsonReader) -> T): List<T> {
        val out = ArrayList<T>()
        beginArray()
        while (hasNext()) out += item(this)
        endArray()
        return out
    }

    /** A string or null; any other token is malformed. */
    private fun JsonReader.string(): String? = when (peek()) {
        JsonReader.Token.NULL -> nextNull()
        JsonReader.Token.STRING -> nextString()
        else -> throw JsonDataException("expected a string") // not UI text
    }

    /** A flat object of scalars (strings, whole numbers, booleans, nulls). */
    private fun JsonReader.fields(): Fields {
        val values = HashMap<String, Any?>()
        beginObject()
        while (hasNext()) values[nextName()] = scalar()
        endObject()
        return Fields(values)
    }

    private fun JsonReader.scalar(): Any? = when (peek()) {
        JsonReader.Token.STRING -> nextString()
        JsonReader.Token.NUMBER -> nextLong()
        JsonReader.Token.BOOLEAN -> nextBoolean()
        JsonReader.Token.NULL -> nextNull()
        else -> throw JsonDataException("expected a value") // not UI text
    }

    /** Typed reads of [fields]: a missing or null value is null, a value of the wrong type is malformed. */
    private class Fields(private val values: Map<String, Any?>) {
        private inline fun <reified T> typed(key: String): T? = when (val v = values[key]) {
            null -> null
            is T -> v
            else -> throw JsonDataException("wrong type") // not UI text
        }

        /** [this] when the object has [key] (even as null); a bundle that lacks it is malformed. */
        fun requireKey(key: String): Fields = also { if (key !in values) throw JsonDataException("missing $key") } // not UI text

        fun string(key: String): String? = typed(key)
        fun bool(key: String): Boolean? = typed(key)
        fun long(key: String): Long? = typed(key)
        fun int(key: String): Int? = long(key)?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else throw JsonDataException("range") }

        /** An unknown name (a newer version's value) gives [default]. */
        inline fun <reified E : Enum<E>> enum(key: String, default: E): E =
            enumOrNull<E>(key) ?: default

        /** An unknown or missing name is null. */
        inline fun <reified E : Enum<E>> enumOrNull(key: String): E? =
            string(key)?.let { s -> enumValues<E>().firstOrNull { it.name == s } }
    }
}
