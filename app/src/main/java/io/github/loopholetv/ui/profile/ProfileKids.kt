package io.github.loopholetv.ui.profile

import androidx.compose.runtime.compositionLocalOf

/**
 * Whether the profile in use is a Kids profile, which is watch-only: no Settings, no TVs panel, no Recordings, no
 * Record or Remind and no house-level edits. Provided once by the app's navigation; false where nothing provides it.
 */
val LocalProfileKids = compositionLocalOf { false }
