package dev.cluvex.zedsecure.platform

import dev.cluvex.zedsecure.domain.config.LocalProxyAuth
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * hide.me REST dial (Android + desktop share the JVM source set).
 * The endpoint chains to hide.me's own root CA, bundled below
 * from the official open-source clients (CA.pem), over TLS 1.3
 * only. The hostname must be a hideservers.net name — checked
 * here as well as by the caller — and the chain must anchor to
 * the bundled root; there is no trust-all fallback. When
 * [socksPort] is given the TCP dial goes through that local
 * SOCKS5 (an already-running engine) so the account bootstrap
 * still works where the direct path is filtered.
 */
internal actual suspend fun hideMeRestPost(
    hostname: String,
    port: Int,
    action: String,
    jsonBody: String,
    socksPort: Int?,
): HttpTextResponse = withContext(Dispatchers.IO) {
    require(hostname == "hideservers.net" || hostname.endsWith(".hideservers.net")) {
        "hide.me REST host is not a hideservers.net name: $hostname"
    }
    val raw = Socket()
    try {
        raw.tcpNoDelay = true
        raw.soTimeout = READ_TIMEOUT_MS
        if (socksPort != null) {
            raw.connect(InetSocketAddress("127.0.0.1", socksPort), CONNECT_TIMEOUT_MS)
            socks5Handshake(raw, hostname, port, LocalProxyAuth.current)
        } else {
            raw.connect(InetSocketAddress(hostname, port), CONNECT_TIMEOUT_MS)
        }
        val tls = hideMeSslContext().socketFactory.createSocket(raw, hostname, port, true) as SSLSocket
        tls.useClientMode = true
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.sslParameters = tls.sslParameters.apply {
            serverNames = listOf(SNIHostName(hostname))
            // No endpoint identification: the server certificate is
            // issued for hideservers.net names under hide.me's own
            // CA (the official Linux client pins SNI/verification
            // the same way); the CA anchor plus the hostname check
            // above is the verification.
            endpointIdentificationAlgorithm = null
        }
        tls.soTimeout = READ_TIMEOUT_MS
        tls.startHandshake()
        // The chain anchors to hide.me's root above; also require the
        // leaf to name this exact host, so a certificate issued for a
        // different hideservers.net name cannot impersonate it.
        val verified = javax.net.ssl.HttpsURLConnection
            .getDefaultHostnameVerifier().verify(hostname, tls.session)
        if (!verified) throw IOException("hide.me certificate does not match $hostname")
        val payload = jsonBody.encodeToByteArray()
        val head = buildString {
            append("POST /v1.0.0/$action HTTP/1.1\r\n")
            append("Host: $hostname:$port\r\n")
            append("User-Agent: HIDE.ME.LINUX.CLI-0.9.15\r\n")
            append("Content-Type: application/json\r\n")
            append("Accept: application/json\r\n")
            append("Accept-Encoding: identity\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        tls.outputStream.write(head.encodeToByteArray())
        tls.outputStream.write(payload)
        tls.outputStream.flush()
        val inp = BufferedInputStream(tls.inputStream)
        val statusLine = readLine(inp) ?: throw EOFException("hide.me REST sent no response")
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw IOException("hide.me REST bad status line")
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(inp) ?: throw EOFException("hide.me REST headers were cut short")
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
            }
        }
        val body = if (code == 204 || code == 304) "" else readBody(inp, headers)
        HttpTextResponse(code, body, headers)
    } finally {
        runCatching { raw.close() }
    }
}

// Short on purpose: restCall tries up to four combinations
// (432/430, direct/SOCKS) on the connect path, so per-attempt
// timeouts multiply. 8s/15s still leaves ample room for a TLS
// handshake and a small JSON reply on a slow link.
private const val CONNECT_TIMEOUT_MS = 8_000
private const val READ_TIMEOUT_MS = 15_000

@Volatile
private var cachedContext: SSLContext? = null

private fun hideMeSslContext(): SSLContext {
    cachedContext?.let { return it }
    val cf = CertificateFactory.getInstance("X.509")
    val ca = cf.generateCertificate(ByteArrayInputStream(HIDEME_ROOT_CA_PEM.encodeToByteArray()))
        as X509Certificate
    val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setCertificateEntry("hideme-root-ca", ca)
    }
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(ks)
    val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    val context = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(trustManager), SecureRandom())
    }
    cachedContext = context
    return context
}

private fun readLine(inp: InputStream): String? {
    val line = ByteArrayOutputStream()
    while (true) {
        val c = inp.read()
        if (c < 0) return if (line.size() == 0) null else line.toByteArray().decodeToString()
        if (c == '\n'.code) break
        line.write(c)
        if (line.size() > 16_384) throw IOException("hide.me REST line too long")
    }
    return line.toByteArray().decodeToString().removeSuffix("\r")
}

