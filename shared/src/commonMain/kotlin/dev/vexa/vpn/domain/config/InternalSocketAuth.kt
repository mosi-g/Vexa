package dev.vexa.vpn.domain.config

import dev.vexa.vpn.platform.ConcurrentMap
import dev.vexa.vpn.platform.installLocalProxyAuthenticator
import dev.vexa.vpn.platform.secureRandomToken
import kotlin.concurrent.Volatile

/**
 * The per-session internal socket token (phase A of the socket-token
 * work). Android does not isolate loopback ports per app, so every
 * listener only this app's own hops are meant to dial — the engine
 * front's outbound to Firefox/SSH/Tor, a cross-chain carrier, the
 * sing-box sidecar and its detour, a probe process's inbound — must
 * demand credentials no other app can know, on every session,
 * whatever the user-facing local-proxy toggle says. That toggle
 * ([LocalProxyAuth]) only governs the proxy the user points other
 * apps at in proxy-only mode; it must never switch internal hops
 * back to no-auth.
 *
 * One token per connection session ([begin] at session start, [end]
 * at teardown). Short-lived probes outside a session (Firefox ping
 * bridges) use [fresh] so concurrent probes never share a token and
 * never disturb the live session's.
 */
object InternalSocketAuth {
    @Volatile
    var current: LocalProxyAuth.Credentials? = null
        private set

    /** A fresh token that is not installed as the session token. */
    fun fresh(): LocalProxyAuth.Credentials = LocalProxyAuth.Credentials(
        user = "i" + secureRandomToken(11),
        pass = secureRandomToken(32),
    )

    // Port -> token for authenticated internal listeners, so the
    // platform SOCKS authenticator (Java Proxy consumers: Firefox
    // ProxyPass fetch through a carrier, ping through a Firefox
    // bridge) presents the right pair per port instead of the
    // front pair everywhere.
    private val byPort = ConcurrentMap<Int, LocalProxyAuth.Credentials>()

    fun registerPort(port: Int, credentials: LocalProxyAuth.Credentials) {
        if (port in 1..65535) {
            byPort[port] = credentials
            installLocalProxyAuthenticator()
        }
    }

    fun unregisterPort(port: Int) {
        // ConcurrentMap has no remove; a cleared entry is the
        // empty pair, which forPort treats as absent.
        if (port in 1..65535) byPort[port] = LocalProxyAuth.Credentials("", "")
    }

    fun forPort(port: Int): LocalProxyAuth.Credentials? =
        byPort[port]?.takeIf { it.user.isNotEmpty() && it.pass.isNotEmpty() }

    /** Starts a session on a fresh token, replacing any previous. */
    fun begin(): LocalProxyAuth.Credentials = fresh().also {
        byPort.clear()
        current = it
        installLocalProxyAuthenticator()
    }

    /**
     * The session token, starting one if a hop is built before the
     * session start installed it. Never returns an open/no-auth
     * state: an internal hop without a token fails closed at build
     * time instead of listening unauthenticated.
     */
    fun ensure(): LocalProxyAuth.Credentials = current ?: begin()

    fun end() {
        current = null
        byPort.clear()
    }
}
