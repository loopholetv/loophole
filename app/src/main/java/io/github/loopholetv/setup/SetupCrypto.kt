package io.github.loopholetv.setup

import androidx.annotation.WorkerThread
import io.github.loopholetv.crypto.CodeSeal
import java.security.SecureRandom

/**
 * Seals a setup with a short numeric code: [CodeSeal] with the additional data a setup request
 * binds it to. Slow by design (key stretching): call from a background dispatcher.
 */
object SetupCrypto {
    /** Additional authenticated data that ties a sealed blob to one request. */
    fun aadFor(requestId: String): ByteArray = "loophole-setup-v1|$requestId".toByteArray(Charsets.UTF_8)

    fun newCode(random: SecureRandom = SecureRandom()): String = CodeSeal.newCode(random)

    /**
     * Seals [plain] with a 4-digit [code]. [aad] is authenticated but not stored, so the
     * blob only opens with the same [aad] (see [aadFor]). Slow: call from a background dispatcher.
     * @throws IllegalArgumentException if [code] is not exactly four digits.
     */
    @WorkerThread
    fun seal(
        plain: ByteArray,
        code: String,
        aad: ByteArray = ByteArray(0),
        random: SecureRandom = SecureRandom(),
    ): ByteArray = CodeSeal.seal(plain, code, aad, random)

    /** Null for a wrong code or [aad], a damaged blob or anything too short. See [CodeSeal.open]. */
    @WorkerThread
    fun open(sealed: ByteArray, code: String, aad: ByteArray = ByteArray(0)): ByteArray? = CodeSeal.open(sealed, code, aad)

    /** PBKDF2 with HMAC-SHA256 (RFC 8018). */
    internal fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray =
        CodeSeal.pbkdf2Sha256(password, salt, iterations, length)
}
