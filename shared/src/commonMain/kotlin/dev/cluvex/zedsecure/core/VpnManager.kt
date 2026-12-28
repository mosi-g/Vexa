package dev.cluvex.zedsecure.core

import dev.cluvex.zedsecure.domain.model.ConnectionState
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object VpnManager {
    data class Status(
        val state: ConnectionState = ConnectionState.Idle,
        val durationSeconds: Int = 0,
        val downloadBps: Long = 0,
        val uploadBps: Long = 0,
        val totalDownload: Long = 0,
        val totalUpload: Long = 0,
        val serverName: String? = null,
        val error: String? = null,

        val sessionId: Int = 0,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /**
     * Serialises every status transition. Callers run on the UI,
     * tile, service and engine-callback threads at once: without
     * this, two onStarting calls can mint the same sessionId, and
     * an onMetrics copy taken just before a disconnect can land
     * after it and resurrect Connected over Idle.
     */
    private val statusLock = dev.cluvex.zedsecure.platform.Guard()

    @Volatile
    var activeSocksPort: Int? = null

    /**
     * True while the live tunnel carries this app itself (OpenConnect
     * and platform IKEv2 put the app inside their TUN; every other
     * engine excludes the app to avoid a routing loop and exposes a
     * local SOCKS instead). Set from the active kind on connect.
     */
    @Volatile
    var selfInTunnel: Boolean = false
        private set

    /**
     * True while the kill switch holds traffic after a tunnel
     * failure: other apps are blackholed, but this app is excluded
     * from the blocking TUN, so its own sockets would go direct.
     * Sensitive app traffic stays blocked until a tunnel is back
     * or the user stops the session.
     */
    @Volatile
    var trafficHeld: Boolean = false

    /**
     * How the app's own HTTP traffic must leave the device right
     * now. The app is excluded from most TUNs, so without this its
     * account APIs, update checks and similar calls would go direct
     * and link the real IP to the account while a tunnel is up.
     *
     * - [Direct]: no session; ordinary direct traffic (sign-in and
     *   account refresh keep working while disconnected).
     * - [ViaSocks]: a session is connected and exposes a local
     *   SOCKS port; route through it, and fail closed (never fall
     *   back to direct) when it does not answer.
     * - [TunneledSelf]: the tunnel carries this app itself, so a
     *   plain direct socket is already inside the tunnel.
     * - [Blocked]: a session is connecting / reconnecting /
     *   disconnecting, held by the kill switch, or connected
     *   without a SOCKS port and without carrying the app. There
     *   is no safe path; sensitive calls must fail instead of
     *   leaking direct. Engine bootstrap that creates the tunnel
     *   itself (hide.me key exchange, Firefox ProxyPass renewal,
     *   OpenConnect SSO) is the documented exception and does not
     *   consult this route.
     */
    sealed interface AppTrafficRoute {
        data object Direct : AppTrafficRoute
        data object TunneledSelf : AppTrafficRoute
        data class ViaSocks(val port: Int) : AppTrafficRoute
        data class Blocked(val state: ConnectionState) : AppTrafficRoute
    }

    fun appTrafficRoute(): AppTrafficRoute {
        val state = _status.value.state
        return when (state) {
            ConnectionState.Connected -> {
                val port = activeSocksPort
                when {
                    port != null && port > 0 -> AppTrafficRoute.ViaSocks(port)
                    selfInTunnel -> AppTrafficRoute.TunneledSelf
                    else -> AppTrafficRoute.Blocked(state)
                }
            }
            ConnectionState.Connecting,
            ConnectionState.Reconnecting,
            ConnectionState.Disconnecting,
            -> AppTrafficRoute.Blocked(state)
            ConnectionState.Error ->
                if (trafficHeld) AppTrafficRoute.Blocked(state) else AppTrafficRoute.Direct
            ConnectionState.Idle -> AppTrafficRoute.Direct
        }
    }

    /** SOCKS port for a sensitive call, or null for direct/tunneled. Throws when blocked. */
    fun sensitiveSocksPort(what: String): Int? = when (val route = appTrafficRoute()) {
        is AppTrafficRoute.ViaSocks -> route.port
        AppTrafficRoute.Direct, AppTrafficRoute.TunneledSelf -> null
        is AppTrafficRoute.Blocked -> throw IllegalStateException(
            "$what blocked: VPN is ${route.state} but no tunnel proxy is available",
        )
    }

    @Volatile
    var deviceVpnProbe: () -> Boolean = { false }

    /**
     * Whether any activity is started, maintained by the Android app
     * (ActivityLifecycleCallbacks). The stats loop reads it to slow
     * its tick while the app is backgrounded. Starts false: a process
     * started by the VPN service or a tile has no visible UI.
     */
    @Volatile
    var appInForeground: Boolean = false

    /** Invoked when the app comes to the foreground, so a slowed
     * stats loop can tick immediately instead of showing stale
     * numbers until its next scheduled wakeup. */
    @Volatile
    var onAppForegrounded: (() -> Unit)? = null

    fun deviceVpnActive(): Boolean = runCatching { deviceVpnProbe() }.getOrDefault(false)

    private val _activeKind = MutableStateFlow<String?>(null)
    val activeKind: StateFlow<String?> = _activeKind.asStateFlow()

    fun setActiveKind(kind: String?) {
        _activeKind.value = kind
    }

    const val EXTRA_COMMAND = "zed.command"
    const val EXTRA_CONFIG = "zed.config"

    const val EXTRA_CONFIG_PATH = "zed.config.path"
    const val EXTRA_REMARK = "zed.remark"
    const val EXTRA_SOCKS_PORT = "zed.socksPort"
    const val EXTRA_KIND = "zed.kind"
    const val EXTRA_ENGINE = "zed.engine"

    const val EXTRA_PROXY_ONLY = "zed.proxyOnly"
    const val EXTRA_CHAIN = "zed.chain"
    const val CMD_START = "start"
    const val CMD_STOP = "stop"

    const val CMD_START_ACTIVE = "start_active"

    const val KIND_XRAY = "xray"
    const val KIND_PSIPHON = "psiphon"

    const val KIND_DNS_TUNNEL = "dns_tunnel"

    const val KIND_MASTERDNS = "master_dns"

    const val KIND_TOR = "tor"

    const val KIND_SSH = "ssh"


    const val KIND_OPENCONNECT = "openconnect"

    const val KIND_IKEV2 = "ikev2"

    const val KIND_CROSS_CHAIN = "cross_chain"

    const val KIND_SINGBOX = "sing_box"

    const val KIND_AETHER = "aether"

    const val KIND_LANTERN = "lantern"
    const val KIND_WSTUNNEL = "ws_tunnel"
    const val KIND_GEPH = "geph"
    const val KIND_FIREFOX = "firefox"

    fun onStarting(remark: String) {
        statusLock.locked {
            activeSocksPort = null
            selfInTunnel = false
            trafficHeld = false
            _status.value = Status(
                state = ConnectionState.Connecting,
                serverName = remark,
                sessionId = _status.value.sessionId + 1,
            )
        }
    }

    fun onStopping(): Boolean = statusLock.locked {
        if (_status.value.state == ConnectionState.Idle) {
            false
        } else {
            _status.value = _status.value.copy(state = ConnectionState.Disconnecting)
            true
        }
    }

    fun onConnected(remark: String?) {
        statusLock.locked {
            // OpenConnect and platform IKEv2 carry this app in their
            // TUN; other engines exclude it and expose SOCKS instead.
            selfInTunnel = _activeKind.value == KIND_OPENCONNECT ||
                _activeKind.value == KIND_IKEV2
            trafficHeld = false
            _status.value = _status.value.copy(
                state = ConnectionState.Connected,
                serverName = remark ?: _status.value.serverName,
                error = null,
            )
        }
    }

    fun onMetrics(durationSeconds: Int, downBps: Long, upBps: Long, totalDown: Long, totalUp: Long) {
        statusLock.locked {
            val s = _status.value
            if (s.state == ConnectionState.Connected) {
                _status.value = s.copy(
                    durationSeconds = durationSeconds,
                    downloadBps = downBps,
                    uploadBps = upBps,
                    totalDownload = totalDown,
                    totalUpload = totalUp,
                )
            }
        }
    }

    fun onError(reason: String) {
        statusLock.locked {
            _status.value = Status(
                state = ConnectionState.Error,
                error = reason,
                sessionId = _status.value.sessionId,
            )
        }
    }

    fun onDisconnected(keepError: Boolean = false) {
        statusLock.locked {
            activeSocksPort = null
            selfInTunnel = false
            trafficHeld = false
            _activeKind.value = null
            val previous = _status.value
            if (!(keepError && previous.state == ConnectionState.Error)) {
                _status.value = Status(
                    state = ConnectionState.Idle,
                    serverName = previous.serverName,
                    sessionId = previous.sessionId,
                )
            }
        }
    }
}
