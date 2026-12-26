package dev.orbit.remote

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * How the TV shows that it is the one this phone paired with, before the phone sends its token.
 * The same as in the TV's PhoneAuth.kt. No Android code, so it is tested on the PC.
 */
object TvProof {
    /** What the TV keeps for this check. It can't be turned back into the token. */
    fun key(token: String): String =
        MessageDigest.getInstance("SHA-256").digest("orbit-proof|$token".toByteArray()).toHex()

    /** [address] is where the phone reached the TV, so another device can't pass on the real TV's answer. */
    fun matches(token: String, nonce: String, address: String, proof: String): Boolean {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key(token).toByteArray(), "HmacSHA256"))
        val want = mac.doFinal("$nonce|$address".toByteArray()).toHex()
        return MessageDigest.isEqual(want.toByteArray(), proof.toByteArray())
    }

    fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
