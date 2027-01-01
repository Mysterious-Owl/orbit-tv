package dev.orbit.launcher

import dev.orbit.shared.Proof
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * The TV's own key and certificate for encrypted connections from the phone app. Made once on the TV, kept in
 * Orbit's private files. Phones don't rely on who signed it: the TV vouches for it with the secret it shares
 * with each phone ([Proof.signTls]). No Android code.
 */
class TvCert private constructor(private val key: PrivateKey, private val cert: X509Certificate) {

    val fingerprint: String = Proof.sha256(cert.encoded)

    fun context(): SSLContext {
        val none = CharArray(0)
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, none)
            setKeyEntry("tv", key, none, arrayOf(cert))
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, none) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, SecureRandom()) }
    }

    companion object {
        /** Reads the certificate from [dir], or makes it the first time. */
        fun load(dir: File): TvCert {
            val keyFile = File(dir, "key.pk8")
            val certFile = File(dir, "cert.der")
            try {
                return TvCert(
                    KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes())),
                    parse(certFile.readBytes()))
            } catch (_: Exception) {}   // not there yet, or damaged
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val der = selfSigned(pair)
            dir.mkdirs()
            keyFile.writeBytes(pair.private.encoded)
            certFile.writeBytes(der)
            return TvCert(pair.private, parse(der))
        }

        private fun parse(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        /** The smallest X.509 certificate that works. Android has no public way to make one around a key of our own. */
        private fun selfSigned(pair: KeyPair): ByteArray {
            val ecdsaSha256 = seq(byteArrayOf(0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x04, 0x03, 0x02))
            val name = seq(der(0x31, seq(byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03), der(0x0c, "Orbit TV".toByteArray()))))
            // Wide, because the TV's clock can be wrong after power-on and phones don't look at it.
            val valid = seq(der(0x17, "200101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray()))
            val serial = ByteArray(8).also { SecureRandom().nextBytes(it); it[0] = 1 }
            val body = seq(der(0xa0, der(2, byteArrayOf(2))), der(2, serial), ecdsaSha256, name, valid, name, pair.public.encoded)
            val signature = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(body); sign() }
            return seq(body, ecdsaSha256, der(3, byteArrayOf(0), signature))
        }

        private fun seq(vararg parts: ByteArray) = der(0x30, *parts)

        private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val n = parts.sumOf { it.size }
            val out = ByteArrayOutputStream()
            out.write(tag)
            when {
                n < 0x80 -> out.write(n)
                n < 0x100 -> { out.write(0x81); out.write(n) }
                else -> { out.write(0x82); out.write(n shr 8); out.write(n) }
            }
            parts.forEach(out::write)
            return out.toByteArray()
        }
    }
}
