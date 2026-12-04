package io.github.loopholetv.ui.link

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.i18n.LeftToRight
import io.github.loopholetv.ui.setup.PadButton
import io.github.loopholetv.ui.setup.Title
import io.github.loopholetv.ui.theme.Tokens

/**
 * The TV being linked: the four digits [peerName]'s person types in, the question they answer, and
 * a warning when this TV leaves the group it is in. Back (the Cancel button) ends the request.
 */
@Composable
fun LinkCodeScreen(peerName: String, selfName: String, code: String, leavesGroup: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier.widthIn(max = 760.dp),
    ) {
        Title(stringResource(R.string.link_prompt, peerName, selfName))
        // Digits read left to right in every language, like the pad that types them.
        LeftToRight {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (digit in code) {
                    Box(
                        Modifier
                            .size(width = 96.dp, height = 120.dp)
                            .background(Tokens.Surface, RoundedCornerShape(16.dp))
                            .border(2.dp, Tokens.Accent, RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(digit.toString(), style = MaterialTheme.typography.displayLarge, color = Tokens.Accent)
                    }
                }
            }
        }
        if (leavesGroup) {
            Text(
                stringResource(R.string.link_leave_group),
                style = MaterialTheme.typography.titleMedium,
                color = Tokens.OnBackground,
                textAlign = TextAlign.Center,
            )
        }
        PadButton(stringResource(R.string.common_cancel_action), highlighted = true)
    }
}
