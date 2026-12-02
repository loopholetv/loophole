package io.github.loopholetv.ui.guide

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ProgrammeEntity
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.appLocale
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Guide date/time formatting in the device zone, honouring its 12/24 h setting. Dates are written
 * in [locale] with [dayDatePattern] (the language's own order of day and month).
 */
class GuideFormat(
    is24Hour: Boolean,
    val zone: ZoneId,
    // English by default, like [DEFAULT_DAY_DATE_PATTERN]; the screens and the player's factory pass the chosen language (the default is for tests).
    locale: Locale = Locale.ENGLISH,
    dayDatePattern: String = DEFAULT_DAY_DATE_PATTERN,
) {
    private val time = DateTimeFormatter.ofPattern(if (is24Hour) "H:mm" else "h:mm a", locale).withZone(zone)
    private val date = DateTimeFormatter.ofPattern(dayDatePattern, locale).withZone(zone)
    private val dayDate = DateTimeFormatter.ofPattern(dayDatePattern, locale)

    fun time(t: Instant): String = time.format(t)
    fun date(t: Instant): String = date.format(t)
    fun range(p: ProgrammeEntity): String = "${time(p.start)} – ${time(p.stop)}"

    /** [day] in words relative to [today]: "Yesterday", "Today", "Tomorrow", else e.g. "Mon 9 Nov". */
    fun dayWord(texts: Texts, day: LocalDate, today: LocalDate): String = when (day) {
        today -> texts.get(R.string.common_today_value)
        else -> headerDay(texts, day, today)
    }

    /** The header's day: "Yesterday" or "Tomorrow" next to today, else its date (e.g. "Wed 11 Nov"). */
    fun headerDay(texts: Texts, day: LocalDate, today: LocalDate): String = when (day) {
        today.minusDays(1) -> texts.get(R.string.guide_day_yesterday_value)
        today.plusDays(1) -> texts.get(R.string.common_tomorrow_value)
        else -> dayDate.format(day)
    }

    companion object {
        /** The English order, for code that has no resources to read the language's own from. */
        const val DEFAULT_DAY_DATE_PATTERN = "EEE d MMM" // not UI text
    }
}

@Composable
fun rememberGuideFormat(): GuideFormat {
    val context = LocalContext.current
    val locale = appLocale()
    val dayDatePattern = stringResource(R.string.format_day_date)
    return remember(context, locale, dayDatePattern) {
        GuideFormat(DateFormat.is24HourFormat(context), ZoneId.systemDefault(), locale, dayDatePattern)
    }
}

fun ProgrammeEntity.isAiring(now: Instant): Boolean = start <= now && stop > now

/** Whole minutes until [ProgrammeEntity.stop], rounded up. */
fun ProgrammeEntity.minutesLeft(now: Instant): Long =
    (Duration.between(now, stop).toSeconds() + 59).coerceAtLeast(0) / 60

/** Share of the programme already aired (0..1). */
fun ProgrammeEntity.progress(now: Instant): Float {
    val total = Duration.between(start, stop).toMillis().coerceAtLeast(1)
    return (Duration.between(start, now).toMillis().toFloat() / total).coerceIn(0f, 1f)
}
