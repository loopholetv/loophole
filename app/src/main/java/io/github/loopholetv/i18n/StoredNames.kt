package io.github.loopholetv.i18n

import io.github.loopholetv.R

/**
 * Names Loophole itself writes into the database when a playlist gives none. The stored text stays
 * English (older rows, backups and other TVs carry it); what the screen shows is mapped here.
 */
const val UNCATEGORISED = "Uncategorised" // not UI text

private val DEFAULT_EPISODE_NAME = Regex("""Episode (\d{1,9})""")

/** A group or category name as shown: the stored default in the chosen language, any other name as it is. */
fun groupText(title: String): UiText =
    if (title == UNCATEGORISED) UiText.Res(R.string.common_uncategorised) else UiText.Raw(title)

/** An episode name as shown: the stored default "Episode N" in the chosen language, any other name as it is. */
fun episodeNameText(name: String): UiText =
    DEFAULT_EPISODE_NAME.matchEntire(name)?.let { UiText.Res(R.string.vod_episode_default_name, listOf(it.groupValues[1].toInt())) }
        ?: UiText.Raw(name)

/** The name [groupText] was made from, for a field the person edits (a rename must start from what is stored); null for other texts. */
fun storedGroupName(shown: UiText): String? = when {
    shown is UiText.Raw -> shown.text
    shown == groupText(UNCATEGORISED) -> UNCATEGORISED
    else -> null
}
