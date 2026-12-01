package io.github.loopholetv.record

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class ReminderOverlayTest {
    private val prompt = ReminderPrompt(1, "News One", "Evening Show", Instant.parse("2026-01-01T20:00:00Z"), 5)

    private fun textViews(v: View): List<TextView> =
        if (v is ViewGroup) (0 until v.childCount).flatMap { textViews(v.getChildAt(it)) } else listOfNotNull(v as? TextView)

    private fun sizes(scale: Float): Pair<Float, Float> {
        val overlay = ReminderOverlay(ApplicationProvider.getApplicationContext(), { _, _ -> }, textScale = { scale })
        val views = textViews(overlay.build(prompt))
        return views.first { it !is Button }.textSize to views.filterIsInstance<Button>().first().textSize
    }

    @Test fun buttonsScaleLikeTheHeadline() {
        val (headline1, button1) = sizes(1f)
        val (headline2, button2) = sizes(1.3f)

        assertEquals(1.3f, headline2 / headline1, 0.01f)
        assertEquals(1.3f, button2 / button1, 0.01f)
    }
}
