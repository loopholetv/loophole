package io.github.loopholetv.ui.settings

import io.github.loopholetv.R
import io.github.loopholetv.data.db.EpgSourceEntity
import io.github.loopholetv.data.db.EpgStatusEntity
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.repo.EPG_NO_SOURCE
import io.github.loopholetv.data.repo.PORTAL_EPG_SOURCE
import io.github.loopholetv.data.repo.announcedEpgUrls
import io.github.loopholetv.data.repo.m3uSecrets
import io.github.loopholetv.data.repo.playlistSecrets
import io.github.loopholetv.data.xtream.NEVER_EXPIRES
import io.github.loopholetv.data.xtream.XtreamCredentials
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.knownMessage
import io.github.loopholetv.record.DEFAULT_CONNECTIONS
import io.github.loopholetv.util.redact
import java.time.ZoneId

/** One added guide link; [url] is redacted and safe to show. */
data class EpgSourceUi(val id: Long, val url: String)

/** One playlist's block on Settings → EPG. */
data class EpgUi(
    val playlistId: Long,
    val playlistName: String,
    /** False for a local file whose header announces no guide (nothing to turn on or off). */
    val showOwnGuide: Boolean,
    val useOwnGuide: Boolean,
    /** The playlist's announced guide links, redacted (the portal guide has none to show). */
    val ownGuide: List<String>,
    val sources: List<EpgSourceUi>,
    val updating: Boolean,
    /** Status line (redacted), or null when the guide was never loaded. */
    val statusText: UiText?,
    val statusIsError: Boolean,
)

internal class EpgUiBuilder(
    private val xtreamEpgUrl: (XtreamCredentials) -> String,
    private val zone: ZoneId,
) {
    fun build(p: PlaylistEntity, status: EpgStatusEntity?, added: List<EpgSourceEntity>, updating: Boolean): EpgUi {
        val announced = announcedEpgUrls(p, xtreamEpgUrl).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val secrets = playlistSecrets(p) + (announced + added.map { it.url }).flatMap(::m3uSecrets)
        val (text, isError) = when {
            updating -> UiText.Res(R.string.epg_updating) to false
            status == null -> null to false
            // On this page "add one in Settings → EPG" is no help, and it stayed after a link was
            // saved: simply no source yet shows nothing. Real update failures still show.
            !status.ok && status.message == EPG_NO_SOURCE -> null to false
            status.ok -> {
                val date: Any = status.updatedAt?.let { UiText.Moment(it, zone, R.string.format_backup_time) } ?: ""
                // e.g. "(1 of 2 guide sources failed)"; stored messages are already redacted.
                val note = status.message?.takeIf { it.isNotBlank() }?.let { knownMessage(redact(it, secrets)) }
                val args = listOfNotNull(status.matchedChannels, date, note)
                UiText.Plural(if (note == null) R.plurals.epg_updated else R.plurals.epg_updated_note, status.matchedChannels, args) to false
            }
            // Stored messages are already redacted; redact again so no source secret can ever show.
            else -> knownMessage(redact(status.message.orEmpty(), secrets)) to true
        }
        return EpgUi(
            playlistId = p.id,
            playlistName = p.name,
            showOwnGuide = !(p.type == PlaylistType.M3U_FILE && announced.isEmpty()),
            useOwnGuide = p.useSourceEpg,
            ownGuide = announced.filter { it != PORTAL_EPG_SOURCE }.map { redact(it, secrets) },
            sources = added.map { EpgSourceUi(it.id, redact(it.url, secrets)) },
            updating = updating,
            statusText = text,
            statusIsError = isError,
        )
    }
}

/** Builds a Playlists row: "<N> channels · <N> films · <N> shows · On|Off · <last update or error>". */
internal class PlaylistRowText(private val zone: ZoneId) {
    fun row(p: PlaylistEntity, count: Int, op: PlaylistOp, films: Int = 0, shows: Int = 0): PlaylistRowUi {
        val (status, isError) = status(p, op, films, shows)
        val isXtream = p.type == PlaylistType.XTREAM
        val busy = op is PlaylistOp.Updating
        return PlaylistRowUi(
            id = p.id,
            name = p.name,
            channelCount = count,
            op = op,
            enabled = p.enabled,
            userAgent = p.userAgent,
            updateHours = p.updateHours,
            updateOnStart = p.updateOnStart,
            statusText = status,
            statusIsError = isError,
            secondaryText = UiText.Res(
                R.string.playlist_row_summary,
                listOf(contentCountsText(count, films, shows), UiText.Res(if (p.enabled) R.string.common_on_value else R.string.common_off_value), status),
            ),
            connectionsAllowed = p.connectionsAllowed,
            autoConnections = p.accountMaxConnections?.takeIf { it > 0 } ?: DEFAULT_CONNECTIONS,
            xtreamFormat = p.xtreamFormat,
            isXtream = isXtream,
            xtreamVod = p.xtreamVod,
            // vodError can outlive a change of type away from Xtream: only an Xtream playlist shows it.
            vodStatusText = p.vodError?.takeIf { isXtream && !busy && !isError }?.let { UiText.Res(R.string.error_vod_not_updated) },
            // Useful before the first complete update, and after a failed one; not for an account
            // that simply has no films or series.
            offerVodUpdate = isXtream && p.xtreamVod && !busy && (p.vodUpdatedAt == null || p.vodError != null),
            accountRows = accountRows(p),
        )
    }

    private fun accountRows(p: PlaylistEntity): List<Pair<UiText, UiText>> =
        if (p.type != PlaylistType.XTREAM && p.type != PlaylistType.STALKER) emptyList() else listOfNotNull(
            p.accountStatus?.takeIf { it.isNotBlank() }?.let { UiText.Res(R.string.playlist_account) to UiText.Raw(it) },
            p.accountExpiresAt?.let {
                UiText.Res(R.string.playlist_expires) to
                    if (it == NEVER_EXPIRES) UiText.Res(R.string.playlist_expires_never_value) else UiText.Moment(it, zone, R.string.format_expires)
            },
            p.accountMaxConnections?.takeIf { it > 0 }?.let { UiText.Res(R.string.playlist_connections) to UiText.Raw(it.toString()) },
        )

    /** The status text, and whether it reports a failure (shown in the error colour). */
    private fun status(p: PlaylistEntity, op: PlaylistOp, films: Int, shows: Int): Pair<UiText, Boolean> {
        // Only fixed copy is shown (storedErrorCopy). A failed source edit keeps its new values and
        // stores its error here, so it never reads as a success.
        val stored = storedErrorCopy(p.lastError)
        return when {
            op is PlaylistOp.Updating -> UiText.Res(R.string.playlist_updating, listOf(contentCountsText(op.count, films, shows))) to false
            op is PlaylistOp.Failed -> op.message to true
            stored != null -> knownMessage(stored.text) to stored.isError
            p.lastRefreshedAt != null -> UiText.Res(R.string.playlist_updated, listOf(UiText.Moment(p.lastRefreshedAt, zone, R.string.format_updated))) to false
            else -> UiText.Res(R.string.playlist_not_updated_yet) to false
        }
    }
}
