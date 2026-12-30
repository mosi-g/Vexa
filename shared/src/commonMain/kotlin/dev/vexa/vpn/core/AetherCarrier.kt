package dev.vexa.vpn.core

import dev.vexa.vpn.domain.config.Aether
import dev.vexa.vpn.domain.config.AetherProfile
import dev.vexa.vpn.domain.model.AetherRouteTarget
import dev.vexa.vpn.domain.model.AetherRoutingState
import dev.vexa.vpn.platform.Guard
import dev.vexa.vpn.platform.httpGetResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Short-lived Aether carriers for the over-Aether sections
 * (AetherRouting): fetching a section's configs runs through a
 * carrier's loopback SOCKS front, started on demand with the same
 * mechanism the over-Aether ping probes use (a free local port, a
 * copy of the saved Aether state, AetherCommand + awaitReady --
 * installed per platform via [starter], see AppContainer).
 *
 * Fail-closed: a section that is switched on but whose carrier
 * cannot start (core not installed, carrier never ready, no
 * starter on this platform) throws [AetherCarrierException] and
 * the fetch does not happen -- it never falls back to direct.
 * [socksPortFor] is the per-request half of that guarantee: while
 * a section is on, its requests must name the running carrier's
 * port, and a request that finds no carrier running is refused
 * instead of leaking outside the tunnel.
 *
 * One carrier per section, reference-counted and kept warm for
 * [LINGER_MS] after the last user, so a login -> catalog ->
 * provision flow (separate API calls) reuses one carrier and one
 * exit instead of restarting Aether between steps.
 */
object AetherCarrier {

    /** A running carrier: its loopback SOCKS5 [port], [close] stops it. */
    class Handle(val port: Int, val close: () -> Unit)

    class AetherCarrierException(message: String) : Exception(message)

    /**
     * Platform starter: bring an Aether carrier up for [profile]
     * and return its handle, or null when the core is not
     * installed / the carrier never became ready. Installed by
     * AppContainer on Android; null on platforms without one.
     */
    @kotlin.concurrent.Volatile
    var starter: (suspend (AetherProfile) -> Handle?)? = null

    /**
     * Which Aether settings a fetch carrier runs: the user's first
     * Aether profile when one exists (installed by
     * ConfigRepository), else the synthetic MASQUE-over-HTTP/3
     * default the over-Aether connection path also falls back to.
     */
    @kotlin.concurrent.Volatile
    var profileProvider: () -> AetherProfile = { defaultProfile() }

    fun defaultProfile(): AetherProfile = AetherProfile(
        protocol = Aether.PROTOCOL_MASQUE,
        transport = Aether.TRANSPORT_H3,
    ).normalized()

    private class Slot {
        var handle: Handle? = null
        var refs: Int = 0
        var idleJob: Job? = null
    }

    private val guard = Guard()
    private val slots = mutableMapOf<String, Slot>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private const val LINGER_MS = 45_000L
    private const val SETUP_KEY = "setup"

    /** The running carrier port for [target], or null. */
    fun activePort(target: AetherRouteTarget): Int? =
        guard.locked { slots[target.name]?.handle?.port }

    /**
     * SOCKS port one request of [target]'s section must use:
     * the running carrier's port when the section is on (refusing
     * the request when no carrier is up -- fail closed), otherwise
     * the ordinary sensitive-traffic rule (tunnel SOCKS while a
     * session is up, direct only when disconnected).
     */
    fun socksPortFor(target: AetherRouteTarget, what: String): Int? {
        if (AetherRoutingState.enabled(target)) {
            return activePort(target) ?: throw IllegalStateException(
                "$what blocked: this section runs over Aether but no " +
                    "Aether carrier is running; refusing to go direct",
            )
        }
        return VpnManager.sensitiveSocksPort(what)
    }

    /**
     * Run [block] with [target]'s carrier up when the section is
     * switched on; run it plainly when off. Reentrant per section:
     * a nested call reuses the carrier the outer call started.
     * Throws [AetherCarrierException] when the section is on but
     * the carrier cannot start -- [block] is not run at all then.
     */
    suspend fun <T> routed(target: AetherRouteTarget, block: suspend () -> T): T {
        if (!AetherRoutingState.enabled(target)) return block()
        val handle = acquire(target.name)
        try {
            return block()
        } finally {
            release(target.name, handle)
        }
    }

