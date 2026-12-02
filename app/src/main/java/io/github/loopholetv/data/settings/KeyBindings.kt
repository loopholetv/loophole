package io.github.loopholetv.data.settings

import android.view.KeyEvent
import androidx.annotation.StringRes
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts

/** What a remote button does while a video is playing full screen. */
enum class PlayerAction(@StringRes val labelRes: Int) {
    NONE(R.string.settings_action_nothing_value),
    CHANNEL_UP(R.string.settings_action_channel_up_value),
    CHANNEL_DOWN(R.string.settings_action_channel_down_value),
    CHANNEL_LIST(R.string.settings_action_channel_list_value),
    PREVIOUS_CHANNEL(R.string.settings_action_previous_channel_value),
    GUIDE(R.string.settings_action_tv_guide_value),
    QUICK_MENU(R.string.settings_action_quick_menu_value),
    FAVOURITE(R.string.settings_action_favourite_value),
    SUBTITLES(R.string.settings_action_subtitles_value),
    AUDIO_TRACK(R.string.settings_action_audio_track_value),
    SLEEP_TIMER(R.string.settings_action_sleep_timer_value),
    SEARCH(R.string.settings_action_search_value),
    PLAY_PAUSE(R.string.settings_action_play_pause_value),
    REWIND(R.string.settings_action_rewind_value),
    FAST_FORWARD(R.string.settings_action_fast_forward_value),
    LIVE(R.string.settings_action_live_value),
    WATCH_FROM_START(R.string.settings_action_watch_from_start_value),
}

/** What a remote button does in the TV guide. */
enum class GuideAction(@StringRes val labelRes: Int) {
    NONE(R.string.settings_action_nothing_value),
    PAGE_UP(R.string.settings_action_page_up_value),
    PAGE_DOWN(R.string.settings_action_page_down_value),
    NOW(R.string.settings_action_back_to_now_value),
    DAY_BACK(R.string.settings_action_previous_day_value),
    DAY_FORWARD(R.string.settings_action_next_day_value),
    FAVOURITE(R.string.settings_action_favourite_value),
    SEARCH(R.string.settings_action_search_value),
    SETTINGS(R.string.settings_action_settings_value),
}

/**
 * Remote button bindings, keyed by Android key code. An entry whose action is `NONE` is kept:
 * it switches a default binding off.
 */
data class KeyBindings(
    val player: Map<Int, PlayerAction>,
    val guide: Map<Int, GuideAction>,
) {
    fun player(code: Int): PlayerAction? = player[code]
    fun guide(code: Int): GuideAction? = guide[code]

    companion object {
        val DEFAULT = KeyBindings(
            player = mapOf(
                KeyEvent.KEYCODE_CHANNEL_UP to PlayerAction.CHANNEL_UP,
                KeyEvent.KEYCODE_PAGE_UP to PlayerAction.CHANNEL_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN to PlayerAction.CHANNEL_DOWN,
                KeyEvent.KEYCODE_PAGE_DOWN to PlayerAction.CHANNEL_DOWN,
                KeyEvent.KEYCODE_MEDIA_REWIND to PlayerAction.REWIND,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD to PlayerAction.REWIND,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to PlayerAction.FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD to PlayerAction.FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to PlayerAction.PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY to PlayerAction.PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PAUSE to PlayerAction.PLAY_PAUSE,
                KeyEvent.KEYCODE_GUIDE to PlayerAction.GUIDE,
                KeyEvent.KEYCODE_INFO to PlayerAction.CHANNEL_LIST,
                KeyEvent.KEYCODE_CAPTIONS to PlayerAction.SUBTITLES,
                KeyEvent.KEYCODE_LAST_CHANNEL to PlayerAction.PREVIOUS_CHANNEL,
            ),
            guide = mapOf(
                KeyEvent.KEYCODE_CHANNEL_UP to GuideAction.PAGE_UP,
                KeyEvent.KEYCODE_PAGE_UP to GuideAction.PAGE_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN to GuideAction.PAGE_DOWN,
                KeyEvent.KEYCODE_PAGE_DOWN to GuideAction.PAGE_DOWN,
                KeyEvent.KEYCODE_MEDIA_REWIND to GuideAction.DAY_BACK,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to GuideAction.DAY_FORWARD,
            ),
        )
    }
}

