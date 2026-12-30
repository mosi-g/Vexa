package dev.vexa.vpn.scan

import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.serialization.json.Json

/**
 * Built-in DNS scanner: real DNS queries over UDP (and TCP when asked)
 * from inside the app, replacing the unpublished native dnsscan core.
 *
 * Privacy/leak rules, same as the rest of the app:
 * - It only ever queries resolvers the user chose (list, ranges,
 *   country pool or import) for the domain the user typed. Nothing is
 *   sent to any third-party service.
 * - Every socket is handed to [protectUdp]/[protectTcp] before use.
 *   On Android that is VpnService.protect(), so a scan measures the
 *   local network explicitly at the user's request instead of
 *   silently leaking through (or being answered by) the tunnel. If
 *   protection is refused the probe is not sent at all (fail-closed).
 *
 * It speaks the same event protocol the UI already consumes:
 * progress / result / warning / done JSON objects via [poll].
 */
class InternalDnsScanBackend(
    private val protectUdp: (DatagramSocket) -> Boolean = { true },
    private val protectTcp: (Socket) -> Boolean = { true },
) : ScanBackend {

    private class Run {
        val events = ConcurrentLinkedQueue<String>()
        val stopped = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        @Volatile var pool: java.util.concurrent.ExecutorService? = null
    }

    private val runs = HashMap<Long, Run>()
    private val ids = AtomicLong(1)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    override fun start(configJson: String): Long {
        val request = json.decodeFromString(ScanRequest.serializer(), configJson)
        val run = Run()
        val id = ids.getAndIncrement()
        synchronized(runs) { runs[id] = run }
        Thread({ execute(run, request) }, "vexa-dnsscan").apply { isDaemon = true }.start()
        return id
    }

    override fun poll(handle: Long, waitMs: Int): String? {
        val run = synchronized(runs) { runs[handle] } ?: return null
        val deadline = System.currentTimeMillis() + waitMs
        while (run.events.isEmpty() && !run.finished.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        if (run.events.isEmpty()) return if (run.finished.get()) null else "[]"
        val batch = ArrayList<String>()
        while (true) {
            val e = run.events.poll() ?: break
            batch += e
            if (batch.size >= 4000) break
        }
        return batch.joinToString(prefix = "[", postfix = "]", separator = ",")
    }

    override fun stop(handle: Long) {
        val run = synchronized(runs) { runs[handle] } ?: return
        run.stopped.set(true)
        run.pool?.shutdownNow()
    }

    override fun free(handle: Long) {
        val run = synchronized(runs) { runs.remove(handle) } ?: return
        run.stopped.set(true)
        run.pool?.shutdownNow()
    }

    override fun countryGroups(geoipPath: String, codes: String): String? = null

    private fun emit(run: Run, event: String) {
        run.events += event
    }

    private fun resultEvent(r: ResolverResult): String =
        "{\"t\":\"result\"," + json.encodeToString(ResolverResult.serializer(), r).drop(1)

    private fun progressEvent(p: ScanProgress): String =
        "{\"t\":\"progress\"," + json.encodeToString(ScanProgress.serializer(), p).drop(1)

    private fun execute(run: Run, request: ScanRequest) {
        val started = System.currentTimeMillis()
        try {
            val targets = resolveTargets(run, request)
            if (targets.isEmpty()) {
                emit(run, """{"t":"done","reason":"error","error":"no targets"}""")
                return
            }
            val planned = targets.size.toLong()
            val done = AtomicLong(0)
            val found = AtomicLong(0)
            val timeouts = AtomicLong(0)
            val hijackedCount = AtomicLong(0)
            val concurrency = DnsWire.concurrencyForRate(request.rate)
            val pool = Executors.newFixedThreadPool(concurrency)
            run.pool = pool
            val gate = Semaphore(concurrency)
            val progressThread = Thread({
                while (!run.finished.get() && !run.stopped.get()) {
                    Thread.sleep(400)
                    val d = done.get()
                    val elapsed = System.currentTimeMillis() - started
                    val eta = if (d > 0) elapsed * (planned - d) / d else 0
                    emit(
                        run,
                        progressEvent(
                            ScanProgress(
                                planned = planned,
                                walked = d,
                                sent = d,
                                done = d,
                                recv = found.get(),
                                found = found.get(),
                                timeouts = timeouts.get(),
                                hijacked = hijackedCount.get(),
                                elapsedMs = elapsed,
                                etaMs = eta,
                                sweepDone = d >= planned,
                            ),
                        ),
                    )
                }
            }, "vexa-dnsscan-progress").apply { isDaemon = true }
            progressThread.start()

            for (target in targets) {
                if (run.stopped.get()) break
                if (request.stopAfter > 0 && found.get() >= request.stopAfter) break
                gate.acquire()
                if (run.stopped.get()) {
                    gate.release()
                    break
                }
                try {
                    pool.execute {
                        var counted = false
                        try {
                            val result = probe(request, target)
                            done.incrementAndGet()
                            counted = true
                            if (result != null) {
                                if (result.alive) found.incrementAndGet()
                                if (result.hijacked) hijackedCount.incrementAndGet()
                                if (!result.alive) timeouts.incrementAndGet()
                                emit(run, resultEvent(result))
                            } else {
                                timeouts.incrementAndGet()
                            }
                        } catch (e: Throwable) {
                            // A probe must never take the app down:
                            // socket errors (network unreachable,
                            // port unreachable, protect refused...)
                            // are a dead resolver, not a crash. An
                            // uncaught throw here reaches Android's
                            // default handler and kills the process.
                            if (!counted) done.incrementAndGet()
                            timeouts.incrementAndGet()
                        } finally {
                            gate.release()
                        }
                    }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    // Stopped while submitting: pool is shut down.
                    gate.release()
                    break
                }
            }
            pool.shutdown()
            pool.awaitTermination(10, TimeUnit.MINUTES)
            val reason = when {
                run.stopped.get() -> "stopped"
                request.stopAfter > 0 && found.get() >= request.stopAfter -> "enough"
                else -> "complete"
            }
            emit(
                run,
                "{\"t\":\"done\",\"reason\":\"$reason\",\"progress\":" +
                    json.encodeToString(
                        ScanProgress.serializer(),
                        ScanProgress(
                            planned = planned,
                            walked = done.get(),
                            sent = done.get(),
                            done = done.get(),
                            recv = found.get(),
                            found = found.get(),
                            timeouts = timeouts.get(),
                            hijacked = hijackedCount.get(),
                            elapsedMs = System.currentTimeMillis() - started,
                            sweepDone = true,
                        ),
                    ) + "}",
            )
        } catch (e: Throwable) {
            emit(run, """{"t":"done","reason":"error","error":"${(e.message ?: e.toString()).replace("\"", "'")}"}""")
        } finally {
            run.finished.set(true)
        }
    }

    private fun resolveTargets(run: Run, request: ScanRequest): List<String> {
        var lines = request.targets
        if (lines.isEmpty() && request.countries.isNotEmpty() && request.geoipPath.isNotBlank()) {
            val data = runCatching { File(request.geoipPath).readBytes() }.getOrNull()
            if (data == null) {
                emit(run, """{"t":"warning","msg":"geoip file unreadable"}""")
                return emptyList()
            }
            lines = request.countries.flatMap { DnsWire.geoipCidrs(data, it) }
        }
        var targets = DnsWire.expandTargets(
            lines = lines,
            limit = request.limit,
            seed = if (request.seed != 0L) request.seed else 1L,
            smartOrder = request.order == "smart",
        )
        if (request.excludeSpecial) {
            targets = targets.filter { t ->
                val ip = DnsWire.parseIpv4(t.substringBefore(':'))
                ip == null || !DnsWire.isSpecialIpv4(ip)
            }
        }
        if (request.skip > 0) targets = targets.drop(request.skip.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return targets
    }

    private data class Answer(val response: DnsWire.Response, val rttMs: Int, val fromIp: String)

    private fun probe(request: ScanRequest, target: String): ResolverResult? {
        val (host, port) = splitEndpoint(target, request.port)
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
        val timeout = request.timeoutMs.coerceIn(300, 20_000)
        val transport = request.transport.lowercase()
        val samples = ArrayList<Int>()
        var first: Answer? = null
        var sent = 0
        val wanted = request.latencySamples.coerceIn(1, 5)
        if (transport != "tcp") {
            repeat(wanted) {
                if (first != null && samples.size >= 2 && wanted > 2) {
                    // Two good samples are enough for rtt/jitter; the
                    // native engine took five, we stay lighter.
                    if (samples.size >= 3) return@repeat
                }
                sent++
                val a = udpQuery(address, port, request.domain, DnsWire.TYPE_A, timeout, edns = false)
                if (a != null) {
                    if (first == null) first = a
                    samples += a.rttMs
                }
            }
        }
        var tcpOk: Boolean? = null
        var tcpRtt: Int? = null
        if (transport == "tcp" || transport == "both" || (request.checkTcp && first != null)) {
            val a = tcpQuery(address, port, request.domain, DnsWire.TYPE_A, timeout)
            tcpOk = a != null && a.response.ok
            tcpRtt = a?.rttMs
            if (first == null && a != null) {
                first = a
                samples += a.rttMs
                sent++
            }
        }
        val answer = first ?: return ResolverResult(ip = host, port = port, alive = false, via = transport)
        val resp = answer.response
        val alive = resp.ok || resp.rcode == 3
        if (!alive) {
            return ResolverResult(ip = host, port = port, alive = false, via = transport, rtt = answer.rttMs)
        }

        // Fake-answer detection: a name that cannot exist must come
        // back NXDOMAIN. Answers for it mean interception/injection.
        var nxOk: Boolean? = null
        var hijacked = false
        var injected: Boolean? = null
        if (request.detectIntercept || request.checkNx) {
            val nonce = Random.nextInt(0x100000, 0xFFFFFF).toString(16)
            val nx = udpQuery(address, port, "vexa-$nonce.invalid", DnsWire.TYPE_A, timeout, edns = false)
            if (nx != null) {
                nxOk = nx.response.nxDomain
                if (!nx.response.nxDomain && nx.response.answerCount > 0) {
                    hijacked = true
                    injected = true
                }
            }
        }
        if (answer.fromIp != address.hostAddress) injected = true

        var censored: Boolean? = null
        if (request.blockedDomains.isNotEmpty()) {
            censored = false
            for (blocked in request.blockedDomains.take(4)) {
                val b = udpQuery(address, port, blocked, DnsWire.TYPE_A, timeout, edns = false)
                if (b != null && (b.response.nxDomain || b.response.rcode == 5)) censored = true
            }
        }

        var edns: Boolean? = null
        var maxReply = resp.size
        if (request.checkEdns) {
            val e = udpQuery(address, port, request.domain, DnsWire.TYPE_A, timeout, edns = true)
            if (e != null) {
                edns = e.response.hasOpt
                maxReply = maxOf(maxReply, e.response.size)
            }
        }

        val typesOk = ArrayList<String>()
        val typesBad = ArrayList<String>()
        for (type in request.recordTypes.map { it.uppercase() }.distinct().take(4)) {
            if (type == "A") {
                if (resp.ok) typesOk += type else typesBad += type
                continue
            }
            val q = udpQuery(address, port, request.domain, DnsWire.typeOf(type), timeout, edns = false)
            if (q != null && q.response.ok) typesOk += type else typesBad += type
        }

        var tunnelOk: Boolean? = null
        var tunnelRcode: Int? = null
        if (request.tunnelDomain.isNotBlank()) {
            val q = udpQuery(
                address, port, request.tunnelDomain,
                DnsWire.typeOf(request.recordTypes.firstOrNull() ?: "TXT"), timeout, edns = true,
            )
            tunnelOk = q != null && q.response.ok
            tunnelRcode = q?.response?.rcode
            if (q != null) maxReply = maxOf(maxReply, q.response.size)
        }

        val sorted = samples.sorted()
        val rtt = if (sorted.isEmpty()) answer.rttMs else sorted[sorted.size / 2]
        val loss = if (sent > 0) 1f - samples.size.toFloat() / sent else 0f
        val jitter = if (sorted.size > 1) sorted.last() - sorted.first() else 0
        return ResolverResult(
            ip = host,
            port = port,
            score = DnsWire.score(alive, hijacked, rtt, loss, nxOk, censored, tcpOk, tunnelOk),
            alive = alive,
            rtt = rtt,
            rttMin = sorted.firstOrNull() ?: rtt,
            rttP90 = sorted.lastOrNull() ?: rtt,
            jitter = jitter,
            loss = loss,
            hijacked = hijacked,
            via = if (transport == "tcp") "tcp" else "udp",
            answeredBy = answer.fromIp,
            injected = injected,
            tunnel = tunnelOk,
            tunnelRcode = tunnelRcode,
            typesOk = typesOk,
            typesBad = typesBad,
            edns = edns,
            maxReply = maxReply,
            truncates = resp.truncated,
            nxOk = nxOk,
            censored = censored,
            tcp = tcpOk,
            tcpRtt = tcpRtt,
        )
    }

    private fun splitEndpoint(target: String, defaultPort: Int): Pair<String, Int> {
        val t = target.trim().removePrefix("[").removeSuffix("]")
        val colon = t.lastIndexOf(':')
        if (colon > 0 && t.count { it == ':' } == 1) {
            val p = t.substring(colon + 1).toIntOrNull()
            if (p != null && p in 1..65535) return t.substring(0, colon) to p
        }
        return t to defaultPort
    }

    private fun udpQuery(
        address: InetAddress,
        port: Int,
        domain: String,
        qtype: Int,
        timeoutMs: Int,
        edns: Boolean,
    ): Answer? {
        val id = Random.nextInt(0, 65536)
        val query = runCatching { DnsWire.buildQuery(id, domain, qtype, edns) }.getOrNull() ?: return null
        return runCatching {
        DatagramSocket().use { socket ->
            // Fail-closed: if the platform refuses to protect the
            // socket (VPN up but protect failed), do not send.
            if (!protectUdp(socket)) return null
            socket.soTimeout = timeoutMs
            val started = System.nanoTime()
            socket.send(DatagramPacket(query, query.size, address, port))
            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    return null
                }
                val parsed = DnsWire.parseResponse(buf, packet.length) ?: continue
                if (parsed.id != id) continue
                val rtt = ((System.nanoTime() - started) / 1_000_000).toInt().coerceAtLeast(1)
                return@use Answer(parsed, rtt, packet.address?.hostAddress ?: "")
            }
            null
        }
        }.getOrNull()
    }

    private fun tcpQuery(
        address: InetAddress,
        port: Int,
        domain: String,
        qtype: Int,
        timeoutMs: Int,
    ): Answer? {
        val id = Random.nextInt(0, 65536)
        val query = runCatching { DnsWire.buildQuery(id, domain, qtype, edns = false) }.getOrNull() ?: return null
        return runCatching {
        Socket().use { socket ->
            if (!protectTcp(socket)) return null
            val started = System.nanoTime()
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            socket.soTimeout = timeoutMs
            val out = socket.getOutputStream()
            out.write((query.size ushr 8) and 0xFF)
            out.write(query.size and 0xFF)
            out.write(query)
            out.flush()
            val input = socket.getInputStream()
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) return null
            val len = (hi shl 8) or lo
            if (len !in 12..65535) return null
            val buf = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(buf, read, len - read)
                if (n < 0) return null
                read += n
            }
            val parsed = DnsWire.parseResponse(buf, len) ?: return@use null
            if (parsed.id != id) return@use null
            val rtt = ((System.nanoTime() - started) / 1_000_000).toInt().coerceAtLeast(1)
            Answer(parsed, rtt, address.hostAddress)
        }
        }.getOrNull()
    }
}