    /** Outcome of the setup page's "Set up Aether" test. */
    sealed interface TestResult {
        /** Carrier up and traffic provably flowed through it. */
        data class Ok(val port: Int) : TestResult

        /** No starter on this platform (core cannot run here). */
        data object Unavailable : TestResult

        /** Carrier or traffic proof failed; [reason] is human-readable. */
        data class Failed(val reason: String) : TestResult
    }

    /**
     * The setup test: start a carrier (regardless of the section
     * switches), prove an HTTPS request flows through its SOCKS
     * front, and leave it warm briefly so the first real fetch
     * reuses it. Never touches the live tunnel and never falls
     * back to a direct request.
     */
    suspend fun testConnection(): TestResult {
        if (starter == null) return TestResult.Unavailable
        val handle = try {
            acquire(SETUP_KEY)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return TestResult.Failed(e.message ?: "Aether carrier did not start")
        }
        try {
            val code = withContext(Dispatchers.IO) {
                httpGetResponse(
                    "https://www.gstatic.com/generate_204",
                    userAgent = "Vexa",
                    socksPort = handle.port,
                    connectTimeoutMs = 15_000,
                    readTimeoutMs = 15_000,
                ).code
            }
            return if (code in 200..299) {
                TestResult.Ok(handle.port)
            } else {
                TestResult.Failed("traffic check through Aether answered HTTP $code")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return TestResult.Failed(
                "Aether carrier is up but traffic did not flow: " +
                    (e.message ?: e.javaClass.simpleName),
            )
        } finally {
            release(SETUP_KEY, handle)
        }
    }

    private suspend fun acquire(key: String): Handle {
        val warm = guard.locked {
            val slot = slots.getOrPut(key) { Slot() }
            slot.handle?.also {
                slot.idleJob?.cancel()
                slot.idleJob = null
                slot.refs++
            }
        }
        if (warm != null) return warm
        val start = starter ?: throw AetherCarrierException(
            "the Aether core is not available in this build",
        )
        val profile = runCatching { profileProvider() }.getOrDefault(defaultProfile())
        val handle = try {
            start(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AetherCarrierException(
                "Aether carrier failed to start: ${e.message ?: e.javaClass.simpleName}",
            )
        } ?: throw AetherCarrierException(
            "Aether carrier did not come up (core not installed or no " +
                "endpoint answered); refusing to go direct",
        )
        // Another caller may have won the race while this carrier
        // was starting: keep one, close the spare.
        return guard.locked {
            val slot = slots.getOrPut(key) { Slot() }
            val existing = slot.handle
            if (existing != null) {
                runCatching { handle.close() }
                slot.idleJob?.cancel()
                slot.idleJob = null
                slot.refs++
                existing
            } else {
                slot.handle = handle
                slot.refs = 1
                handle
            }
        }
    }

    private fun release(key: String, handle: Handle) {
        guard.locked {
            val slot = slots[key]
            if (slot != null && slot.handle === handle) {
                slot.refs = (slot.refs - 1).coerceAtLeast(0)
                if (slot.refs == 0) {
                    slot.idleJob?.cancel()
                    slot.idleJob = scope.launch {
                        delay(LINGER_MS)
                        val toClose = guard.locked {
                            val current = slots[key]
                            if (current != null && current.handle === handle &&
                                current.refs == 0
                            ) {
                                current.handle = null
                                current.idleJob = null
                                handle
                            } else {
                                null
                            }
                        }
                        toClose?.let { runCatching { it.close() } }
                    }
                }
            }
        }
    }

    /** Test hook: drop every carrier now (unit tests, sign-out). */
    fun closeAll() {
        val handles = guard.locked {
            val all = slots.values.mapNotNull { it.handle }
            slots.clear()
            all
        }
        handles.forEach { runCatching { it.close() } }
    }
}
