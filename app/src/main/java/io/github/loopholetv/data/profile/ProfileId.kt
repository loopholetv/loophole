package io.github.loopholetv.data.profile

import java.security.SecureRandom

/**
 * Who a piece of watching state belongs to: `main` (the original profile, on every TV) or 16 lower-case hex
 * digits. Parsing is strict, so a value that passed [parse] is safe to inline as a quoted literal in SQL.
 * Ids are random, not secret, but are still kept out of logs: [toString] shows no digits.
 */
@JvmInline
value class ProfileId private constructor(val value: String) {
    /** Whether this is the original profile, which exists on every TV and cannot be deleted. */
    val isOriginal: Boolean get() = value == MAIN_VALUE

    override fun toString(): String = if (value == MAIN_VALUE) MAIN_VALUE else "profile"

    companion object {
        private const val MAIN_VALUE = "main"
        private const val HEX_LENGTH = 16
        private const val HEX = "0123456789abcdef"

        val MAIN = ProfileId(MAIN_VALUE)

        /** The id written as [text], or null when it is anything but `main` or 16 lower-case hex digits. */
        fun parse(text: String): ProfileId? = when {
            text == MAIN_VALUE -> MAIN
            text.length == HEX_LENGTH && text.all { it in HEX } -> ProfileId(text)
            else -> null
        }

        fun random(random: SecureRandom): ProfileId {
            val chars = CharArray(HEX_LENGTH) { HEX[random.nextInt(HEX.length)] }
            return ProfileId(String(chars))
        }
    }
}
