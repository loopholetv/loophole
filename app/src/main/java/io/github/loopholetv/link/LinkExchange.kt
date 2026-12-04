package io.github.loopholetv.link

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The key exchange of a link: each TV makes a P-256 key pair for this request alone, and the
 * 4-digit code only vouches for the exchange. Nothing here is derived from the code by itself:
 * every key comes from the ECDH secret as well, so a recording of the whole exchange holds nothing
 * to try 10^4 codes against.
 *
 * - The transcript [transcript] hashes the request id, both public keys and both TV ids.
 * - `K = HKDF(Z, salt = transcript, info = "loophole-link-v1|" + code)`, `Z` being the ECDH secret.
 * - The TV that types the code sends [confirmation] `"enters"` under K first; the TV that shows it
 *   checks that before it reveals or opens anything, and answers with [confirmation] `"shows"`.
 * - Payloads are sealed with AES-256-GCM under one key per direction derived from K.
 */
internal object LinkExchange {
    const val ENTERS = "enters"
    const val SHOWS = "shows"
    const val CONFIRM_BYTES = 32
    private const val CONTEXT = "loophole-link-v1"
    private const val HMAC = "HmacSHA256"
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_PUBLIC_BYTES = 256

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private val curve: ECParameterSpec by lazy { (newKeyPair().public as ECPublicKey).params }

    /**
     * The public key in [bytes] (X.509), or null unless it is a P-256 point on the curve that is
     * not infinity. Keys come from another TV, so nothing is taken on trust.
     */
    fun decodePublic(bytes: ByteArray): PublicKey? = try {
        if (bytes.size > MAX_PUBLIC_BYTES) return null
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as? ECPublicKey ?: return null
        if (onCurve(key)) key else null
    } catch (_: Exception) {
        null
    }

    private fun onCurve(key: ECPublicKey): Boolean {
        val params = key.params
        val own = curve
        if (params.curve != own.curve || params.generator != own.generator || params.order != own.order || params.cofactor != own.cofactor) return false
        val point = key.w
        if (point == java.security.spec.ECPoint.POINT_INFINITY) return false
        val p = (own.curve.field as java.security.spec.ECFieldFp).p
        val x = point.affineX
        val y = point.affineY
        if (x.signum() < 0 || y.signum() < 0 || x >= p || y >= p) return false
        val left = y.multiply(y).mod(p)
        val right = x.multiply(x).multiply(x).add(own.curve.a.multiply(x)).add(own.curve.b).mod(p)
        return left == right
    }

    /** The ECDH secret, or null when [peer] is not a usable key. */
    fun secret(own: PrivateKey, peer: PublicKey): ByteArray? = try {
        KeyAgreement.getInstance("ECDH").apply {
            init(own)
            doPhase(peer, true)
        }.generateSecret()
    } catch (_: Exception) {
        null
    }

    /** Hash of everything both TVs must agree on. Each part is length-prefixed. */
    fun transcript(requestId: String, entersPublic: ByteArray, showsPublic: ByteArray, entersId: String, showsId: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in listOf(CONTEXT.toByteArray(), requestId.toByteArray(), entersPublic, showsPublic, entersId.toByteArray(), showsId.toByteArray())) {
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(part.size).array())
            digest.update(part)
        }
        return digest.digest()
    }

    /** What a code unlocks, for one exchange. [toString] shows nothing. */
    class Keys(val confirm: ByteArray, val entersToShows: ByteArray, val showsToEnters: ByteArray) {
        override fun toString() = "Keys" // not UI text
    }

    fun derive(secret: ByteArray, transcript: ByteArray, code: String): Keys {
        val k = LinkFrames.hkdf(secret, transcript, "$CONTEXT|$code")
        return Keys(
            confirm = k,
            entersToShows = LinkFrames.hkdf(k, transcript, "$CONTEXT|key|$ENTERS"),
            showsToEnters = LinkFrames.hkdf(k, transcript, "$CONTEXT|key|$SHOWS"),
        )
    }

    /** HMAC(K, side | transcript). */
    fun confirmation(keys: Keys, side: String, transcript: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(keys.confirm, HMAC)) }
        mac.update(side.toByteArray())
        return mac.doFinal(transcript)
    }

    fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

    private fun aad(requestId: String, side: String, transcript: ByteArray) =
        "$CONTEXT|$requestId|$side|".toByteArray() + transcript

    /** nonce | AES-GCM(plain), bound to the request, the sending [side] and the transcript. */
    fun seal(key: ByteArray, plain: ByteArray, requestId: String, side: String, transcript: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad(requestId, side, transcript))
        return nonce + cipher.doFinal(plain)
    }

    /** Null for anything that is not what [seal] made with the same arguments. */
    fun open(key: ByteArray, sealed: ByteArray, requestId: String, side: String, transcript: ByteArray): ByteArray? {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed.copyOfRange(0, NONCE_BYTES)))
            cipher.updateAAD(aad(requestId, side, transcript))
            cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
        } catch (_: Exception) {
            null
        }
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun unhex(text: String): ByteArray? =
        if (text.length % 2 != 0 || !text.all { it in '0'..'9' || it in 'a'..'f' }) null
        else ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
