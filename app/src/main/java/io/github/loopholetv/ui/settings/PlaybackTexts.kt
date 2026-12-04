package io.github.loopholetv.ui.settings

import io.github.loopholetv.R
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.pause.PauseSpace
import io.github.loopholetv.record.storage.StorageKind

/** Where the Pause live TV buffer may be kept: this TV, and the USB drive only while that is where recordings go. */
internal fun pauseWhereChoices(recordStorage: StorageKind): List<PauseWhere> =
    if (recordStorage == StorageKind.USB) listOf(PauseWhere.TV, PauseWhere.USB) else listOf(PauseWhere.TV)

/** The place the buffer really uses: a chosen USB drive counts only while recordings still go to one. */
internal fun effectivePauseWhere(chosen: PauseWhere, recordStorage: StorageKind): PauseWhere =
    if (chosen in pauseWhereChoices(recordStorage)) chosen else PauseWhere.TV

internal fun pauseWhereText(t: Texts, where: PauseWhere): String = t.get(
    when (where) {
        PauseWhere.TV -> R.string.pause_where_tv_value
        PauseWhere.USB -> R.string.pause_where_usb_value
    },
)

/**
 * What the chosen window costs, with the free space of the place the buffer is kept. [tvFree] is the
 * TV's own free space and [drivesFree] that of the recordings storage.
 */
internal fun pauseCostText(t: Texts, p: PlaybackSettings, recordStorage: StorageKind, tvFree: Long?, drivesFree: Long?): String {
    val free = if (effectivePauseWhere(p.pauseWhere, recordStorage) == PauseWhere.USB) drivesFree else tvFree
    return PauseSpace.costLine(t, p.pauseMinutes.minutes, freeBytes = free)
}
