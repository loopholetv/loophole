package io.github.loopholetv.i18n

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import java.text.NumberFormat
import java.time.Instant
import java.time.MonthDay
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Text kept as a reference until it is drawn, so text already on screen follows a language change.
 * Arguments may themselves be [UiText]; they are resolved in the same language first.
 */
sealed interface UiText {
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** [count] picks the form; with no [args], [count] is the only argument. */
    data class Plural(@PluralsRes val id: Int, val count: Int, val args: List<Any> = emptyList()) : UiText

    /** Text that is never translated: provider names, titles, what the user typed. */
    data class Raw(val text: String) : UiText

    /** A whole number, grouped the way the language it is shown in groups digits. */
    data class Number(val value: Int) : UiText

    /** A size in bytes written as "212 GB" or "4.5 GB", in the language it is shown in. */
    data class Size(val bytes: Long) : UiText

    /** [instant] in [zone], written with the date pattern in the string resource [pattern], in the language it is shown in. */
    data class Moment(val instant: Instant, val zone: ZoneId, @StringRes val pattern: Int) : UiText

    /** A day of the year without a year, written with the date pattern in the string resource [pattern], in the language it is shown in. */
    data class Day(val day: MonthDay, @StringRes val pattern: Int) : UiText
}

fun UiText.resolve(t: Texts): String = when (this) {
    is UiText.Res -> t.get(id, *args.resolved(t))
    is UiText.Plural -> t.plural(id, count, *args.resolved(t))
    is UiText.Raw -> text
    is UiText.Size -> formatByteSize(t, bytes)
    is UiText.Number -> NumberFormat.getIntegerInstance(t.locale).format(value)
    is UiText.Moment -> DateTimeFormatter.ofPattern(t.get(pattern), t.locale).withZone(zone).format(instant)
    is UiText.Day -> DateTimeFormatter.ofPattern(t.get(pattern), t.locale).format(day)
}

@Composable
fun UiText.resolve(): String = resolve(rememberTexts())

private fun List<Any>.resolved(t: Texts): Array<Any> = map { if (it is UiText) it.resolve(t) else it }.toTypedArray()
