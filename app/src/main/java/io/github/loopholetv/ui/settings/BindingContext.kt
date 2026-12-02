package io.github.loopholetv.ui.settings

import androidx.annotation.StringRes
import io.github.loopholetv.R

/** Which set of buttons a page or action applies to. */
enum class BindingContext(val key: String, @StringRes val titleRes: Int) {
    PLAYER("player", R.string.settings_remote_player_buttons),
    GUIDE("guide", R.string.settings_remote_guide_buttons),
}