private fun readBody(inp: InputStream, headers: Map<String, String>): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    fun add(bytes: ByteArray, count: Int) {
        out.write(bytes, 0, count)
        if (out.size() > 1_000_000) throw IOException("hide.me REST body too large")
    }
    val chunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
    val length = headers["content-length"]?.substringBefore(',')?.trim()?.toLongOrNull()
    when {
        chunked -> while (true) {
            val sizeLine = readLine(inp) ?: throw EOFException("hide.me REST chunked body was cut short")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)
                ?: throw IOException("hide.me REST bad chunk size")
            if (size == 0L) {
                while (true) {
                    val trailer = readLine(inp) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            var left = size
            while (left > 0) {
                val n = inp.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n < 0) throw EOFException("hide.me REST chunked body was cut short")
                add(buffer, n)
                left -= n
            }
            readLine(inp)
        }
        length != null -> {
            var left = length
            while (left > 0) {
                val n = inp.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n < 0) throw EOFException("hide.me REST body was cut short")
                add(buffer, n)
                left -= n
            }
        }
        else -> while (true) {
            val n = inp.read(buffer)
            if (n < 0) break
            add(buffer, n)
        }
    }
    return out.toByteArray().decodeToString()
}

// Hide.Me Root CA (eVenture Limited, valid to 2046), bundled from
// the official open-source clients' CA.pem. A trust anchor only;
// no hide.me code is shipped.
private const val HIDEME_ROOT_CA_PEM = """-----BEGIN CERTIFICATE-----
MIIKJDCCBgygAwIBAgIQVc9ekKx5ZIkHcGchmaaVEzANBgkqhkiG9w0BAQ0FADCB
kTELMAkGA1UEBhMCTVkxHDAaBgNVBAgME1dpbGF5YWggUGVyc2VrdXR1YW4xDzAN
BgNVBAcMBkxhYnVhbjEZMBcGA1UECgwQZVZlbnR1cmUgTGltaXRlZDEeMBwGA1UE
CwwVQ2VydGlmaWNhdGUgQXV0aG9yaXR5MRgwFgYDVQQDDA9IaWRlLk1lIFJvb3Qg
Q0EwHhcNMTYwMTE3MjExMDI0WhcNNDYwMTA5MjExMDI0WjCBkTELMAkGA1UEBhMC
TVkxHDAaBgNVBAgME1dpbGF5YWggUGVyc2VrdXR1YW4xDzANBgNVBAcMBkxhYnVh
bjEZMBcGA1UECgwQZVZlbnR1cmUgTGltaXRlZDEeMBwGA1UECwwVQ2VydGlmaWNh
dGUgQXV0aG9yaXR5MRgwFgYDVQQDDA9IaWRlLk1lIFJvb3QgQ0EwggQiMA0GCSqG
SIb3DQEBAQUAA4IEDwAwggQKAoIEAQDX8zVTP6FQ4gJ+4e06bxvxifNHK8ht0RZn
zCNrrwkekpB4ojXDghNfS38oK80RfygC8LXN7SnLv+0xw5dRZ3QVIZJnd/DtX2EF
ZVxMyccJkLj8IEZv4Yx7zPnKI9EcQwo64O7npz28JZAGwexmK1W7ohm9VaAAtUPY
6Ej7k/wsJi2d5BeHzYRrfJX3nEft8hbotwsFLPsngDciS3yE2B5zH/PJOZ5uzr/5
djAbeFktfHR6ywbxE2CYjz2pVUfqvzjzwNj5BJPp3K5iTL/oL1xrAkQ5xSPtHbP0
ZCMmR//PC73cqkI6bAw8YAjvq0CG7wSC3rCfzgz3RGGPHMVUmB+GGu1KZoGisexm
9Y3ovmgubM+eE23aMBObf6tcRp1hSv7+EenlqAbyqQ5JqltWgsjEcV6THRKFmlSS
CP84kZK+nLnoto6MEG8sK9d02+iYWPQbVQ9X7O6pMHgVj7vnOLuW6i+hKT/pcsnU
8yhu2495Q07NDAAeX12dMbHhfLAs+DMtxjkj9SxejCS3Gi/XxON0E1NVVNEcl4yu
TODIJVfh/+uDdUn6v8tP7XmIFlKlfyQzfxND/VlRAep1Tt4i04KAhW0SG5/qaXoP
YROoP7eA0igKI5PxGbUZw/ym0i+1iXHR5XqfavZRM6gpOlDH2D9Mo64JfJTWT8J0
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
K127pRfgZn0=
-----END CERTIFICATE-----"""
