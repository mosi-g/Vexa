package dev.vexa.vpn.core

import android.net.VpnService
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.domain.config.SingBoxConfigs
import dev.vexa.vpn.domain.model.AppSettings
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * sing-box as a child process: the official SagerNet/sing-box binary
 * from the core store, run through linker64. It no longer owns the
 * TUN (that was the in-process platform interface); instead
 * it serves a loopback mixed/SOCKS inbound and the service bridges
 * the TUN onto it with hev/zeptun, exactly like Xray. Per-app rules
 * are the TUN builder's job again.
 *
 * Config translation at start:
 *  - tun inbounds are dropped; a loopback mixed inbound is ensured.
 *  - route rules scoped to a dropped tun inbound lose that scope
 *    (their traffic now arrives via the local inbound).
 *  - route.auto_detect_interface / default_interface / default_mark
 *    are dropped: a child process cannot do platform interface
 *    detection, and its UID is excluded from the TUN so direct
 *    dials already leave on the physical network.
 *  - package_name/process rules cannot match from a child process;
 *    they are kept (never match) and logged, not silently rewritten.
 *
 * Traffic totals and connection records come from the clash API
 * (prepared into the config by SingBoxConfigs.prepareForDesktop).
 * Not installed = explicit "core not installed: sing-box" failure.
 */
class SingBoxEngine(
    private val service: VpnService,
    private val session: String,
    private val settings: AppSettings,
    private val onLog: (String) -> Unit,
    private val onStopped: (String?) -> Unit,
) {
    private val active = AtomicBoolean(false)
    @Volatile private var proc: SingBoxProcess? = null
    @Volatile private var watcher: Thread? = null

    @Volatile var uplinkTotal: Long = 0; private set
    @Volatile var downlinkTotal: Long = 0; private set

    val isRunning: Boolean get() = active.get() && proc?.isRunning == true

    val socksPort: Int? get() = proc?.socksPort

    /**
     * Starts the process; throws with a readable reason on failure
     * (including core-not-installed), matching the old contract the
     * service's error path expects. Returns the SOCKS port.
     */
    @Synchronized
    fun start(configJson: String): Int {
        stopLocked()
        val guarded = SingBoxConfigs.guardForDevice(
            configJson,
            settings.logLevel.value,
            ipv6Enabled = settings.enableIpv6,
        )
        val (translated, port) = translate(guarded)
        val process = SingBoxProcess(
            context = service.applicationContext,
            name = "main",
            onLine = { line -> onLog("I/sing-box: $line") },
            onUnexpectedExit = { reason ->
                if (active.compareAndSet(true, false)) onStopped(reason)
            },
        )
        proc = process
        if (!process.start(translated, port)) {
            val reason = process.lastError ?: "sing-box failed to start"
            proc = null
            throw IllegalStateException(reason)
        }
        active.set(true)
        running = this
        startWatcher(process)
        if (watchingConnections) startConnections()
        Log.i(TAG, "sing-box process up, SOCKS on $port (session $session)")
        return port
    }

    @Synchronized
    fun stop() = stopLocked()

    private fun stopLocked() {
        val wasActive = active.getAndSet(false)
        if (running === this) running = null
        stopConnections()
        watcher?.interrupt()
        watcher = null
        proc?.stop()
        proc = null
        if (wasActive) Log.i(TAG, "stopped")
    }

    /** The process re-dials on its own; nothing to reset. */
    fun resetNetwork() = Unit

    private fun startWatcher(process: SingBoxProcess) {
        watcher = Thread({
            while (active.get() && proc === process) {
                process.clashSnapshot()?.let { snapshot ->
                    downlinkTotal = snapshot.downloadTotal
                    uplinkTotal = snapshot.uploadTotal
                    if (watchingConnections && snapshot.connections.isNotEmpty()) {
                        ConnectionFeed.ingest(snapshot.connections)
                    }
                }
                runCatching { Thread.sleep(1_000) }
            }
        }, "sing-box-stats").apply { isDaemon = true; start() }
    }

    private fun startConnections() {
        // Records arrive through the stats watcher's clash snapshots.
    }

    private fun stopConnections() = Unit

    companion object {
        private const val TAG = "SingBoxEngine"

        @Volatile private var running: SingBoxEngine? = null
        @Volatile private var watchingConnections = false

        fun watchConnections(active: Boolean) {
            watchingConnections = active
            if (active) running?.startConnections() else running?.stopConnections()
        }

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Drops tun inbounds / platform route options and ensures a
         * loopback mixed inbound. Returns (config, socksPort).
         * Internal for tests.
         */
        internal fun translate(configJson: String, allocatePort: () -> Int): Pair<String, Int> {
            val parsed = runCatching { json.parseToJsonElement(configJson) as? JsonObject }
                .getOrNull() ?: throw IllegalArgumentException("sing-box config is not a JSON object")
            val root = dev.vexa.vpn.domain.config.SingBoxLegacy.migrate(parsed)
            fun str(o: JsonObject, key: String) =
                (o[key] as? JsonPrimitive)?.contentOrNull
            val inbounds = (root["inbounds"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }.orEmpty()
            val tunTags = inbounds.filter { str(it, "type") == "tun" }
                .mapNotNull { str(it, "tag") }.toSet()
            val kept = inbounds.filter { str(it, "type") != "tun" }.toMutableList()
            var socksPort = SingBoxConfigs.localPortOf(configJson)
            if (socksPort == null) {
                socksPort = allocatePort()
                kept += buildJsonObject {
                    put("type", "mixed")
                    put("tag", SingBoxConfigs.LOCAL_TAG)
                    put("listen", "127.0.0.1")
                    put("listen_port", socksPort)
                }
            }

            val route = root["route"] as? JsonObject
            val rules = (route?.get("rules") as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
            var packageRules = 0
            val newRules = rules.map { rule ->
                if (rule.containsKey("package_name") || rule.containsKey("process_name") ||
                    rule.containsKey("process_path")
                ) {
                    packageRules++
                }
                val scoped = (rule["inbound"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (scoped.isNullOrEmpty() || scoped.none { it in tunTags }) {
                    rule
                } else {
                    val remaining = scoped.filter { it !in tunTags }
                    if (remaining.isEmpty()) {
                        JsonObject(rule.filterKeys { it != "inbound" })
                    } else {
                        JsonObject(rule + ("inbound" to buildJsonArray {
                            remaining.forEach { add(it) }
                        }))
                    }
                }
            }
            if (packageRules > 0) {
                Log.w(
                    TAG,
                    "$packageRules route rule(s) match by app/process; a sing-box " +
                        "child process cannot see the originating app, so they will " +
                        "not match (per-app routing is handled by the TUN builder)",
                )
            }
            val newRoute = buildJsonObject {
                route?.forEach { (key, value) ->
                    when (key) {
                        "rules", "auto_detect_interface",
                        "default_interface", "default_mark" -> Unit
                        else -> put(key, value)
                    }
                }
                put("rules", JsonArray(newRules))
            }
            val translated = buildJsonObject {
                for ((key, value) in root) {
                    when (key) {
                        "inbounds", "route" -> Unit
                        else -> put(key, value)
                    }
                }
                put("inbounds", JsonArray(kept))
                put("route", newRoute)
            }
            return translated.toString() to socksPort
        }

        private fun translate(configJson: String): Pair<String, Int> {
            val taken = HashSet<Int>()
            return translate(configJson) {
                LocalPortPicker.pickRandom(taken).also { taken += it }
            }
        }
    }
}
