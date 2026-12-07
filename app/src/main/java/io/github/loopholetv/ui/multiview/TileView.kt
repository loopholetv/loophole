@file:OptIn(UnstableApi::class)

package io.github.loopholetv.ui.multiview

import android.view.LayoutInflater
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.byContent
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.ui.theme.Tokens

private val RingWidth = 3.dp
private val StripPadding = 10.dp
private val IconSize = 20.dp
private val ScrimBottom = Color(0xCC000000)
private val ScrimTop = Color(0x00000000)
private val Dark = Color(0xFF101010)

private const val MESSAGE_LINES = 4

private const val SPEAKER_PATH =
    "M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02z" + // not UI text
        "M14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z" // not UI text

private val SpeakerIcon: ImageVector by lazy {
    ImageVector.Builder("Sound", 24.dp, 24.dp, 24f, 24f) // not UI text
        .addPath(pathData = addPathNodes(SPEAKER_PATH), fill = SolidColor(Color.White))
        .build()
}

/** The text a picture shows over itself instead of video, or null while it shows its picture. */
private fun TileStatus.overlayText(): UiText? = when (this) {
    is TileStatus.Message -> text
    is TileStatus.Closed -> text
    is TileStatus.Ended -> text
    else -> null
}

private fun TileStatus.showsVideo(): Boolean =
    this == TileStatus.Connecting || this == TileStatus.Playing || this is TileStatus.Ended

/**
 * One picture: its video, a message when it has no picture, the name strip, and the focus ring. [number] and [of]
 * are for the spoken description.
 */
@Composable
fun PictureCell(tile: TileUi, number: Int, of: Int, focused: Boolean, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.multiview_picture_cd, number, of)
    Box(
        modifier
            .semantics { contentDescription = description; selected = focused }
            .background(Color.Black),
    ) {
        if (tile.status.showsVideo()) TileVideo(tile.player, Modifier.fillMaxSize())
        if (tile.status == TileStatus.Connecting) {
            CircularProgressIndicator(color = Tokens.Accent, strokeWidth = 2.dp, modifier = Modifier.align(Alignment.Center).size(28.dp))
        }
        val status = tile.status
        status.overlayText()?.let { first ->
            val details = (status as? TileStatus.Message)?.details.orEmpty()
            val texts = rememberTexts()
            val shown = (listOf(first) + details).joinToString("\n") { it.resolve(texts) }
            Text(
                shown,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp).padding(bottom = 24.dp),
                style = MaterialTheme.typography.bodyMedium.byContent(),
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = MESSAGE_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Strip(tile, Modifier.align(Alignment.BottomStart))
        if (focused) Box(Modifier.matchParentSize().border(RingWidth, Tokens.Accent))
    }
}

/** The dark gradient across the bottom with the name; the sound and recording marks never lose room to the name. */
@Composable
private fun Strip(tile: TileUi, modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(ScrimTop, ScrimBottom)))
            .padding(horizontal = StripPadding, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (tile.inProgress) {
            val rec = stringResource(R.string.player_recording_badge)
            Box(Modifier.size(10.dp).background(Tokens.Error, CircleShape).semantics { contentDescription = rec })
        }
        if (tile.recording) {
            Text(
                stringResource(R.string.player_recording),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1,
            )
        }
        val name = tile.name
        if (name != null) {
            // The name keeps the strip's start edge in every language and reads in its own script's direction.
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Text(
                    name.resolve(),
                    style = MaterialTheme.typography.bodyMedium.byContent(),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Box(Modifier.weight(1f))
        }
        if (tile.hasSound) {
            Icon(SpeakerIcon, contentDescription = stringResource(R.string.multiview_sound_on_cd), tint = Color.White, modifier = Modifier.size(IconSize))
        }
    }
}

/** The empty cell that adds a picture; [notice] replaces "Add a picture" when the device, not the count, stops one. */
@Composable
fun AddCell(notice: UiText?, focused: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.semantics { selected = focused }.background(Dark)) {
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (notice == null) PlusMark(Modifier.size(32.dp))
            Text(
                notice?.resolve() ?: stringResource(R.string.multiview_add_tile),
                style = MaterialTheme.typography.bodyMedium.byContent(),
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = MESSAGE_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (focused) Box(Modifier.matchParentSize().border(RingWidth, Tokens.Accent))
    }
}

@Composable
private fun PlusMark(modifier: Modifier) {
    val color = Tokens.OnBackground
    Canvas(modifier) {
        val stroke = 3.dp.toPx()
        drawLine(color, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), stroke, StrokeCap.Round)
    }
}

/** The video of one picture: a surface that follows [player] and is never cropped. */
@Composable
private fun TileVideo(player: Player?, modifier: Modifier) {
    AndroidView(
        factory = { context ->
            (LayoutInflater.from(context).inflate(R.layout.tile_player_view, null) as PlayerView).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                // Pictures show no subtitles.
                subtitleView?.visibility = View.GONE
            }
        },
        update = { view -> if (view.player !== player) view.player = player },
        onRelease = { it.player = null },
        modifier = modifier,
    )
}

