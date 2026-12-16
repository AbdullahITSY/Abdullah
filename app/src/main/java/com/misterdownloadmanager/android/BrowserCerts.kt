package com.misterdownloadmanager.android

import android.net.http.SslCertificate
import android.os.Build
import android.util.Log
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object BrowserCerts {
    data class Cert(
        val subject: String,
        val issuer: String,
        val from: java.util.Date?,
        val until: java.util.Date?,
        val sha256: String?,
    )

    data class Probe(val protocol: String, val cipher: String, val chain: List<Cert>)

    fun of(c: SslCertificate): Cert = Cert(
        subject = name(c.issuedTo),
        issuer = name(c.issuedBy),
        from = c.validNotBeforeDate,
        until = c.validNotAfterDate,
        sha256 = x509(c)?.let { sha256(it) },
    )

    fun of(x: X509Certificate): Cert {
        val ssl = SslCertificate(x)
        return Cert(name(ssl.issuedTo), name(ssl.issuedBy), x.notBefore, x.notAfter, sha256(x))
    }

    private fun name(d: SslCertificate.DName?): String {
        if (d == null) return ""
        val parts = listOf(d.cName, d.oName, d.uName).map { it.orEmpty().trim() }.filter { it.isNotEmpty() }.distinct()
        return parts.joinToString(" · ").ifEmpty { d.dName.orEmpty() }
    }

    private fun x509(c: SslCertificate): X509Certificate? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            c.x509Certificate
        } else {
            SslCertificate.saveState(c).getByteArray("x509-certificate")?.let {
                CertificateFactory.getInstance("X.509").generateCertificate(it.inputStream()) as X509Certificate
            }
        }
    } catch (e: Exception) {
        Log.w(Browser.TAG, "a certificate's encoding", e)
        null
    }

    fun sha256(x: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(x.encoded).joinToString(":") { "%02X".format(it) }

    fun probe(host: String, port: Int, done: (Probe?) -> Unit) {
        Thread({
            val answer = try {
                Socket().use { plain ->
                    plain.connect(InetSocketAddress(host, port), 10_000)
                    plain.soTimeout = 10_000
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    (factory.createSocket(plain, host, port, true) as SSLSocket).use { tls ->
                        tls.startHandshake()
                        val session = tls.session
                        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)) {
                            throw javax.net.ssl.SSLPeerUnverifiedException("the certificate isn't for $host")
                        }
                        Probe(
                            session.protocol,
                            session.cipherSuite,
                            session.peerCertificates.filterIsInstance<X509Certificate>().map { of(it) },
                        )
                    }
                }
            } catch (e: Exception) {
                Log.i(Browser.TAG, "a certificate check failed: ${e.javaClass.simpleName}")
                null
            }
            done(answer)
        }, "vdm-cert-check").start()
    }
}
