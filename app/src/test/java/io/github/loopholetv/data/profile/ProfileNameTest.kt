package io.github.loopholetv.data.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class ProfileNameTest {
    @Test fun trimsAndCountsUserPerceivedCharacters() {
        assertEquals("Anna", ProfileName.validate("  Anna \t"))
        // A family emoji (several code points joined) and a letter with a combining accent are one character each.
        val family = "👨‍👩‍👧‍👦"
        assertEquals(family.repeat(5), ProfileName.validate(family.repeat(5)))
        assertNull(ProfileName.validate(family.repeat(21)))
        val accented = "é"
        assertEquals(accented.repeat(20), ProfileName.validate(accented.repeat(20)))
        assertNull(ProfileName.validate(accented.repeat(21)))
    }

    @Test fun twentyAreValidTwentyOneAreNot() {
        assertEquals("a".repeat(20), ProfileName.validate("a".repeat(20)))
        assertNull(ProfileName.validate("a".repeat(21)))
        // Spaces around the name do not count towards the 20.
        assertEquals("a".repeat(20), ProfileName.validate("  " + "a".repeat(20) + "  "))
    }

    @Test fun aNameOfMoreThan64Utf16UnitsIsInvalidWhateverItsCharacterCount() {
        // Five family emoji are five characters but 55 units; six are 66 units, more than a message may carry.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        assertEquals(11, family.length)
        assertEquals(family.repeat(5), ProfileName.validate(family.repeat(5)))
        assertNull(ProfileName.validate(family.repeat(6)))
        assertEquals("a".repeat(20), ProfileName.validate("a".repeat(20)))
    }

    @Test fun moreThanTwentyCharactersUnderTheUnitCapIsInvalidByTheCharacterCount() {
        // A letter and a combining accent are two units and one character: 21 of them are 42 units, well under 64.
        val accented = "e\u0301"
        assertEquals(2, accented.length)
        assertEquals(accented.repeat(20), ProfileName.validate(accented.repeat(20)))
        assertNull(ProfileName.validate(accented.repeat(21)))
        assertFalse(ProfileName.fitsLength(accented.repeat(21)))
    }

    @Test fun emptyAfterTrimIsInvalid() {
        assertNull(ProfileName.validate(""))
        assertNull(ProfileName.validate("   \t "))
    }

    @Test fun normaliseIgnoresCaseWithoutLocaleSurprises() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("kid", ProfileName.normalise("KID"))
            assertEquals("i", ProfileName.normalise("I"))
            assertNotEquals(ProfileName.normalise("I"), ProfileName.normalise("ı"))
            assertEquals(ProfileName.normalise("Anna"), ProfileName.normalise("  aNNa "))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun controlCharactersAreRefused() {
        // Tab and newline inside a name, DEL, and a C1 control: category Cc.
        for (text in listOf("An\tna", "An\nna", "An\u007Fna", "An\u0085na", "An\u0000na")) {
            assertNull(text, ProfileName.validate(text))
            assertEquals(ProfileName.Check.HiddenCharacters, ProfileName.check(text))
        }
        // Edge whitespace is trimmed, not refused.
        assertEquals("Anna", ProfileName.validate("\n Anna\t"))
    }

    @Test fun formatCharactersAreRefused() {
        val cases = mapOf(
            "bidi override" to "An\u202Ena",
            "right-to-left mark" to "Anna\u200F",
            "isolate" to "\u2066Anna",
            "zero-width space" to "An\u200Bna",
            "soft hyphen" to "An\u00ADna",
            "word joiner" to "An\u2060na",
            "byte order mark" to "\uFEFFAnna",
        )
        for ((what, text) in cases) assertNull(what, ProfileName.validate(text))
    }

    @Test fun aZeroWidthJoinerAloneIsRefusedButEmojiSequencesStayValid() {
        assertNull(ProfileName.validate("\u200DAnna"))
        assertNull(ProfileName.validate("Anna\u200D"))
        // Doubled, or next to a space, a joiner is no joiner.
        assertNull(ProfileName.validate("An\u200D\u200Dna"))
        assertNull(ProfileName.validate("An \u200Dna"))
        assertNull(ProfileName.validate("An\u200D na"))
        // Next to an emoji, a letter is still a visible character on both sides.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        assertEquals(family, ProfileName.validate(family))
        // A heart with its variation selector joined to fire, and a person with a skin tone joined to an object.
        val heartOnFire = "\u2764\uFE0F\u200D\uD83D\uDD25"
        assertEquals(heartOnFire, ProfileName.validate(heartOnFire))
        val scientist = "\uD83E\uDDD1\uD83C\uDFFD\u200D\uD83D\uDD2C"
        assertEquals(scientist, ProfileName.validate(scientist))
    }

    @Test fun joinersBetweenVisibleCharactersKeepPersianKurdishAndIndicNamesValid() {
        // Persian "mi-khahad" with a zero-width non-joiner between its letters.
        val persian = "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u062F"
        assertEquals(persian, ProfileName.validate(persian))
        // Hindi "kshatriya": ka, virama, a zero-width joiner after the virama, then a letter.
        val conjunct = "\u0915\u094D\u200D\u0937"
        assertEquals(conjunct, ProfileName.validate(conjunct))
        // Malayalam chillu written with a joiner.
        val chillu = "\u0D28\u0D4D\u200D\u0D2E"
        assertEquals(chillu, ProfileName.validate(chillu))
        assertEquals("An\u200Cna", ProfileName.validate("An\u200Cna"))
        // Never at an end.
        assertNull(ProfileName.validate("\u200C\u0645"))
        assertNull(ProfileName.validate("\u0645\u200C"))
        assertNull(ProfileName.validate("\u0645\u200C\u200C\u06CC"))
        assertNull(ProfileName.validate("\u0645\u200C\u200D\u06CC"))
    }

    @Test fun anEmojiTagSequenceIsValidWholeAndALoneTagIsNot() {
        val england = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F"
        assertEquals(england, ProfileName.validate(england))
        assertEquals(england + "Ann", ProfileName.validate(england + "Ann"))
        // Without its cancel tag, with no flag in front, or on another character, the tags are hidden text.
        assertNull(ProfileName.validate(england.dropLast(2)))
        assertNull(ProfileName.validate("\uDB40\uDC67Ann"))
        assertNull(ProfileName.validate("A" + england.drop(2)))
        assertNull(ProfileName.validate("\uDB40\uDC7F"))
    }

    @Test fun aNameMadeOnlyOfBlankLookingCharactersIsRefused() {
        for (blank in listOf("\u3164", "\u115F", "\u1160", "\uFFA0", "\u2800", "\u3164\u2800", "\u2003\u2800", "\u0301")) {
            assertEquals(blank, ProfileName.Check.HiddenCharacters, ProfileName.check(blank))
        }
        // One visible character is enough, blanks around it or not.
        assertEquals("\u3164A", ProfileName.validate("\u3164A"))
        assertEquals("A\u2800", ProfileName.validate("A\u2800"))
    }

    @Test fun accentedAndNonLatinNamesAreUntouched() {
        for (text in listOf("José", "Zoë", "Søren", "Anıl", "李雷", "Мария", "علي", "אורי", "Ann-Marie O'Neil")) {
            assertEquals(text, ProfileName.validate(text))
        }
    }

    @Test fun checkSaysWhyANameIsRefused() {
        assertEquals(ProfileName.Check.Empty, ProfileName.check("   "))
        assertEquals(ProfileName.Check.TooLong, ProfileName.check("a".repeat(21)))
        assertEquals(ProfileName.Check.TooLong, ProfileName.check("a".repeat(65)))
        // Too many units wins over what the units are.
        assertEquals(ProfileName.Check.TooLong, ProfileName.check("\u202E".repeat(65)))
        assertEquals(ProfileName.Check.HiddenCharacters, ProfileName.check("a\u202Eb"))
        assertEquals(ProfileName.Check.Ok("Anna"), ProfileName.check(" Anna "))
    }

    @Test fun theOutcomeNeverShowsTheName() {
        assertFalse("Anna" in ProfileName.check("Anna").toString())
    }
}
