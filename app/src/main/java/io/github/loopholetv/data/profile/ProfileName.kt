package io.github.loopholetv.data.profile

import android.icu.text.BreakIterator
import java.util.Locale

/** The rules for what a profile is called, in one place. */
object ProfileName {
    const val MAX_LENGTH = 20

    /** The most UTF-16 units a name may take: bounds what a name can weigh in a message and in storage. */
    const val MAX_UNITS = 64

    private const val ZWJ = 0x200D
    private const val ZWNJ = 0x200C
    private const val BLACK_FLAG = 0x1F3F4
    private const val TAG_FIRST = 0xE0020
    private const val TAG_LAST_LETTER = 0xE007E
    private const val TAG_CANCEL = 0xE007F

    /** Letters and symbols that draw as empty space: Hangul fillers and the blank braille cell. */
    private val BLANK_LOOKING = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)

    /** The form two names are compared in: trimmed and lower-cased without the device's language rules. */
    fun normalise(text: String): String = text.trim().lowercase(Locale.ROOT)

    /** Why a name is refused, or the clean name. */
    sealed interface Check {
        data class Ok(val name: String) : Check {
            override fun toString() = "Ok"
        }

        /** Nothing but spaces, or nothing. */
        data object Empty : Check

        /** More than [MAX_LENGTH] user-perceived characters, or more than [MAX_UNITS] UTF-16 units. */
        data object TooLong : Check

        /** A control or invisible formatting character (see [check]). */
        data object HiddenCharacters : Check
    }

    /**
     * Judges [text]. It is trimmed first; then it must be 1 to [MAX_LENGTH] user-perceived characters and at most
     * [MAX_UNITS] UTF-16 units, and hold no character of the Unicode categories Cc (control) or Cf (format): they
     * draw nothing, so they let two names look alike, and bidi overrides could reorder what is shown around them.
     * Two exceptions keep real names working. A zero-width non-joiner (U+200C) or joiner (U+200D) is allowed between
     * two visible characters (letters, marks or symbols), never at an end and never doubled: Persian, Kurdish and
     * Indic names need them, and so do emoji sequences. An emoji tag sequence (the black flag U+1F3F4, tags
     * U+E0020..U+E007E, then the cancel tag U+E007F) is allowed whole; a tag anywhere else is refused. Every other
     * control or format character is refused. A name must also hold one character that shows something: names of
     * blanks only (whitespace, Hangul fillers, the blank braille cell) are refused with the same reason.
     */
    fun check(text: String): Check {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Check.Empty
        if (trimmed.length > MAX_UNITS) return Check.TooLong
        if (hasHiddenCharacters(trimmed)) return Check.HiddenCharacters
        if (characterCount(trimmed) > MAX_LENGTH) return Check.TooLong
        return Check.Ok(trimmed)
    }

    /** The trimmed [text] when [check] accepts it, else null. */
    fun validate(text: String): String? = (check(text) as? Check.Ok)?.name

    /** The first user-perceived character of [text], upper-cased the same way in every language; empty for a blank text. */
    fun initial(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val iterator = java.text.BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(trimmed)
        val end = iterator.next()
        val first = if (end == java.text.BreakIterator.DONE) trimmed else trimmed.substring(0, end)
        return first.uppercase(Locale.ROOT)
    }

    /** Whether [text] is at most [MAX_LENGTH] user-perceived characters, as it stands (no trimming). */
    fun fitsLength(text: String): Boolean = characterCount(text) <= MAX_LENGTH

    private fun hasHiddenCharacters(text: String): Boolean {
        val points = text.codePoints().toArray()
        var i = 0
        while (i < points.size) {
            val cp = points[i]
            val type = Character.getType(cp)
            if (cp == BLACK_FLAG) {
                val end = tagRunEnd(points, i)
                if (end > i) { i = end + 1; continue }
            }
            if (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()) {
                val joiner = cp == ZWJ || cp == ZWNJ
                if (!(joiner && i > 0 && i + 1 < points.size && isVisible(points[i - 1]) && isVisible(points[i + 1]))) return true
            }
            i++
        }
        // A name of blanks only shows nothing: it needs one character a person can see.
        return points.none { isVisible(it) && Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    }

    /** The index of the cancel tag closing an emoji tag sequence that starts with the flag at [at], or -1. */
    private fun tagRunEnd(points: IntArray, at: Int): Int {
        var j = at + 1
        while (j < points.size && points[j] in TAG_FIRST..TAG_LAST_LETTER) j++
        return if (j > at + 1 && j < points.size && points[j] == TAG_CANCEL) j else -1
    }

    /** A letter, a mark or a symbol (emoji): what joiners may sit between, and what makes a name show something. */
    private fun isVisible(cp: Int): Boolean {
        if (cp in BLANK_LOOKING) return false
        return when (Character.getType(cp).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
            Character.OTHER_LETTER, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK,
            Character.OTHER_SYMBOL, Character.MODIFIER_SYMBOL, Character.DECIMAL_DIGIT_NUMBER,
            Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.OTHER_PUNCTUATION, Character.DASH_PUNCTUATION,
            Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.CONNECTOR_PUNCTUATION,
            Character.START_PUNCTUATION, Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION,
            Character.FINAL_QUOTE_PUNCTUATION,
            -> true
            else -> false
        }
    }

    private fun characterCount(text: String): Int {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) count++
        return count
    }
}
