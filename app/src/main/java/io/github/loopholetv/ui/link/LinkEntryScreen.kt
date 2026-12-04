package io.github.loopholetv.ui.link

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.loopholetv.R
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.link.wrongCodeText
import io.github.loopholetv.ui.setup.CodeEntry
import io.github.loopholetv.ui.setup.CodePad

/**
 * The TV the person stands at: type the code [peerName] shows, on the same pad Copy setup uses.
 * After [wrongCodes] wrong ones, the line under the boxes says how many tries are left.
 */
@Composable
fun LinkEntryScreen(peerName: String, wrongCodes: Int, pad: CodePad, otherLeaves: Boolean = false) {
    CodeEntry(
        title = stringResource(R.string.link_enter_code, peerName),
        pad = pad,
        error = when {
            otherLeaves -> stringResource(R.string.link_other_will_leave)
            wrongCodes > 0 -> wrongCodeText(wrongCodes).resolve()
            else -> null
        },
    )
}
