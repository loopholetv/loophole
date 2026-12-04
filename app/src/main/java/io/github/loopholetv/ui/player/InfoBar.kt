package io.github.loopholetv.ui.player

import io.github.loopholetv.i18n.LeftToRight
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.rememberTexts
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.loopholetv.data.db.displayLogo
import io.github.loopholetv.data.db.displayName
import io.github.loopholetv.player.StreamTags
import io.github.loopholetv.ui.guide.GuideFormat
import io.github.loopholetv.ui.guide.isAiring
import io.github.loopholetv.ui.guide.minutesLeft
import io.github.loopholetv.ui.guide.progress
import io.github.loopholetv.ui.common.Badge
import io.github.loopholetv.ui.common.ChannelBadge
import io.github.loopholetv.ui.common.badgeFor
import io.github.loopholetv.ui.common.numberedName
import io.github.loopholetv.ui.theme.LocalAppearance
import io.github.loopholetv.ui.theme.Tokens

private val ChipShape = RoundedCornerShape(4.dp)

/** Group name (left) and date/time (right) across the top while the overlay is up. */
@Composable
fun OverlayTopBar(group: String, clock: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(group, style = MaterialTheme.typography.titleLarge, color = Tokens.OnBackground, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(clock, style = MaterialTheme.typography.titleLarge, color = Tokens.OnBackground, maxLines = 1)
    }
}

/**
 * Logo, programme airing now (title, time, progress, minutes left), the next programme, channel
 * number and name, and the stream tags as outlined chips. While replaying ([catchup] not null)
 * it shows the replayed programme with its times, a "Catch-up" tag and "Paused" when paused.
 */
@Composable
fun InfoBar(ui: PlayerUi, format: GuideFormat, modifier: Modifier = Modifier, catchup: () -> CatchupBarUi? = { null }) {
    val now = ui.now
    // Read here, not by the caller: the replayed programme's state changes every second.
    val bar = catchup()
    // A channel kept for pausing shows its own programme, with how far behind live the picture is.
    val catchup = bar?.takeIf { !it.buffered }
    val kept = bar?.takeIf { it.buffered }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        val appearance = LocalAppearance.current
        val badge = badgeFor(ui.channel.displayLogo, ui.channel.guideNumber, appearance.showLogos, appearance.showNumbers)
        ChannelBadge(badge, width = 132.dp, height = 74.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = catchup?.title?.resolve() ?: now?.title ?: stringResource(R.string.common_no_information),
                style = MaterialTheme.typography.headlineSmall,
                color = Tokens.OnBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (catchup != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(catchup.times, style = MaterialTheme.typography.bodyMedium, color = Tokens.Muted)
                    TagChip(stringResource(R.string.player_catchup_tag))
                    if (catchup.paused) Text(stringResource(R.string.player_paused), style = MaterialTheme.typography.bodyMedium, color = Tokens.OnBackground)
                }
            } else if (now != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(format.range(now), style = MaterialTheme.typography.bodyMedium, color = Tokens.Muted)
                    if (now.isAiring(ui.at)) {
                        ProgressBar(now.progress(ui.at), Modifier.padding(horizontal = 14.dp).width(260.dp))
                        Text(rememberTexts().plural(R.plurals.common_minutes_left, now.minutesLeft(ui.at).toInt()), style = MaterialTheme.typography.bodyMedium,
                            color = Tokens.Muted)
                    }
                }
            }
            if (kept != null && (kept.behindLive || kept.paused)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (kept.behindLive) Text(kept.title.resolve(), style = MaterialTheme.typography.bodyMedium, color = Tokens.AccentLight)
                    if (kept.paused) Text(stringResource(R.string.player_paused), style = MaterialTheme.typography.bodyMedium, color = Tokens.OnBackground)
                }
            }
            val next = ui.next
            Text(
                text = if (next != null) "${format.time(next.start)}  ${next.title}" else stringResource(R.string.common_no_information),
                style = MaterialTheme.typography.bodyMedium,
                color = Tokens.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = numberedName(ui.channel.guideNumber, ui.channel.displayName, badge is Badge.Logo && appearance.showNumbers),
                    style = MaterialTheme.typography.titleMedium,
                    color = Tokens.OnBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (ui.favourite) FavouriteStar(MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(4.dp))
                ui.tags.chips(rememberTexts()).forEach { TagChip(it) }
            }
        }
    }
}

private fun StreamTags.chips(t: Texts): List<String> = listOfNotNull(resolution, fps, audio).map { it.resolve(t) }

@Composable
private fun TagChip(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = Tokens.OnBackground,
        modifier = Modifier.border(1.dp, Tokens.Muted, ChipShape).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun ProgressBar(fraction: Float, modifier: Modifier) {
    // A time axis: it fills from the left in every language.
    LeftToRight {
        Box(modifier.height(4.dp).background(Tokens.Outline)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Tokens.Accent))
        }
    }
}

/** ★ (Accent) marking a favourite channel. */
@Composable
fun FavouriteStar(style: TextStyle, modifier: Modifier = Modifier) {
    Text("★", style = style, color = Tokens.Accent, maxLines = 1, modifier = modifier)
}
