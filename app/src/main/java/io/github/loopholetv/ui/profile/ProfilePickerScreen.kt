package io.github.loopholetv.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.i18n.byContent
import io.github.loopholetv.ui.common.okPress
import io.github.loopholetv.ui.nav.ConfirmExitBackHandler
import io.github.loopholetv.ui.theme.Tokens

/** Profiles in one row; more start another. */
private const val PER_ROW = 4

private val TILE_WIDTH = 150.dp
private val AVATAR_SIZE = 104.dp
private val KIDS_TAG_MIN_HEIGHT = 24.dp

internal const val KIDS_TAG = "profile-kids-tag"

/**
 * "Who's watching?": one avatar per profile with its name under it, four to a row, and a small tag on Kids
 * profiles. The page scrolls when the rows do not fit. D-pad moves, OK chooses; nothing is managed here.
 *
 * Back does nothing of its own: it is the first screen, so the system leaves the app, or with [confirmExit] asks to
 * press Back again first. [onBack], when given (the page opened over another screen), takes Back instead.
 */
@Composable
fun ProfilePickerScreen(
    vm: ProfilePickerViewModel,
    confirmExit: Boolean,
    onPicked: () -> Unit,
    onBack: (() -> Unit)? = null,
    /** The profile chosen is the one already in use (the page opened over the running app): close it. */
    onStayed: () -> Unit = {},
) {
    val ui by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.picked.collect { onPicked() } }
    LaunchedEffect(vm) { vm.stayed.collect { onStayed() } }
    if (onBack != null) BackHandler(onBack = onBack) else ConfirmExitBackHandler(enabled = confirmExit)
    val focusRequester = remember { FocusRequester() }
    val firstFocus = ui.focusId
    val loaded = ui.entries.isNotEmpty()
    // Once the tiles exist: a request made before them would find nothing to focus.
    LaunchedEffect(firstFocus, loaded) {
        if (firstFocus != null && loaded) runCatching { focusRequester.requestFocus() }
    }
    ProfilePickerBody(ui.entries, firstFocus, focusRequester) { vm.pick(it) }
}

/** The title and the rows of tiles; [firstFocus] is the tile that takes [focusRequester]. */
@Composable
internal fun ProfilePickerBody(
    entries: List<PickerEntry>,
    firstFocus: ProfileId?,
    focusRequester: FocusRequester,
    onPick: (ProfileId) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(Tokens.Background).padding(horizontal = 48.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.profile_picker_title),
            style = MaterialTheme.typography.headlineMedium,
            color = Tokens.OnBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
        ) {
            entries.chunked(PER_ROW).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    row.forEach { entry ->
                        ProfileTile(
                            entry,
                            onClick = { onPick(entry.id) },
                            modifier = if (entry.id == firstFocus) Modifier.focusRequester(focusRequester) else Modifier,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileTile(entry: PickerEntry, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val base = entry.name ?: stringResource(R.string.profile_main_name)
    val thisProfile = stringResource(R.string.profile_this_profile_value)
    val shown = if (entry.needsSuffix) stringResource(R.string.profile_name_duplicate_value, base) else base
    Column(
        modifier
            .width(TILE_WIDTH)
            .scale(if (focused) 1.08f else 1f)
            .border(if (focused) 3.dp else 0.dp, if (focused) Tokens.FocusFill else Color.Transparent, RoundedCornerShape(16.dp))
            .padding(8.dp)
            .onFocusChanged { focused = it.isFocused }
            .semantics(mergeDescendants = true) { if (entry.isCurrent) stateDescription = thisProfile }
            .okPress(onClick, null)
            .focusable(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ProfileAvatar(ProfileColours.of(entry.colour), base, AVATAR_SIZE)
        Spacer(Modifier.height(10.dp))
        Text(
            shown,
            style = MaterialTheme.typography.titleMedium.byContent(),
            color = Tokens.OnBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (entry.kids) {
            Spacer(Modifier.height(6.dp))
            // As tall in every script: Arabic letters are taller than Latin ones at the same size.
            Box(
                Modifier
                    .testTag(KIDS_TAG)
                    .background(Tokens.SurfaceRaised, RoundedCornerShape(8.dp))
                    .heightIn(min = KIDS_TAG_MIN_HEIGHT)
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.profile_kids_label), style = MaterialTheme.typography.labelMedium, color = Tokens.OnBackground, maxLines = 1)
            }
        }
    }
}
