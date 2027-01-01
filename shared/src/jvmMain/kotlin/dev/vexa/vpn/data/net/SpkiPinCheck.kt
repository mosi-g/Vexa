package dev.vexa.vpn.data.net

import java.io.IOException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLSocket

/**
 * Raw-TLS consumer for [SpkiPins]: the platform Network Security
 * Config only governs HttpURLConnection/WebView, so every raw
 * SSLSocket path to a pinnable host (DoH pinned download, SOCKS
 * raw HTTP, DNS-over-TLS) calls [check] right after the handshake,
 * before any request bytes are sent. Inactive while no verified
 * pins ship (SpkiPins.PINS empty); fail-closed once they do.
 */
object SpkiPinCheck {

    fun check(host: String, socket: SSLSocket) {
        if (SpkiPins.pinsFor(host).isEmpty()) return
        val presented = runCatching {
            socket.session.peerCertificates
                .filterIsInstance<X509Certificate>()
                .map { spkiBase64(it) }
        }.getOrDefault(emptyList())
        if (!SpkiPins.verify(host, presented, todayIso())) {
            runCatching { socket.close() }
            throw IOException(
                "SPKI pin mismatch for $host: presented certificate " +
                    "key does not match the pinned key; refusing",
            )
        }
    }

    /** Base64 SHA-256 of the certificate's SubjectPublicKeyInfo. */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    fun spkiBase64(cert: X509Certificate): String =
        // kotlin.io.encoding, not java.util.Base64 (API 26+; minSdk 24).
        kotlin.io.encoding.Base64.encode(
            MessageDigest.getInstance("SHA-256")
                .digest(cert.publicKey.encoded),
        )

    private fun todayIso(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())
}
