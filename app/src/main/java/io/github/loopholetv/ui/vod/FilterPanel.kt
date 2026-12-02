package io.github.loopholetv.ui.vod

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.tmdb.Genre
import io.github.loopholetv.data.vod.RatingMin
import io.github.loopholetv.data.vod.RuntimeBand
import io.github.loopholetv.data.vod.VodFilter
import io.github.loopholetv.data.vod.VodSort
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.common.RequestFocusOnOpen
import io.github.loopholetv.ui.settings.ActionRow
import io.github.loopholetv.ui.theme.LoopholeDialog
import io.github.loopholetv.ui.theme.Tokens
import java.time.Year

/** How many genres or decades the summary names before it says how many more there are. */
private const val SUMMARY_NAMED = 2

private const val CHOSEN_MARK = "✓"

/** The decade label of a start year, "Before 1970" for [VodFilter.BEFORE_1970]. */
internal fun decadeLabel(d: Int): UiText =
    if (d == VodFilter.BEFORE_1970) UiText.Res(R.string.vod_before_1970_value) else UiText.Res(R.string.vod_decade_value, listOf(d))

internal fun ratingLabel(r: RatingMin): UiText =
    r.value?.let { UiText.Res(R.string.vod_rating_min_value, listOf(it.toInt())) } ?: UiText.Res(R.string.vod_any_value)

@StringRes
internal fun runtimeLabelRes(r: RuntimeBand): Int = when (r) {
    RuntimeBand.ANY -> R.string.vod_any_value
    RuntimeBand.UNDER_90 -> R.string.vod_runtime_under_90_value
    RuntimeBand.FROM_90_TO_120 -> R.string.vod_runtime_90_to_120_value
    RuntimeBand.OVER_120 -> R.string.vod_runtime_over_120_value
}

@StringRes
internal fun sortLabelRes(s: VodSort): Int = when (s) {
    VodSort.RECENT -> R.string.vod_recently_added
    VodSort.RATING -> R.string.vod_sort_rating
    VodSort.YEAR -> R.string.vod_sort_year
    VodSort.TITLE -> R.string.vod_sort_title
    VodSort.RUNTIME -> R.string.vod_sort_runtime
}

/** The sorts the panel offers; running time only where titles have one shown (Movies). */
fun sortChoices(offersRuntime: Boolean): List<VodSort> =
    VodSort.entries.filter { offersRuntime || it != VodSort.RUNTIME }

/** The decades the panel offers: this one back to the 1970s, then "Before 1970". */
internal fun decadeChoices(year: Int = Year.now().value): List<Int> =
    (year / 10 * 10 downTo 1970 step 10).toList() + VodFilter.BEFORE_1970

private fun named(t: Texts, labels: List<String>): String? = when {
    labels.isEmpty() -> null
    labels.size <= SUMMARY_NAMED -> labels.joinToString(", ")
    else -> t.get(R.string.vod_summary_more, labels.first(), labels.size - 1)
}

/**
 * The filter bar's line for [f], e.g. "Action · ★7+ · by rating". Genres are named from
 * [genreNames] (one not known is left out), decades newest first; "Recently added" is not said.
 */
fun filterSummary(t: Texts, f: VodFilter, genreNames: Map<Int, String>): String = listOfNotNull(
    named(t, f.genres.mapNotNull { genreNames[it] }.sortedWith(String.CASE_INSENSITIVE_ORDER)),
    named(t, f.decades.sortedWith(compareBy<Int> { it == VodFilter.BEFORE_1970 }.thenByDescending { it }).map { decadeLabel(it).resolve(t) }),
    f.rating.value?.let { t.get(R.string.vod_summary_rating, it.toInt()) },
    t.get(runtimeLabelRes(f.runtime)).takeIf { f.runtime != RuntimeBand.ANY },
    when (f.sort) {
        VodSort.RECENT -> null
        VodSort.RATING -> t.get(R.string.vod_summary_by_rating)
        VodSort.YEAR -> t.get(R.string.vod_summary_by_year)
        VodSort.TITLE -> t.get(R.string.vod_summary_by_title)
        VodSort.RUNTIME -> t.get(R.string.vod_summary_by_runtime)
    },
).joinToString(" · ")

/**
 * The Sort & filter panel: it slides in from the right over the screen, in the Settings rows'
 * style. Each choice applies at once ([onChange]); Back closes it ([onClose]).
 */
@Composable
internal fun FilterPanel(
    filter: VodFilter,
    genres: List<Genre>,
    offersRuntime: Boolean,
    onChange: (VodFilter) -> Unit,
    onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    LoopholeDialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            AnimatedVisibility(visibleState = shown, enter = slideInHorizontally { it }) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth(0.4f)
                        .fillMaxHeight()
                        .background(Tokens.Surface)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 27.dp),
                ) {
                    Text(stringResource(R.string.vod_sort_filter_action), style = MaterialTheme.typography.titleLarge, color = Tokens.OnBackground)
                    var firstTaken = false
                    fun firstRow(): Modifier = if (firstTaken) Modifier else Modifier.focusRequester(first).also { firstTaken = true }

                    if (genres.isNotEmpty()) {
                        Heading(stringResource(R.string.vod_genre_heading))
                        genres.forEach { g ->
                            val on = g.id in filter.genres
                            Choice(g.name, on, firstRow()) {
                                onChange(filter.copy(genres = if (on) filter.genres - g.id else filter.genres + g.id))
                            }
                        }
                    }
                    Heading(stringResource(R.string.vod_year_heading))
                    decadeChoices().forEach { d ->
                        val on = d in filter.decades
                        Choice(decadeLabel(d).resolve(), on, firstRow()) {
                            onChange(filter.copy(decades = if (on) filter.decades - d else filter.decades + d))
                        }
                    }
                    Heading(stringResource(R.string.vod_rating_heading))
                    RatingMin.entries.forEach { r ->
                        Choice(ratingLabel(r).resolve(), filter.rating == r) { onChange(filter.copy(rating = r)) }
                    }
                    if (offersRuntime) {
                        Heading(stringResource(R.string.vod_runtime_heading))
                        RuntimeBand.entries.forEach { r ->
                            Choice(stringResource(runtimeLabelRes(r)), filter.runtime == r) { onChange(filter.copy(runtime = r)) }
                        }
                    }
                    Heading(stringResource(R.string.vod_sort_heading))
                    sortChoices(offersRuntime).forEach { s ->
                        Choice(stringResource(sortLabelRes(s)), filter.sort == s) { onChange(filter.copy(sort = s)) }
                    }
                }
            }
        }
    }
    RequestFocusOnOpen(first)
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = Tokens.Muted,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

/** A checkbox or radio row: a tick marks what is chosen. */
@Composable
private fun Choice(label: String, chosen: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ActionRow(label = label, onClick = onClick, modifier = modifier, trailing = if (chosen) CHOSEN_MARK else null)
}
