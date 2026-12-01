package io.github.loopholetv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.loopholetv.ui.theme.Tokens

/** What a channel's badge shows: its logo, its number, or nothing. */
sealed interface Badge {
    data class Logo(val url: String) : Badge
    data class Number(val n: Int) : Badge
    data object None : Badge
}

/** The logo when logos are on and there is one, else the number when numbers are on, else nothing. */
fun badgeFor(logo: String?, number: Int, showLogos: Boolean, showNumbers: Boolean): Badge = when {
    showLogos && logo != null -> Badge.Logo(logo)
    showNumbers -> Badge.Number(number)
    else -> Badge.None
}

/** "number  name", or just the name when [showNumber] is off. */
fun numberedName(number: Int, name: String, showNumber: Boolean): String =
    if (showNumber) "$number  $name" else name

/** The badge at a fixed size; nothing (no empty box) for [Badge.None]. */
@Composable
fun ChannelBadge(badge: Badge, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    if (badge is Badge.None) return
    val context = LocalPlatformContext.current
    Box(
        modifier.size(width, height).background(Tokens.SurfaceRaised, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        when (badge) {
            is Badge.Logo -> {
                val request = remember(badge.url) {
                    // Decode at about the on-screen size (2x for 1080p panels), never the source size.
                    ImageRequest.Builder(context).data(badge.url).size((width.value * 2).toInt(), (height.value * 2).toInt())
                        .crossfade(false).build()
                }
                AsyncImage(model = request, contentDescription = null, modifier = Modifier.fillMaxSize().padding(6.dp))
            }
            is Badge.Number -> Text(badge.n.toString(), style = MaterialTheme.typography.headlineSmall, color = Tokens.OnBackground)
            Badge.None -> Unit
        }
    }
}
