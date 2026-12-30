package dev.vexa.vpn.data.net

import dev.vexa.vpn.core.ProbeLimits
import dev.vexa.vpn.domain.config.AetherProfile
import dev.vexa.vpn.domain.config.LanternServers
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.platform.lanternServersJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

object PingCoordinator {
    data class Progress(val done: Int, val total: Int, val real: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _progress = MutableStateFlow<Progress?>(null)

    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private var job: Job? = null

    private var generation = 0

    fun start(
        profiles: List<VpnProfile>,
        useRealDelay: Boolean,
        concurrency: Int,
        delayUrl: String,
        chainConfig: (VpnProfile, Int?) -> String?,
        carrierFor: (VpnProfile) -> AetherProfile?,
        carrierSelected: (VpnProfile) -> Boolean = { false },
        clearPings: (List<String>) -> Unit,
        detectCountry: Boolean = false,
        onResult: (id: String, ms: Int?, countryCode: String?) -> Unit,
        flush: () -> Unit,

        onFinished: () -> Unit = {},
    ) {
        job?.cancel()
        PingService.cancelGeoLookups()
        val mine = ++generation
        _progress.value = Progress(0, profiles.size, useRealDelay)
        job = scope.launch {
            try {
                clearPings(profiles.map { it.id })
                // Lantern profiles never reach a result through
                // PingService.measureAll: it filters managed tunnels
                // out, and a Lantern profile has no Xray config to
                // real-delay through. Probe them here instead — TCP
                // to the pinned server's endpoint, radiance's own
                // measured round trip where TCP cannot speak (UDP
                // outbounds, and Auto, which has no single endpoint).
                val lantern = profiles.filter { it.isLantern }
                val rakhsh = profiles.filter { it.isRakhsh }
                // Firefox edges are managed tunnels, so measureAll
                // filters them out too; probe them here: TCP to the
                // Fastly edge in TCP mode, real delay through a
                // short-lived CONNECT bridge in real-delay mode.
                val firefox = profiles.filter { it.isFirefox }
                val rest = profiles.filterNot {
                    it.isLantern || it.isRakhsh || it.isFirefox
                }
                var lanternDone = 0
                var rakhshDone = 0
                var firefoxDone = 0
                var restDone = 0
                val progressLock = Mutex()
                fun report() {
                    if (mine == generation) {
                        _progress.value = Progress(
                            lanternDone + rakhshDone + firefoxDone + restDone, profiles.size, useRealDelay,
                        )
                    }
                }
                // One cap for the whole batch: each bucket used to
                // apply its own semaphore in parallel (Lantern 16 +
                // Firefox 16 + the rest at the user setting), so a
                // mixed list ran far more probes at
                // once than the setting suggests. Buckets keep their
                // sub-caps; every actual probe also takes a global
                // permit (sub-pool first, then global, everywhere).
                val globalCap = ProbeLimits.globalCap(concurrency, useRealDelay)
                val globalPermits = Semaphore(globalCap)
                coroutineScope {
                    val lanternJob = async {
                        measureLantern(lantern, useRealDelay, globalPermits, carrierSelected, onResult) {
                            progressLock.withLock {
                                lanternDone++
                                report()
                            }
                        }
                    }
                    val rakhshJob = async {
                        measureRakhsh(rakhsh, useRealDelay, delayUrl, globalPermits, carrierSelected, onResult) {
                            progressLock.withLock {
                                rakhshDone++
                                report()
                            }
                        }
                    }
                    val firefoxJob = async {
                        measureFirefox(firefox, useRealDelay, delayUrl, globalPermits, globalCap, carrierFor, carrierSelected, onResult) {
                            progressLock.withLock {
                                firefoxDone++
                                report()
                            }
                        }
                    }
                    val restJob = async {
                        PingService.measureAll(
                            profiles = rest,
                            useRealDelay = useRealDelay,
                            concurrency = concurrency,
                            delayUrl = delayUrl,
                            chainConfig = chainConfig,
                            carrierFor = carrierFor,
                            detectCountry = detectCountry,
                            globalPermits = globalPermits,
                            onProgress = { done, _ ->
                                restDone = done
                                report()
                            },
                            onResult = onResult,
                        )
                    }
                    lanternJob.await()
                    rakhshJob.await()
                    firefoxJob.await()
                    restJob.await()
                    // measureAll silently skips other managed tunnels;
                    // they are done (untested) once it returns.
                    restDone = rest.size
                    report()
                }
            } finally {
                flush()
                if (mine == generation) {
                    _progress.value = null
                    onFinished()
                }
            }
        }
    }

    private suspend fun measureLantern(
        profiles: List<VpnProfile>,
        useRealDelay: Boolean,
        globalPermits: Semaphore,
        carrierSelected: (VpnProfile) -> Boolean,
        onResult: (id: String, ms: Int?, countryCode: String?) -> Unit,
        onDone: suspend () -> Unit,
    ) {
        if (profiles.isEmpty()) return
        val servers = LanternServers.parse(
            runCatching { lanternServersJson() }.getOrNull(),
        )
        val byTag = servers.associateBy { it.tag }
        val permits = Semaphore(16)
        coroutineScope {
            profiles.map { profile ->
                async(Dispatchers.IO) {
                    val tag = profile.lanternSettings()?.serverTag.orEmpty()
                    val server = byTag[tag]
                    val ms: Int = when {
                        // Over-Aether selected (its subscription's
                        // section switch): Lantern cannot dial
                        // through a proxy, so the connection itself
                        // fails closed — the ping must not dial the
                        // server direct and report a path that
                        // never runs.
                        carrierSelected(profile) -> PingService.FAILED_PING
                        // Auto: the fastest round trip radiance itself
                        // measured is the honest figure for "fastest".
                        tag.isBlank() -> servers
                            .filter { it.realMs != null && !it.realFailed }
                            .minOfOrNull { it.realMs!! }
                            ?: PingService.FAILED_PING
                        server == null -> PingService.FAILED_PING
                        // Real-delay mode, or a UDP/QUIC outbound a TCP
                        // connect cannot judge: radiance's own figure.
                        useRealDelay || server.udpOnly ->
                            if (server.realFailed) {
                                PingService.FAILED_PING
                            } else {
                                server.realMs ?: PingService.FAILED_PING
                            }
                        else -> {
                            val host = server.host ?: profile.address
                                .takeIf { it.isNotBlank() && it != "lantern" }
                            val port = server.port ?: profile.port.takeIf { it in 1..65535 }
                            if (host == null || port == null) {
                                PingService.FAILED_PING
                            } else {
                                val tcp = permits.withPermit {
                                    globalPermits.withPermit {
                                        PingService.tcpPing(host, port, timeoutMs = 3_000)
                                    }
                                }
                                if (tcp > 0) tcp.toInt() else PingService.FAILED_PING
                            }
                        }
                    }
                    onResult(
                        profile.id, ms,
                        server?.countryCode?.takeIf { it.length == 2 } ?: profile.countryCode,
                    )
                    onDone()
                }
            }.awaitAll()
        }
    }

    /** Firefox edges: TCP mode connects to the edge
     * (hostname:2499); real-delay mode goes through the platform
     * CONNECT-bridge probe, one shared ProxyPass for the batch.
     * Over Aether (section switch on) both modes travel through a
     * carrier started for the batch: TCP connects via its SOCKS,
     * and the bridge probe fetches its pass and dials every edge
     * through it. Selected but carrier unavailable fails closed,
     * never direct. */
    private suspend fun measureFirefox(
        profiles: List<VpnProfile>,
        useRealDelay: Boolean,
        delayUrl: String,
        globalPermits: Semaphore,
        globalCap: Int,
        carrierFor: (VpnProfile) -> AetherProfile?,
        carrierSelected: (VpnProfile) -> Boolean,
        onResult: (id: String, ms: Int?, countryCode: String?) -> Unit,
        onDone: suspend () -> Unit,
    ) {
        if (profiles.isEmpty()) return
        val (selected, plain) = profiles.partition { carrierSelected(it) }
        measureFirefoxBatch(
            plain, useRealDelay, delayUrl, globalPermits, globalCap,
            carrierPort = null, onResult, onDone,
        )
        if (selected.isEmpty()) return
        val groups = LinkedHashMap<AetherProfile?, MutableList<VpnProfile>>()
        for (profile in selected) {
            val settings = runCatching { carrierFor(profile)?.normalized() }.getOrNull()
            groups.getOrPut(settings) { ArrayList() } += profile
        }
        for ((settings, batch) in groups) {
            if (settings == null) {
                batch.forEach {
                    onResult(it.id, PingService.FAILED_PING, it.countryCode)
                    onDone()
                }
                continue
            }
            PingService.withCarrier(settings) { handle ->
                if (handle == null) {
                    batch.forEach {
                        onResult(it.id, PingService.FAILED_PING, it.countryCode)
                        onDone()
                    }
                } else {
                    measureFirefoxBatch(
                        batch, useRealDelay, delayUrl, globalPermits, globalCap,
                        carrierPort = handle.port, onResult, onDone,
                    )
                }
            }
        }
    }

    private suspend fun measureFirefoxBatch(
        profiles: List<VpnProfile>,
        useRealDelay: Boolean,
        delayUrl: String,
        globalPermits: Semaphore,
        globalCap: Int,
        carrierPort: Int?,
        onResult: (id: String, ms: Int?, countryCode: String?) -> Unit,
        onDone: suspend () -> Unit,
    ) {
        if (profiles.isEmpty()) return
        if (!useRealDelay) {
            val permits = Semaphore(if (carrierPort != null) 2 else 16)
            coroutineScope {
                profiles.map { profile ->
                    async(Dispatchers.IO) {
                        val host = profile.firefoxSettings()?.hostname
                            ?.takeIf { it.isNotBlank() } ?: profile.address
                        val port = profile.port.takeIf { it in 1..65535 } ?: 2499
                        val tcp = if (host.isBlank()) -1L else permits.withPermit {
                            globalPermits.withPermit {
                                if (carrierPort != null) {
                                    PingService.socksTcpDelay(host, port, carrierPort)
                                } else {
                                    PingService.tcpPing(host, port, timeoutMs = 3_000)
                                }
                            }
                        }
                        onResult(
                            profile.id,
                            if (tcp > 0) tcp.toInt() else PingService.FAILED_PING,
                            profile.countryCode,
                        )
                        onDone()
                    }
                }.awaitAll()
            }
            return
        }
        val probe = PingService.firefoxProbeBatch
        if (probe == null) {
            profiles.forEach {
                onResult(it.id, PingService.FAILED_PING, it.countryCode)
                onDone()
            }
            return
        }
        // Results arrive through a channel and are reported in
        // order on this coroutine; unreported profiles fail.
        val results = kotlinx.coroutines.channels.Channel<Pair<String, Int>>(
            kotlinx.coroutines.channels.Channel.UNLIMITED,
        )
        val reported = mutableSetOf<String>()
        // The platform batch probes a few edges at once internally
        // (two over a carrier, four direct); reserve that many
        // global permits for its whole run so the batch cap still
        // holds (never more than the cap itself).
        val reserved = minOf(if (carrierPort != null) 2 else 4, globalCap)
        repeat(reserved) { globalPermits.acquire() }
        try {
        coroutineScope {
            val probing = async(Dispatchers.IO) {
                try {
                    probe(profiles, delayUrl, carrierPort) { id, ms -> results.trySend(id to ms) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // unreported profiles fail below
                } finally {
                    results.close()
                }
            }
            for ((id, ms) in results) {
                if (reported.add(id)) {
                    val profile = profiles.firstOrNull { it.id == id }
                    onResult(
                        id,
                        if (ms > 0) ms else PingService.FAILED_PING,
                        profile?.countryCode,
                    )
                    onDone()
                }
            }
            probing.await()
        }
        } finally {
            repeat(reserved) { globalPermits.release() }
        }
        profiles.filter { it.id !in reported }.forEach {
            onResult(it.id, PingService.FAILED_PING, it.countryCode)
            onDone()
        }
    }

    /** Rakhsh routes: TCP carriers (wss/tcp) answer a plain TCP
     * connect in TCP mode; real-delay mode and the UDP carriers
     * (quicv2/kcp) go through the embedded core probe, one route
     * at a time because the native runtime is a singleton. */
    private suspend fun measureRakhsh(
        profiles: List<VpnProfile>,
        useRealDelay: Boolean,
        delayUrl: String,
        globalPermits: Semaphore,
        carrierSelected: (VpnProfile) -> Boolean,
        onResult: (id: String, ms: Int?, countryCode: String?) -> Unit,
        onDone: suspend () -> Unit,
    ) {
        for (profile in profiles) {
            val carrier = profile.transportLabel.lowercase()
            val udpCarrier = carrier.startsWith("quic") || carrier.startsWith("kcp") ||
                carrier.startsWith("udp")
            val ms: Int = when {
                // Over-Aether selected: Rakhsh cannot dial through
                // a proxy, so neither its TCP connect nor the core
                // probe may run direct.
                carrierSelected(profile) -> PingService.FAILED_PING
                !useRealDelay && !udpCarrier -> {
                    val tcp = globalPermits.withPermit {
                        PingService.tcpPing(profile.address, profile.port, timeoutMs = 3_000)
                    }
                    if (tcp > 0) tcp.toInt() else PingService.FAILED_PING
                }
                else -> {
                    val probe = PingService.rakhshProbe
                    val real = if (probe == null) -1L else globalPermits.withPermit {
                        try {
                            probe(profile, delayUrl)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            -1L
                        }
                    }
                    if (real > 0) real.toInt() else PingService.FAILED_PING
                }
            }
            onResult(profile.id, ms, profile.countryCode)
            onDone()
        }
    }

    fun cancel() {
        generation++
        job?.cancel()
        PingService.cancelGeoLookups()
        job = null
        _progress.value = null
    }
}
