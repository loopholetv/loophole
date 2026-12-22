package io.github.loopholetv.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.profile.ProfileName

/** A circle in [colour] with the first letter of [name]. */
@Composable
fun ProfileAvatar(colour: Color, name: String, size: Dp, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.profile_avatar_description, name)
    Box(
        modifier.size(size).background(colour, CircleShape).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(ProfileName.initial(name), color = ProfileColours.letter, fontSize = letterSize(size.value), maxLines = 1)
    }
}

private fun letterSize(sizeDp: Float): TextUnit = (sizeDp * 0.45f).sp