private val FIXED_KEYS: Set<Int> = buildSet {
    add(KeyEvent.KEYCODE_DPAD_UP)
    add(KeyEvent.KEYCODE_DPAD_DOWN)
    add(KeyEvent.KEYCODE_DPAD_LEFT)
    add(KeyEvent.KEYCODE_DPAD_RIGHT)
    add(KeyEvent.KEYCODE_DPAD_CENTER)
    add(KeyEvent.KEYCODE_DPAD_UP_LEFT)
    add(KeyEvent.KEYCODE_DPAD_UP_RIGHT)
    add(KeyEvent.KEYCODE_DPAD_DOWN_LEFT)
    add(KeyEvent.KEYCODE_DPAD_DOWN_RIGHT)
    add(KeyEvent.KEYCODE_SYSTEM_NAVIGATION_UP)
    add(KeyEvent.KEYCODE_SYSTEM_NAVIGATION_DOWN)
    add(KeyEvent.KEYCODE_SYSTEM_NAVIGATION_LEFT)
    add(KeyEvent.KEYCODE_SYSTEM_NAVIGATION_RIGHT)
    add(KeyEvent.KEYCODE_BUTTON_A)
    add(KeyEvent.KEYCODE_BUTTON_B)
    add(KeyEvent.KEYCODE_ENTER)
    add(KeyEvent.KEYCODE_NUMPAD_ENTER)
    add(KeyEvent.KEYCODE_BACK)
    add(KeyEvent.KEYCODE_ESCAPE)
    add(KeyEvent.KEYCODE_HOME)
    add(KeyEvent.KEYCODE_MENU)
    addAll(KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9)
    addAll(KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9)
    add(KeyEvent.KEYCODE_VOLUME_UP)
    add(KeyEvent.KEYCODE_VOLUME_DOWN)
    add(KeyEvent.KEYCODE_VOLUME_MUTE)
    add(KeyEvent.KEYCODE_MUTE)
    add(KeyEvent.KEYCODE_POWER)
    add(KeyEvent.KEYCODE_SEARCH)
    add(KeyEvent.KEYCODE_ASSIST)
    add(KeyEvent.KEYCODE_VOICE_ASSIST)
}

/** False for keys that must keep their fixed job: arrows, OK, Back, Home, Menu, digits, volume, power, search. */
fun isRemappable(keyCode: Int): Boolean = keyCode > 0 && keyCode !in FIXED_KEYS

/** A short name for a remote button, for the settings screen. */
fun keyName(t: Texts, keyCode: Int): String = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_REWIND -> t.get(R.string.settings_action_rewind_value)
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> t.get(R.string.settings_action_fast_forward_value)
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> t.get(R.string.settings_action_play_pause_value)
    KeyEvent.KEYCODE_MEDIA_PLAY -> t.get(R.string.settings_key_play_value)
    KeyEvent.KEYCODE_MEDIA_PAUSE -> t.get(R.string.settings_key_pause_value)
    KeyEvent.KEYCODE_CHANNEL_UP -> t.get(R.string.settings_action_channel_up_value)
    KeyEvent.KEYCODE_CHANNEL_DOWN -> t.get(R.string.settings_action_channel_down_value)
    KeyEvent.KEYCODE_PAGE_UP -> t.get(R.string.settings_action_page_up_value)
    KeyEvent.KEYCODE_PAGE_DOWN -> t.get(R.string.settings_action_page_down_value)
    KeyEvent.KEYCODE_PROG_RED -> t.get(R.string.settings_key_red_value)
    KeyEvent.KEYCODE_PROG_GREEN -> t.get(R.string.settings_key_green_value)
    KeyEvent.KEYCODE_PROG_YELLOW -> t.get(R.string.settings_key_yellow_value)
    KeyEvent.KEYCODE_PROG_BLUE -> t.get(R.string.settings_key_blue_value)
    KeyEvent.KEYCODE_INFO -> t.get(R.string.settings_key_info_value)
    KeyEvent.KEYCODE_GUIDE -> t.get(R.string.settings_key_guide_value)
    KeyEvent.KEYCODE_CAPTIONS -> t.get(R.string.settings_action_subtitles_value)
    KeyEvent.KEYCODE_LAST_CHANNEL -> t.get(R.string.settings_key_last_channel_value)
    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> t.get(R.string.settings_key_skip_back_value)
    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> t.get(R.string.settings_key_skip_forward_value)
    KeyEvent.KEYCODE_MEDIA_STOP -> t.get(R.string.settings_key_stop_value)
    KeyEvent.KEYCODE_MEDIA_NEXT -> t.get(R.string.settings_key_next_value)
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> t.get(R.string.settings_key_previous_value)
    else -> t.get(R.string.settings_key_other_value, keyCode)
}

/** Stored form, e.g. `p:89=REWIND;g:92=PAGE_UP`. */
fun encodeBindings(b: KeyBindings): String =
    (b.player.map { (code, a) -> "p:$code=${a.name}" } + b.guide.map { (code, a) -> "g:$code=${a.name}" })
        .joinToString(";")

/** Reads [encodeBindings] output. Null or blank gives the defaults; bad or non-remappable entries are dropped. */
fun decodeBindings(s: String?): KeyBindings {
    if (s.isNullOrBlank()) return KeyBindings.DEFAULT
    val player = linkedMapOf<Int, PlayerAction>()
    val guide = linkedMapOf<Int, GuideAction>()
    for (entry in s.split(';')) {
        val scope = entry.substringBefore(':', "")
        val rest = entry.substringAfter(':', "")
        val code = rest.substringBefore('=', "").trim().toIntOrNull() ?: continue
        if (!isRemappable(code)) continue
        val name = rest.substringAfter('=', "").trim()
        when (scope.trim()) {
            "p" -> PlayerAction.entries.firstOrNull { it.name == name }?.let { player[code] = it }
            "g" -> GuideAction.entries.firstOrNull { it.name == name }?.let { guide[code] = it }
        }
    }
    // Real tables keep their NONE entries, so an empty result means the text was unusable.
    return if (player.isEmpty() && guide.isEmpty()) KeyBindings.DEFAULT else KeyBindings(player, guide)
}
