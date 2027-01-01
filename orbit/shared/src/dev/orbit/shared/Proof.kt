package dev.orbit.shared

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * How the TV shows that it is the one a phone paired with, before the phone sends its token.
 * Both apps use this file. No Android code, so it is tested on the PC.
 */
object Proof {
    /** What the TV keeps for this. It can't be turned back into the token. */
    fun key(token: String): String = sha256("orbit-proof|$token".toByteArray())

    /** For phone apps from before the encrypted connection. */
    fun sign(key: String, nonce: String, address: String): String = hmac(key, "$nonce|$address")

    /**
     * Vouches for the TV's certificate. [nonce] is the phone's random number, so an old answer is no use.
     * [address] is where the phone reached the TV, so another device can't pass the answer on as its own.
     */
    fun signTls(key: String, nonce: String, address: String, port: Int, cert: String): String =
        hmac(key, "tls|$nonce|$address|$port|$cert")

    fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).toHex()

    fun ByteArray.toHex() = joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    private fun hmac(key: String, text: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
        return mac.doFinal(text.toByteArray()).toHex()
    }
}
