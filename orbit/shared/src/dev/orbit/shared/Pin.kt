package dev.orbit.shared

import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Encrypted connections to one TV only: the one whose certificate has the SHA-256 [cert]. The TV makes its
 * certificate itself, so no authority vouches for it, and its address is no name; neither is looked at.
 * Keep one Pin per TV: connections are reused only within the same one.
 */
class Pin(val cert: String) {
    private val trust = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) {
            val c = chain?.firstOrNull() ?: throw CertificateException("No certificate")
            if (!Proof.same(Proof.sha256(c.encoded), cert)) throw CertificateException("Not the paired TV")
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = throw CertificateException()
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    val sockets: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory

    /** The certificate itself was compared, which says more than a name in it. */
    val anyName = HostnameVerifier { _, _ -> true }
}
