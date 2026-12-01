package io.github.loopholetv.ui.theme

import androidx.compose.ui.unit.dp
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.GuideRowHeight
import io.github.loopholetv.data.settings.TextSize
import org.junit.Assert.assertEquals
import org.junit.Test

class SizesTest {
    @Test fun normalIsToday() {
        assertEquals(LoopholeSizes(1f, 37.dp), sizesFor(AppearanceSettings()))
    }

    @Test fun rowHeightsMultiply() {
        fun row(r: GuideRowHeight, t: TextSize) = sizesFor(AppearanceSettings(rowHeight = r, textSize = t)).guideRow.value
        assertEquals(30.34f, row(GuideRowHeight.COMPACT, TextSize.NORMAL), 0.01f)
        assertEquals(33.3f, row(GuideRowHeight.NORMAL, TextSize.SMALL), 0.01f)
        assertEquals(60.125f, row(GuideRowHeight.LARGE, TextSize.EXTRA_LARGE), 0.01f)
    }

    @Test fun textScalesABaseHeight() {
        val s = sizesFor(AppearanceSettings(textSize = TextSize.EXTRA_LARGE))
        assertEquals(1.3f, s.textScale, 0f)
        assertEquals(52f, s.text(40.dp).value, 0.01f)
    }
}
