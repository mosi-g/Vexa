package dev.vexa.vpn.core.store

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Relay-style pinned download for cores.
 *
 * On a censored line the system DNS answer for github.com (and for
 * GitHub's asset hosts) is forged, so a normal download dies even
 * though the same link opens in a browser. Like RelayApp, this
 * resolves the real addresses over DNS-over-HTTPS -- trying several
 * providers, each reached at its well-known bootstrap address so the
 * lookup itself needs no system DNS -- rejects forged-looking
 * answers, then connects to a resolved address with SNI and full TLS
 * hostname verification for the original host. A forged address
 * therefore cannot pass: it would need a valid certificate for
 * github.com. Redirects are followed manually and every hop is
 * resolved and pinned the same way, only to GitHub hosts.
 *
 * This only changes how bytes arrive. SHA-256 verification against
 * the manifest in [CoreStore] is unchanged and fail-closed.
 */
class DohPinnedDownloader(private val lastGoodProvider: String?) {

    data class Result(val status: Int, val providerName: String, val contentLength: Long)

    private val resolved = HashMap<String, Pair<dev.vexa.vpn.platform.DohLogic.Provider, List<String>>>()

    /**
     * GET [url], streaming the body to a fresh [openSink] per attempt. [onProgress] receives
     * (downloaded, total-or-0). Throws with a clear reason when every
     * DoH provider / pinned address fails.
     */
    fun get(
        url: String,
        openSink: () -> OutputStream,
        maxBytes: Long,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Result {
        // Automatic failover: a download that breaks halfway is
        // restarted from a clean sink on the next pinned address,
        // and the whole resolve+download round repeats with a
        // fresh provider race before giving up to the caller's
        // normal-download fallback.
        var lastRoundError: Exception? = null
        var failedRounds = 0
        while (dev.vexa.vpn.domain.model.RouteFailover.dohShouldRetry(failedRounds)) {
            try {
                return getOnce(url, openSink, maxBytes, onProgress)
            } catch (e: Exception) {
                lastRoundError = e
                failedRounds++
                resolved.clear()
                if (dev.vexa.vpn.domain.model.RouteFailover.dohShouldRetry(failedRounds)) {
                    Thread.sleep(
                        dev.vexa.vpn.domain.model.RouteFailover.dohBackoffMs(failedRounds),
                    )
                }
            }
        }
        throw IOException(
            "pinned download failed after $failedRounds rounds " +
                "(${lastRoundError?.message ?: "unknown error"})",
        )
    }

    private fun getOnce(
        url: String,
        openSink: () -> OutputStream,
        maxBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Result {
        var current = url
        var providerName = ""
        repeat(MAX_REDIRECTS + 1) {
            val uri = URI(current)
            check(uri.scheme == "https") { "core download left https" }
            val host = uri.host ?: throw IOException("download URL has no host")
            check(DohDownloadLogic.isAllowedDownloadHost(host)) {
                "core download host $host is not a GitHub host"
            }
            val (provider, ips) = resolve(host)
            providerName = provider.name
            val path = buildString {
                append(uri.rawPath.ifBlank { "/" })
                uri.rawQuery?.let { append('?').append(it) }
            }
            var lastError: Exception? = null
            for (ip in ips) {
                try {
                    val response = pinnedGet(host, ip, path, readTimeoutMs = 60_000)
                    response.use { resp ->
                        when {
                            resp.status in 300..399 -> {
                                val location = resp.headers["location"]
                                    ?: throw IOException("redirect without Location")
                                current = URI(current).resolve(location).toString()
                                return@repeat
                            }
                            resp.status in 200..299 -> {
                                val total = resp.headers["content-length"]
                                    ?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
                                check(total <= maxBytes) { "core download is too large" }
                                var downloaded = 0L
                                val buffer = ByteArray(64 * 1024)
                                // Fresh sink per attempt: a body that
                                // broke halfway on the previous
                                // address must not prefix this one.
                                openSink().use { sink ->
                                    while (true) {
                                        val read = resp.body.read(buffer)
                                        if (read < 0) break
                                        downloaded += read
                                        check(downloaded <= maxBytes) {
                                            "core download is too large"
                                        }
                                        sink.write(buffer, 0, read)
                                        onProgress(downloaded, total)
                                    }
                                    sink.flush()
                                }
                                check(total <= 0 || downloaded == total) {
                                    "pinned download incomplete: " +
                                        "$downloaded of $total bytes"
                                }
                                return Result(resp.status, providerName, total)
                            }
                            else -> throw IOException(
                                "HTTP ${resp.status} downloading from $host",
                            )
                        }
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw IOException(
                "pinned download from $host failed on every address " +
                    "(${lastError?.message ?: "unknown error"})",
            )
        }
        throw IOException("too many redirects downloading cores")
    }

    /**
     * Setup-page test: resolve [host] over DoH (providers in
     * last-good-first order, forged answers rejected) and return
     * the name of the provider that answered. Throws with the
     * per-provider reasons when none could.
     */
    fun testResolve(host: String = "github.com"): String = resolve(host).first.name

    /**
     * Resolve [host] by racing every provider/bootstrap attempt in
     * parallel; the first sane answer wins. Sequential attempts
     * meant a line that resets known DoH endpoints burned the
     * whole budget provider by provider.
     */
    private fun resolve(host: String): Pair<dev.vexa.vpn.platform.DohLogic.Provider, List<String>> {
        resolved[host]?.let { return it }
        val attempts = DohDownloadLogic.orderProviders(lastGoodProvider)
            .flatMap { provider -> provider.bootstrapIps.map { provider to it } }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            minOf(attempts.size, 32),
        )
        try {
            val completion =
                java.util.concurrent.ExecutorCompletionService<Attempt>(pool)
            for ((provider, bootstrap) in attempts) {
                completion.submit(java.util.concurrent.Callable {
                    try {
                        val json = ByteArrayOutputStream()
                        pinnedGet(
                            provider.host,
                            bootstrap,
                            DohDownloadLogic.dohQueryPath(provider, host),
                            readTimeoutMs = 5_000,
                            accept = "application/dns-json",
                            connectTimeoutMs = 4_000,
                            sniLess = provider.sniLessIpLiteral,
                        ).use { resp ->
                            check(resp.status in 200..299) { "DoH HTTP ${resp.status}" }
                            val buffer = ByteArray(8 * 1024)
                            while (true) {
                                val read = resp.body.read(buffer)
                                if (read < 0) break
                                json.write(buffer, 0, read)
                                check(json.size() <= 64 * 1024) { "DoH answer too large" }
                            }
                        }
                        val ips = DohDownloadLogic.parseDohAnswers(
                            json.toByteArray().toString(Charsets.UTF_8),
                        )
                        if (ips.isNotEmpty()) Attempt(provider, ips, null)
                        else Attempt(provider, null, "${provider.name}: no usable answer")
                    } catch (e: Exception) {
                        Attempt(provider, null, "${provider.name}: ${e.message}")
                    }
                })
            }
            val errors = ArrayList<String>()
            val deadline = System.nanoTime() +
                java.util.concurrent.TimeUnit.SECONDS.toNanos(15)
            repeat(attempts.size) {
                val leftMs = java.util.concurrent.TimeUnit.NANOSECONDS
                    .toMillis(deadline - System.nanoTime())
                if (leftMs <= 0) return@repeat
                val future = completion.poll(
                    leftMs, java.util.concurrent.TimeUnit.MILLISECONDS,
                ) ?: return@repeat
                val attempt = future.get()
                if (attempt.ips != null) {
                    val found = attempt.provider to attempt.ips
                    resolved[host] = found
                    return found
                }
                attempt.error?.let { errors += it }
            }
            throw IOException(
                dev.vexa.vpn.platform.DohLogic.summarizeFailure(host, errors),
            )
        } finally {
            pool.shutdownNow()
        }
    }

    private class Attempt(
        val provider: dev.vexa.vpn.platform.DohLogic.Provider,
        val ips: List<String>?,
        val error: String?,
    )

    private class Response(
        val status: Int,
        val headers: Map<String, String>,
        val body: InputStream,
        private val socket: Socket,
    ) : AutoCloseable {
        override fun close() {
            runCatching { body.close() }
            runCatching { socket.close() }
        }
    }

    /** One HTTPS GET to [ip] with SNI + hostname verification for [host]. */
    private fun pinnedGet(
        host: String,
        ip: String,
        path: String,
        readTimeoutMs: Int,
        accept: String = "*/*",
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        sniLess: Boolean = false,
    ): Response {
        val raw = Socket()
        raw.connect(InetSocketAddress(ip, 443), connectTimeoutMs)
        raw.soTimeout = readTimeoutMs
        // SNI-less IP-literal mode (DoH providers whose cert
        // carries the IP): no server name on the wire, Host is
        // the IP, certificate verified against its IP SAN.
        val verifyName = if (sniLess) ip else host
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val tls = factory.createSocket(raw, verifyName, 443, true) as SSLSocket
        tls.sslParameters = tls.sslParameters.apply {
            serverNames = if (sniLess) emptyList() else listOf(SNIHostName(host))
            endpointIdentificationAlgorithm = "HTTPS"
        }
        tls.startHandshake()
        // SPKI pin consumer for the raw path (inactive until
        // verified pins ship in SpkiPins; NSC cannot see raw
        // sockets). Keyed by the logical host, so SNI-less DoH
        // providers (cloudflare-dns.com / dns.google) are covered.
        dev.vexa.vpn.data.net.SpkiPinCheck.check(host, tls)
        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(verifyName).append("\r\n")
            append("User-Agent: Vexa\r\n")
            append("Accept: ").append(accept).append("\r\n")
            append("Accept-Encoding: identity\r\n")
            append("Connection: close\r\n\r\n")
        }
        tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
        tls.outputStream.flush()

        val input = BufferedInputStream(tls.inputStream)
        val headerBytes = readHeaders(input)
        val headerText = headerBytes.toString(Charsets.US_ASCII)
        val lines = headerText.split("\r\n")
        val status = lines.firstOrNull()
            ?.split(' ')?.getOrNull(1)?.toIntOrNull()
            ?: throw IOException("bad HTTP response from $host")
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
            }
        }
        val body: InputStream = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
                ChunkedInputStream(input)
            else -> {
                val length = headers["content-length"]?.toLongOrNull()
                if (length != null) LimitedInputStream(input, length) else input
            }
        }
        return Response(status, headers, body, tls)
    }

    private fun readHeaders(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        var matched = 0
        val end = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(),
            '\r'.code.toByte(), '\n'.code.toByte())
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("connection closed before HTTP headers")
            out.write(b)
            check(out.size() <= 64 * 1024) { "HTTP headers too large" }
            matched = if (b.toByte() == end[matched]) matched + 1 else 0
            if (matched == end.size) break
        }
        return out.toByteArray()
    }

    private class LimitedInputStream(
        private val inner: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = inner.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0) return -1
            val read = inner.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (read > 0) remaining -= read
            return read
        }
    }

    private class ChunkedInputStream(private val inner: InputStream) : InputStream() {
        private var chunkRemaining = 0L
        private var done = false

        private fun nextChunk(): Boolean {
            if (done) return false
            val line = readLine()
            val size = line.substringBefore(';').trim().toLongOrNull(16)
                ?: throw IOException("bad chunk size: $line")
            if (size == 0L) {
                // Trailer headers end with an empty line.
                while (readLine().isNotEmpty()) { /* skip */ }
                done = true
                return false
            }
            chunkRemaining = size
            return true
        }

        private fun readLine(): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = inner.read()
                if (b < 0) throw IOException("connection closed inside chunked body")
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
                check(out.size() <= 8 * 1024) { "chunk header too large" }
            }
            return out.toString(Charsets.US_ASCII)
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (chunkRemaining == 0L && !nextChunk()) return -1
            val read = inner.read(
                buffer, offset, minOf(length.toLong(), chunkRemaining).toInt(),
            )
            if (read < 0) throw IOException("connection closed inside chunk")
            chunkRemaining -= read
            if (chunkRemaining == 0L) {
                // Trailing CRLF after each chunk.
                val cr = inner.read()
                val lf = inner.read()
                check(cr == '\r'.code && lf == '\n'.code) { "bad chunk terminator" }
            }
            return read
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val MAX_REDIRECTS = 5
    }
}
