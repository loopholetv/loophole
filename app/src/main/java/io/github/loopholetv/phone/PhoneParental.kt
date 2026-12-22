package io.github.loopholetv.phone

import io.github.loopholetv.data.parental.PinCleared
import io.github.loopholetv.data.parental.PinTries
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.data.settings.SettingsLock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the phone server needs from the PIN: its settings, a raw PIN check, and when start-up is done. */
class PhoneParental(
    /** Completes once the start-up relock has run; routes wait for it before answering. */
    val ready: suspend () -> Unit = { },
    val settings: suspend () -> ParentalSettings = { ParentalSettings() },
    /** A raw check with no side effects. Only called with exactly four ASCII digits. */
    val matches: suspend (pin: String) -> Boolean = { false },
    /** False while a Kids profile is in use: no phone may unlock then, whatever PIN it types. */
    val allowUnlock: () -> Boolean = { true },
    /** Removes the PIN and every lock, as the TV's own Forgot PIN does. */
    val forgot: suspend () -> Unit = { },
    /** Milliseconds. */
    val clock: () -> Long = System::currentTimeMillis,
)

/** The outcome of a PIN typed on a phone. */
internal sealed interface PhonePin {
    data object Ok : PhonePin

    data object Wrong : PhonePin

    /** A Kids profile is in use: nothing is checked and nothing unlocks. */
    data object Kids : PhonePin

    data class Wait(val seconds: Int) : PhonePin
}

/**
 * Which phones have entered the PIN. A session is named by an opaque id: a direct phone's cookie
 * token, or [forwardedKey] for a phone paired with another TV. The unlock belongs to one session,
 * lives in memory only, and never touches the TV's own lock state. Wrong tries are counted per session.
 */
internal class PhoneSessions(private val parental: PhoneParental) {
    private class Session(val tries: PinTries) {
        @Volatile var untilMs = 0L

        /** When the session last did anything, for pruning forwarded ones. */
        @Volatile var touchedMs = 0L
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    /** Every phone's wrong tries together, so several paired phones can't multiply the rate. */
    private val allTries = PinTries(parental.clock)

    /** Forgot PIN requests from every phone together, limited like wrong tries. */
    private val forgotTries = PinTries(parental.clock)

    /** One PIN check at a time: parallel requests can't outrun the limits. */
    private val checking = Mutex()

    private val hashLock = Any()
    private var knownHash: String? = null
    private var hashKnown = false

    /** The settings now; a PIN that changed or was removed since the last look ends every phone's unlock. */
    private suspend fun settings(): ParentalSettings {
        val s = parental.settings()
        synchronized(hashLock) {
            if (hashKnown && knownHash != s.pinHash) sessions.values.forEach { it.untilMs = 0L }
            knownHash = s.pinHash
            hashKnown = true
        }
        return s
    }

    /** The session id of a phone paired with another TV, from the hash that TV sends; never equal to a cookie token. */
    fun forwardedKey(tokenHash: String): String = "$FORWARDED_PREFIX$tokenHash"

    private fun session(token: String): Session {
        val now = parental.clock()
        if (token.startsWith(FORWARDED_PREFIX)) pruneForwarded(now)
        return sessions.getOrPut(token) { Session(PinTries(parental.clock)) }.also { it.touchedMs = now }
    }

    /**
     * Forwarded ids come from other TVs, so they can't pile up: those idle for longer than any
     * unlock lasts go, and at most [MAX_FORWARDED] stay (the least recently used go first).
     */
    private fun pruneForwarded(now: Long) = synchronized(hashLock) {
        val forwarded = sessions.entries.filter { it.key.startsWith(FORWARDED_PREFIX) }
        forwarded.filter { now - it.value.touchedMs > FORWARDED_IDLE_MS }.forEach { sessions.remove(it.key) }
        val left = forwarded.filter { sessions.containsKey(it.key) }.sortedBy { it.value.touchedMs }
        // Room for the one about to be added.
        left.take((left.size - (MAX_FORWARDED - 1)).coerceAtLeast(0)).forEach { sessions.remove(it.key) }
    }

    /** How many forwarded sessions are held. */
    internal fun forwardedCount(): Int = sessions.keys.count { it.startsWith(FORWARDED_PREFIX) }

    private fun unlocked(token: String?): Boolean {
        val found = token?.let { sessions[it] } ?: return false
        found.touchedMs = parental.clock()
        return parental.clock() < found.untilMs
    }

    /** A PIN exists and this phone hasn't entered it (or its time ran out). */
    suspend fun locked(token: String?): Boolean = settings().hasPin && !unlocked(token)

    /** Proof for this phone alone, when it isn't [locked]; nothing about the TV's own lock changes. */
    suspend fun cleared(token: String?): PinCleared? = if (locked(token)) null else PinCleared()

    /** Every route is closed to this phone: the Settings lock is on, a PIN exists, and it hasn't been entered. */
    suspend fun settingsLocked(token: String?): Boolean {
        val s = settings()
        return s.hasPin && s.settingsLock != SettingsLock.OFF && !unlocked(token)
    }

    /** Checks [pin]; one try at a time per phone, so parallel requests can't outrun the limit. */
    suspend fun enter(token: String, pin: String?): PhonePin {
        // Kids is decided before anything is read or counted: a right PIN opens nothing there.
        if (!parental.allowUnlock()) return PhonePin.Kids
        val session = session(token)
        return checking.withLock {
            val settings = settings()
            // Nothing to check against: nothing is locked.
            if (!settings.hasPin) return@withLock PhonePin.Ok
            waitSeconds(session)?.let { return@withLock PhonePin.Wait(it) }
            // Anything but four ASCII digits is wrong without hashing.
            if (pin != null && isPin(pin) && parental.matches(pin)) {
                session.tries.reset()
                allTries.reset()
                val minutes = settings.unlockMinutes.takeIf { it > 0 } ?: PHONE_UNTIL_LEAVE_MINUTES
                session.untilMs = parental.clock() + minutes * MINUTE_MS
                return@withLock PhonePin.Ok
            }
            session.tries.wrong()
            allTries.wrong()
            waitSeconds(session)?.let { PhonePin.Wait(it) } ?: PhonePin.Wrong
        }
    }

    /**
     * Runs the TV's Forgot PIN, at most five times in a row before a 30 second wait (every call counts, so the
     * route cannot be hammered). Returns the seconds to wait when refused, or null when it ran.
     */
    suspend fun forgot(): Int? = checking.withLock {
        forgotTries.waitSeconds()?.let { return@withLock it }
        forgotTries.wrong()
        parental.forgot()
        null
    }

    /** The longer refusal of this phone's and the all-phones count, or null when a try is allowed. */
    private fun waitSeconds(session: Session): Int? =
        listOfNotNull(session.tries.waitSeconds(), allTries.waitSeconds()).maxOrNull()

    fun forget(token: String) {
        sessions.remove(token)
    }

    private fun isPin(pin: String) = pin.length == PIN_LENGTH && pin.all { it in '0'..'9' }

    private companion object {
        const val FORWARDED_PREFIX = "fwd:"
        const val MAX_FORWARDED = 64

        /** The longest unlock a phone can choose is an hour. */
        const val FORWARDED_IDLE_MS = 60 * 60_000L
        const val PIN_LENGTH = 4
        const val MINUTE_MS = 60_000L

        /** "Until you leave Loophole" has no meaning on a phone, which can't tell when that happens. */
        const val PHONE_UNTIL_LEAVE_MINUTES = 15
    }
}
