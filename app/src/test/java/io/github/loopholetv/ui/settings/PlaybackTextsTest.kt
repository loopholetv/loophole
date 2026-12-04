package io.github.loopholetv.ui.settings

import io.github.loopholetv.data.settings.BufferPreset
import io.github.loopholetv.data.settings.ColourMode
import io.github.loopholetv.data.settings.DecoderChoice
import io.github.loopholetv.data.settings.PLAYBACK_LANGUAGES
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.data.settings.PauseWindow
import io.github.loopholetv.data.settings.Passthrough
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.data.settings.audioDelayText
import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTextsTest {
    private val withoutPip = listOf(
        "Buffer size",
        "Video decoder",
        "Picture colour",
        "Audio decoder",
        "Auto frame rate",
        "Surround sound by default",
        "Audio passthrough",
        "Decode DTS to PCM",
        "Audio delay",
        "Audio language",
        "Subtitle language",
        "Subtitle size",
        "Subtitle colour",
        "Subtitle background",
        "Subtitle edge",
        "Auto-play next episode",
    )

    private fun List<String>.withPause(vararg rows: String) = take(1) + rows + drop(1)

    @Test fun playbackRowsInOrder() {
        val off = withoutPip.withPause("Pause live TV")
        assertEquals(off + "Tunneled playback (advanced)", playbackRows(pipSupported = false).map { EnglishTexts.get(it) })
        assertEquals(
            off + "Home button opens picture-in-picture" + "Tunneled playback (advanced)",
            playbackRows(pipSupported = true).map { EnglishTexts.get(it) },
        )
    }

    @Test fun pauseRowsFollowTheBufferRowAndGrowWithTheSettings() {
        fun rows(on: Boolean, usb: Boolean) = playbackRows(pipSupported = false, pauseOn = on, usbOffered = usb).map { EnglishTexts.get(it) }.take(5)
        assertEquals(listOf("Buffer size", "Pause live TV", "Video decoder"), rows(on = false, usb = true).take(3))
        assertEquals(listOf("Buffer size", "Pause live TV", "How far back", "Video decoder"), rows(on = true, usb = false).take(4))
        assertEquals(listOf("Buffer size", "Pause live TV", "How far back", "Keep the buffer on", "Video decoder"), rows(on = true, usb = true))
    }

    @Test fun pauseChoiceTexts() {
        assertEquals(listOf("10 minutes", "20 minutes", "30 minutes"), PauseWindow.entries.map { EnglishTexts.get(it.labelRes) })
        assertEquals(listOf("This TV", "USB drive"), PauseWhere.entries.map { pauseWhereText(EnglishTexts, it) })
        assertEquals(listOf(PauseWhere.TV, PauseWhere.USB), pauseWhereChoices(StorageKind.USB))
        listOf(StorageKind.SMB, StorageKind.NFS, StorageKind.INTERNAL, StorageKind.NONE).forEach {
            assertEquals(listOf(PauseWhere.TV), pauseWhereChoices(it))
            assertEquals(PauseWhere.TV, effectivePauseWhere(PauseWhere.USB, it))
        }
        assertEquals(PauseWhere.USB, effectivePauseWhere(PauseWhere.USB, StorageKind.USB))
    }

    @Test fun rowKeysAreIdsNotText() {
        playbackRows(pipSupported = true).forEach { row ->
            assertEquals("pb:$row", playbackRowKey(row))
            assertFalse(playbackRowKey(row).contains(EnglishTexts.get(row)))
        }
    }

    @Test fun audioDelayChoicesSpanRange() {
        val texts = audioDelayChoices().map { audioDelayText(EnglishTexts, it) }
        assertEquals(41, texts.size)
        assertEquals("−1000 ms", texts.first())
        assertEquals("+1000 ms", texts.last())
        assertTrue("Off" in texts)
        assertEquals("−50 ms", texts[19])
        assertEquals("Off", texts[20])
        assertEquals("+50 ms", texts[21])
    }

    @Test fun languageChoicesStartWithDefault() {
        val names = listOf(
            "English", "Spanish", "French", "German", "Italian", "Portuguese", "Dutch", "Swedish", "Danish", "Norwegian",
            "Finnish", "Polish", "Greek", "Turkish", "Russian", "Arabic", "Hindi", "Chinese", "Japanese", "Korean",
        )
        val expected = PLAYBACK_LANGUAGES.map { it.code }.zip(names)
        val audio = audioLanguageChoices(EnglishTexts)
        assertEquals(null to "Stream default", audio.first())
        assertEquals(expected, audio.drop(1))
        val subs = subtitleLanguageChoices(EnglishTexts)
        assertEquals(null to "Off", subs.first())
        assertEquals(expected, subs.drop(1))
    }

    @Test fun engineChoiceTexts() {
        assertEquals(
            listOf("Small (fastest channel change)", "Normal", "Large (for unsteady Wi-Fi)"),
            BufferPreset.entries.map { EnglishTexts.get(it.labelRes) },
        )
        assertEquals(listOf("Hardware", "Software"), DecoderChoice.entries.map { EnglishTexts.get(it.labelRes) })
        assertEquals(listOf("Auto", "Standard (ignore stream colour tags)"), ColourMode.entries.map { EnglishTexts.get(it.labelRes) })
        assertEquals(listOf("Auto", "Off"), Passthrough.entries.map { EnglishTexts.get(it.labelRes) })
    }

    @Test fun languageTextFallsBackToTheCode() {
        assertEquals("German", languageText(subtitleLanguageChoices(EnglishTexts), "de"))
        assertEquals("Off", languageText(subtitleLanguageChoices(EnglishTexts), null))
        assertEquals("Stream default", languageText(audioLanguageChoices(EnglishTexts), null))
        assertEquals("xx", languageText(audioLanguageChoices(EnglishTexts), "xx"))
    }
}
