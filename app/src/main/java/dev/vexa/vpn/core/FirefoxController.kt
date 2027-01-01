package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.R
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.domain.config.FirefoxApi
import dev.vexa.vpn.domain.config.FirefoxProfile
import dev.vexa.vpn.domain.config.FirefoxStoredAuth
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Firefox VPN engine front: a loopback SOCKS5 bridge (like the SSH
 * controller's in-process bridge, no child process). Each accepted
 * stream becomes TLS to the chosen Fastly edge (SNI and hostname
 * verification against the shared p.m1.fastly-masque.net name the
 * edge certificate covers) plus HTTP CONNECT with the Guardian
 * ProxyPass. Xray in front (bridgeEngine) owns TUN/DNS/routing.
 *
 * Mozilla limits destination TCP ports to 80/443/8080/8443 and has
 * no UDP; anything else is refused immediately at the SOCKS layer
 * so retry storms never build a TLS handshake. The ProxyPass is
 * short-lived: it is renewed proactively in-session and once more
 * on an auth refusal, with the rotated auth handed back through
 * [onAuthUpdated] for re-sealing. The pass itself is never logged
 * or persisted.
 *
 * Certificate chain: system trust first; some phones lack the
 * GlobalSign Root E46 ECC root Fastly chains to, so the official
 * root (fingerprint verified when bundled) is the fallback anchor.
 * Hostname verification always runs. No trust-all anywhere.
 */
class FirefoxController(
    context: Context,
    private val profile: FirefoxProfile,
    initialAuth: FirefoxStoredAuth,
    private val protect: (Socket) -> Boolean,
    private val onAuthUpdated: (FirefoxStoredAuth) -> Unit,
    // A ProxyPass fetched by the caller (ping batch: one pass for
    // every edge instead of one Guardian call per server). When set,
    // start() skips the initial fetch; renewal still runs.
    private val sharedPass: String? = null,
    // Upstream carrier SOCKS port when this bridge is a chain
    // inner (Firefox section over Aether): the edge dial and the
    // ProxyPass renewal both travel through the carrier, never
    // direct. Null = Firefox running alone, dialing direct.
    private val upstreamSocksPort: Int? = null,
    // Internal socket token this bridge demands from its dialer
    // (the Xray front, or a ping probe). Always required: this
    // loopback listener is an internal hop, never no-auth.
    private val localAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials,
    // Token to present to an authenticated carrier (cross-chain
    // Xray/SSH/Firefox/Tor outer). Null when the carrier core
    // cannot authenticate its listener (Aether/Lantern/Geph/...).
    private val upstreamAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
) {
    private val appContext = context.applicationContext
    private val api = FirefoxApi()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "firefox-bridge").apply { isDaemon = true }
    }
    private val slots = Semaphore(MAX_STREAMS)
    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile
    private var auth: FirefoxStoredAuth = initialAuth

    @Volatile
    private var proxyPass: String = ""

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var running = false

    val isRunning: Boolean get() = running

    @Volatile
    var failureText: String = ""
        private set

    private var renewalJob: Job? = null

    /**
     * Fetch a fresh ProxyPass, then listen on loopback [socksPort].
     * Suspends on Guardian; call from IO.
     */
    suspend fun start(socksPort: Int): Boolean {
        return try {
            if (sharedPass != null) proxyPass = sharedPass else renewPass()
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", socksPort))
            server = socket
            running = true
            pool.execute { acceptLoop(socket) }
            renewalJob = scope.launch {
                while (isActive) {
                    delay(RENEW_INTERVAL_MS)
                    runCatching { renewPass() }
                        .onFailure { Log.i(TAG, "pass renewal failed: ${it.message}") }
                }
            }
            Log.i(TAG, "bridge up on 127.0.0.1:$socksPort via ${profile.hostname}:${profile.port}")
            true
        } catch (e: Exception) {
            failureText = e.message ?: e.javaClass.simpleName
            Log.i(TAG, "cannot start: $failureText")
            stop()
            false
        }
    }

    private suspend fun renewPass() {
        val (updated, pass) = api.passFor(auth, upstreamSocksPort)
        auth = updated
        proxyPass = pass
        onAuthUpdated(updated)
    }

    /** Traffic proof, like the other engine fronts. */
    fun awaitReady(socksPort: Int): Boolean =
        running && TunnelReadiness.verify(socksPort, credentials = localAuth)

    fun failureMessage(): String =
        if (failureText.isNotBlank()) "Firefox stopped: ${failureText.take(200)}"
        else "Firefox stopped"

    fun stop() {
        running = false
        renewalJob?.cancel()
        renewalJob = null
        runCatching { server?.close() }
        server = null
        openSockets.forEach { runCatching { it.close() } }
        openSockets.clear()
        pool.shutdownNow()
        scope.cancel()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                if (running) Log.i(TAG, "accept failed: ${e.message}")
                break
            }
            if (!slots.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            openSockets += client
            pool.execute {
                try {
                    handle(client)
                } catch (e: Exception) {
                    Log.i(TAG, "stream failed: ${e.message}")
                } finally {
                    openSockets -= client
                    runCatching { client.close() }
                    slots.release()
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = HANDSHAKE_TIMEOUT_MS
        val input = BufferedInputStream(client.inputStream)
        val output = client.outputStream
        val target = readSocksRequest(input, output) ?: return
        val (host, port) = target
        if (port !in ALLOWED_PORTS) {
            // Mozilla refuses these at the edge; refuse fast here so
            // apps retrying push/email/game ports cost no handshake.
            socksReply(output, 0x02)
            return
        }
        var edge = connectEdge(host, port, proxyPass)
        if (edge == null) {
            // Stale pass is the common cause: renew once, retry once.
            val renewed = runCatching {
                kotlinx.coroutines.runBlocking { renewPass() }
            }.isSuccess
            if (renewed) edge = connectEdge(host, port, proxyPass)
        }
        if (edge == null) {
            socksReply(output, 0x05)
            return
        }
        openSockets += edge
        try {
            socksReply(output, 0x00)
            client.soTimeout = 0
            edge.soTimeout = 0
            pumpBothWays(client, input, output, edge)
        } finally {
            openSockets -= edge
            runCatching { edge.close() }
        }
    }

    /** Authenticated SOCKS5 CONNECT; returns (host, port) or null. */
    private fun readSocksRequest(input: InputStream, output: OutputStream): Pair<String, Int>? {
        if (!Socks5ServerAuth.authenticate(input, output, localAuth)) return null
        val header = ByteArray(4)
        if (!readFully(input, header)) return null
        if (header[0].toInt() != 5 || header[1].toInt() != 1) {
            socksReply(output, 0x07)
            return null
        }
        val host = when (header[3].toInt()) {
            1 -> {
                val addr = ByteArray(4)
                if (!readFully(input, addr)) return null
                InetAddress.getByAddress(addr).hostAddress ?: return null
            }
            3 -> {
                val len = input.read()
                if (len <= 0) return null
                val name = ByteArray(len)
                if (!readFully(input, name)) return null
                String(name, Charsets.UTF_8)
            }
            4 -> {
                val addr = ByteArray(16)
                if (!readFully(input, addr)) return null
                InetAddress.getByAddress(addr).hostAddress ?: return null
            }
            else -> {
                socksReply(output, 0x08)
                return null
            }
        }
        val portBytes = ByteArray(2)
        if (!readFully(input, portBytes)) return null
        val port = ((portBytes[0].toInt() and 0xff) shl 8) or (portBytes[1].toInt() and 0xff)
        return host to port
    }

    private fun socksReply(output: OutputStream, code: Int) {
        runCatching {
            output.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
            output.flush()
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    // DoH-pinned edge addresses, cached so a stream storm does not
    // become a DoH storm. A failed lookup is cached briefly too.
    @Volatile
    private var pinnedEdge: Pair<Long, List<InetAddress>>? = null

    /**
     * Edge addresses with the hostname resolved over DNS-over-HTTPS
     * first (system DNS answers are forgeable on a filtered line,
     * which would send the TLS handshake to a block page). System
     * DNS is the fallback only when DoH yields nothing. TLS SNI
     * and hostname verification are unchanged either way, so a
     * forged address still cannot pass as the edge.
     */
    private fun edgeAddresses(): List<InetAddress> {
        val now = System.currentTimeMillis()
        pinnedEdge?.let { (at, addresses) ->
            val ttl = if (addresses.isEmpty()) EDGE_PIN_FAIL_TTL_MS else EDGE_PIN_TTL_MS
            if (now - at < ttl) return addresses.ifEmpty { systemEdgeAddresses() }
        }
        val pinned = runCatching {
            kotlinx.coroutines.runBlocking {
                dev.vexa.vpn.domain.config.DnsGuard.lookup(profile.hostname)
            }
        }.getOrNull()?.let { ip ->
            runCatching { listOf(InetAddress.getByName(ip)) }.getOrNull()
        }.orEmpty()
        pinnedEdge = now to pinned
        if (pinned.isNotEmpty()) {
            Log.i(TAG, "edge ${profile.hostname} pinned by DoH to ${pinned.first().hostAddress}")
            return pinned
        }
        Log.i(TAG, "DoH gave no edge address for ${profile.hostname}; system DNS fallback")
        return systemEdgeAddresses()
    }

    private fun systemEdgeAddresses(): List<InetAddress> = runCatching {
        InetAddress.getAllByName(profile.hostname).toList()
            .sortedBy { it is Inet6Address }
    }.getOrDefault(emptyList())

    /**
     * TLS to the edge + CONNECT [host]:[port] with [pass]. Tries
     * every resolved edge address, IPv4 first (device-proven order).
     * Returns the open tunnel socket, or null on any refusal.
     */
    private fun connectEdge(host: String, port: Int, pass: String): SSLSocket? {
        val edgeName = if (profile.hostname.endsWith(".fastly-masque.net")) {
            EDGE_NAME
        } else {
            profile.hostname
        }
        // Chained inside a carrier (over Aether): one dial, through
        // the carrier's SOCKS front by hostname -- the carrier
        // resolves the edge, so no local (forgeable) DNS and no
        // direct socket ever happens. Alone: the DoH-pinned
        // addresses, IPv4 first, as before.
        val upstream = upstreamSocksPort
        val dials: List<() -> Socket> = if (upstream != null) {
            listOf { socksDial(profile.hostname, profile.port, upstream) }
        } else {
            edgeAddresses().map { address ->
                {
                    val plain = Socket()
                    protect(plain)
                    plain.connect(
                        InetSocketAddress(address, profile.port), CONNECT_TIMEOUT_MS,
                    )
                    plain
                }
            }
        }
        for (dial in dials) {
            var edge: SSLSocket? = null
            try {
                val plain = dial()
                val tls = sslContext().socketFactory
                    .createSocket(plain, edgeName, profile.port, true) as SSLSocket
                edge = tls
                tls.soTimeout = HANDSHAKE_TIMEOUT_MS
                tls.sslParameters = SSLParameters().apply {
                    serverNames = listOf(SNIHostName(edgeName))
                    applicationProtocols = arrayOf("http/1.1")
                    // Verified manually against edgeName below; the
                    // peer is the per-city edge the cert does not name.
                    endpointIdentificationAlgorithm = null
                }
                tls.startHandshake()
                val verified = HttpsURLConnection.getDefaultHostnameVerifier()
                    .verify(edgeName, tls.session)
                if (!verified) {
                    Log.i(TAG, "edge certificate does not match $edgeName")
                    runCatching { tls.close() }
                    continue
                }
                val authority = if (host.contains(':') && !host.startsWith("[")) {
                    "[$host]:$port"
                } else {
                    "$host:$port"
                }
                val request = "CONNECT $authority HTTP/1.1\r\n" +
                    "Host: $authority\r\n" +
                    "Proxy-Authorization: Bearer $pass\r\n" +
                    "User-Agent: $USER_AGENT\r\n\r\n"
                tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()
                val status = readConnectStatus(tls.inputStream)
                if (status in 200..299) return tls
                Log.i(TAG, "CONNECT $authority -> HTTP $status")
                runCatching { tls.close() }
                // Auth refusal: let the caller renew and retry.
                if (status == 401 || status == 407) return null
            } catch (e: Exception) {
                Log.i(TAG, "edge ${profile.hostname} failed: ${e.message}")
                runCatching { edge?.close() }
            }
        }
        return null
    }

    /**
     * SOCKS5 CONNECT through the upstream carrier to [host]:[port]
     * (domain form: the carrier resolves it), presenting
     * [upstreamAuth] when the carrier demands it. Throws on any
     * refusal; the caller treats that as a failed edge dial and
     * never retries direct.
     */
    private fun socksDial(host: String, port: Int, socksPort: Int): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), CONNECT_TIMEOUT_MS)
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val out = socket.outputStream
            val input = socket.inputStream
            val auth = upstreamAuth
            out.write(if (auth != null) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
            out.flush()
            val greeting = ByteArray(2)
            if (!readFully(input, greeting) || greeting[0].toInt() != 5) {
                throw java.io.IOException("carrier SOCKS greeting refused")
            }
            when (greeting[1].toInt() and 0xFF) {
                0 -> Unit
                2 -> {
                    val creds = auth
                        ?: throw java.io.IOException("carrier SOCKS wants a token")
                    val user = creds.user.toByteArray(Charsets.UTF_8)
                    val pass = creds.pass.toByteArray(Charsets.UTF_8)
                    out.write(
                        byteArrayOf(1, user.size.toByte()) + user +
                            byteArrayOf(pass.size.toByte()) + pass,
                    )
                    out.flush()
                    val reply = ByteArray(2)
                    if (!readFully(input, reply) || reply[1].toInt() != 0) {
                        throw java.io.IOException("carrier SOCKS token refused")
                    }
                }
                else -> throw java.io.IOException("carrier SOCKS greeting refused")
            }
            val hostBytes = host.toByteArray(Charsets.UTF_8)
            require(hostBytes.size in 1..255) { "edge hostname too long" }
            out.write(
                byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()) + hostBytes +
                    byteArrayOf((port ushr 8).toByte(), port.toByte()),
            )
            out.flush()
            val head = ByteArray(4)
            if (!readFully(input, head) || head[0].toInt() != 5 || head[1].toInt() != 0) {
                throw java.io.IOException("carrier SOCKS CONNECT refused")
            }
            val boundLength = when (head[3].toInt()) {
                1 -> 4
                3 -> input.read().takeIf { it >= 0 }
                    ?: throw java.io.IOException("carrier SOCKS reply truncated")
                4 -> 16
                else -> throw java.io.IOException("carrier SOCKS reply shape")
            }
            val bound = ByteArray(boundLength + 2)
            if (!readFully(input, bound)) {
                throw java.io.IOException("carrier SOCKS reply truncated")
            }
            socket.soTimeout = 0
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    /** Status line + headers, read byte-wise so no tunnel byte is buffered away. */
    private fun readConnectStatus(input: InputStream): Int {
        val head = StringBuilder()
        var matched = 0
        val terminator = "\r\n\r\n"
        while (head.length < MAX_HEAD_BYTES) {
            val byte = input.read()
            if (byte < 0) break
            val char = byte.toChar()
            head.append(char)
            matched = if (char == terminator[matched]) matched + 1 else 0
            if (matched == terminator.length) break
        }
        return head.lineSequence().firstOrNull()
            ?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: -1
    }

    private fun pumpBothWays(
        client: Socket,
        clientInput: InputStream,
        clientOutput: OutputStream,
        edge: SSLSocket,
    ) {
        val upstream = Thread {
            runCatching {
                copy(clientInput, edge.outputStream)
                runCatching { edge.shutdownOutput() }
            }
        }.apply { isDaemon = true; start() }
        runCatching {
            copy(edge.inputStream, clientOutput)
            runCatching { client.shutdownOutput() }
        }
        runCatching { upstream.join(JOIN_TIMEOUT_MS) }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            output.flush()
        }
    }

    @Volatile
    private var cachedContext: SSLContext? = null

    private fun sslContext(): SSLContext {
        cachedContext?.let { return it }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        val system = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val bundled = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
                system.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                try {
                    system.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    // Phone lacks GlobalSign Root E46; verify against
                    // the bundled official root instead.
                    val factory = CertificateFactory.getInstance("X.509")
                    val root = appContext.resources
                        .openRawResource(R.raw.globalsign_root_e46)
                        .use { factory.generateCertificate(it) }
                    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                        load(null, null)
                        setCertificateEntry("globalsign-root-e46", root)
                    }
                    val fallback = TrustManagerFactory
                        .getInstance(TrustManagerFactory.getDefaultAlgorithm())
                        .apply { init(store) }
                    fallback.trustManagers.filterIsInstance<X509TrustManager>()
                        .first().checkServerTrusted(chain, authType)
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                system.acceptedIssuers
        }
        val context = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(bundled), null)
        }
        cachedContext = context
        return context
    }

    companion object {
        private const val TAG = "Firefox"
        private const val EDGE_NAME = "p.m1.fastly-masque.net"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:158.0) " +
                "Gecko/20100101 Firefox/158.0"
        private val ALLOWED_PORTS = setOf(80, 443, 8080, 8443)
        private const val MAX_STREAMS = 128
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val HANDSHAKE_TIMEOUT_MS = 20_000
        private const val JOIN_TIMEOUT_MS = 5_000L
        private const val MAX_HEAD_BYTES = 16 * 1024
        // ProxyPass is short-lived (minutes); renew well inside it.
        private const val RENEW_INTERVAL_MS = 60_000L
        private const val EDGE_PIN_TTL_MS = 5 * 60_000L
        private const val EDGE_PIN_FAIL_TTL_MS = 60_000L
    }
}
