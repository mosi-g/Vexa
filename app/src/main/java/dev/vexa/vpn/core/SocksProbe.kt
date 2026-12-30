package dev.vexa.vpn.core

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocketFactory

/**
 * Blocking real-delay probe through a loopback SOCKS5 front: raw
 * SOCKS5 CONNECT with a domain address (DNS stays inside the tunnel,
 * never resolved locally), then an HTTP GET — over TLS for https
 * URLs — timing to the first response byte. Replaces the old
 * in-process core's measureDelay now that Xray runs as a process.
 * Returns milliseconds (>0) or -1.
 */
object SocksProbe {

    fun httpDelay(
        url: String,
        socksPort: Int,
        user: String? = null,
        pass: String? = null,
        timeoutMs: Int = 8_000,
    ): Long {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return -1L
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return -1L
        val https = uri.scheme.equals("https", ignoreCase = true)
        val port = uri.port.takeIf { it > 0 } ?: if (https) 443 else 80
        val path = (uri.rawPath?.takeIf { it.isNotBlank() } ?: "/") +
            (uri.rawQuery?.let { "?$it" } ?: "")
        val started = System.nanoTime()
        return try {
            Socket().use { raw ->
                raw.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
                raw.soTimeout = timeoutMs
                socksConnect(raw, host, port, user, pass)
                val socket: Socket = if (https) {
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    factory.createSocket(raw, host, port, true).also {
                        it.soTimeout = timeoutMs
                        (it as javax.net.ssl.SSLSocket).startHandshake()
                    }
                } else {
                    raw
                }
                val out = socket.getOutputStream()
                out.write(
                    ("GET $path HTTP/1.1\r\nHost: $host\r\n" +
                        "User-Agent: Vexa\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val first = socket.getInputStream().read()
                if (first < 0) -1L
                else ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)
            }
        } catch (e: Exception) {
            -1L
        }
    }

    /** SOCKS5 handshake + CONNECT to a domain name. Throws on refusal. */
    fun socksConnect(socket: Socket, host: String, port: Int, user: String?, pass: String?) {
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        if (user.isNullOrEmpty()) {
            out.write(byteArrayOf(5, 1, 0))
        } else {
            out.write(byteArrayOf(5, 2, 0, 2))
        }
        out.flush()
        val greeting = readN(input, 2)
        check(greeting[0] == 5.toByte()) { "not a SOCKS5 proxy" }
        when (greeting[1].toInt()) {
            0 -> Unit
            2 -> {
                val u = user.orEmpty().toByteArray(Charsets.UTF_8)
                val p = pass.orEmpty().toByteArray(Charsets.UTF_8)
                check(u.size in 1..255 && p.size <= 255) { "bad SOCKS credentials" }
                out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                out.flush()
                val auth = readN(input, 2)
                check(auth[1] == 0.toByte()) { "SOCKS authentication refused" }
            }
            else -> error("SOCKS authentication method refused")
        }
        val hostBytes = host.toByteArray(Charsets.UTF_8)
        check(hostBytes.size in 1..255) { "host name too long" }
        out.write(
            byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()) + hostBytes +
                byteArrayOf((port shr 8).toByte(), port.toByte()),
        )
        out.flush()
        val head = readN(input, 4)
        check(head[1] == 0.toByte()) { "SOCKS CONNECT refused (${head[1].toInt() and 0xFF})" }
        when (head[3].toInt()) {
            1 -> readN(input, 6)
            4 -> readN(input, 18)
            3 -> readN(input, input.read() + 2)
            else -> error("bad SOCKS reply")
        }
    }

    private fun readN(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw java.io.EOFException("SOCKS proxy closed the connection")
            offset += read
        }
        return buffer
    }
}
