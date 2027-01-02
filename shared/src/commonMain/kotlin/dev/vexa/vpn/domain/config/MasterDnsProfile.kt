package dev.vexa.vpn.domain.config

import dev.vexa.vpn.platform.fmt
import kotlinx.serialization.Serializable

@Serializable
data class MasterDnsProfile(

    val domains: String = "",

    val encryptionKey: String = "",

    val encryptionMethod: Int = ENC_XOR,

    val resolvers: String = "",

    val listenPort: Int = 18000,

    val balancingStrategy: Int = 3,

    val packetDuplication: Int = 3,

    val compression: Int = 0,

    val autoDisableDeadResolvers: Boolean = true,

    val logLevel: String = "INFO",

    /** How many resolvers are tested at once (prescreen ping +
     *  core MTU scan). Every resolver in the list is tested;
     *  this only bounds concurrency. 8..1000. */
    val resolverParallelism: Int = 64,

    /** Prescreen ping timeout per resolver, milliseconds. */
    val resolverPingTimeoutMs: Int = 900,
) {
    private fun domainsArray(): String =
        domains.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(", ", "[", "]") { tomlString(it) }

    fun resolversText(): String =
        resolvers.split(',', '\n').map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .joinToString("\n")

    fun toToml(listenIp: String = "127.0.0.1"): String = buildString {
        appendLine("DOMAINS = ${domainsArray()}")
        appendLine("DATA_ENCRYPTION_METHOD = $encryptionMethod")
        appendLine("ENCRYPTION_KEY = ${tomlString(encryptionKey)}")
        appendLine("PROTOCOL_TYPE = \"SOCKS5\"")
        appendLine("LISTEN_IP = ${tomlString(listenIp)}")
        appendLine("LISTEN_PORT = $listenPort")
        appendLine("SOCKS5_AUTH = false")
        // Test build fast-connect tuning: strategy 3 (least loss)
        // has no signal before connect; upstream default 9 (common
        // score) ranks from diagnostics, so map the old default.
        appendLine("RESOLVER_BALANCING_STRATEGY = ${if (balancingStrategy == 3) 9 else balancingStrategy}")
        appendLine("PACKET_DUPLICATION_COUNT = ${packetDuplication.coerceIn(1, 10)}")
        appendLine("UPLOAD_COMPRESSION_TYPE = $compression")
        appendLine("DOWNLOAD_COMPRESSION_TYPE = $compression")
        appendLine("AUTO_DISABLE_TIMEOUT_SERVERS = $autoDisableDeadResolvers")
        // --- Fast-connect tuning (test build) ---
        // FastStart: connect as soon as a minimal working resolver
        // set is validated; the rest are discovered/rechecked in the
        // background instead of blocking the connect test.
        appendLine("RECHECK_INACTIVE_SERVERS_ENABLED = true")
        // Persist proven-fastest resolvers at the top of the
        // resolvers file; the controller preserves that order on the
        // next launch so FastStart boots on proven paths.
        appendLine("AUTO_SAVE_RANKED_RESOLVERS = true")
        appendLine("AUTO_REMOVE_LOW_MTU_SERVERS = true")
        // MTU scan: wide parallelism, shorter probe timeout.
        // Prescreen already proved these resolvers answer, and
        // background recheck rescues any false reject.
        appendLine("MTU_TEST_PARALLELISM = ${resolverParallelism.coerceIn(8, 1000)}")
        // 2.5s floor like CottenDNS: an MTU probe is a recursive
        // round trip with a large TXT answer, and on a filtered
        // network at high parallelism 1.5s rejected resolvers
        // that WhiteDNS (longer MTU timeout) accepts.
        appendLine("MTU_TEST_TIMEOUT = ${maxOf(2.5, resolverPingTimeoutMs.coerceIn(100, 10000) / 1000.0)}")
        appendLine("MTU_TEST_RETRIES = 2")
        appendLine("MIN_UPLOAD_MTU = 38")
        appendLine("MIN_DOWNLOAD_MTU = 150")
        appendLine("MAX_UPLOAD_MTU = 150")
        appendLine("MAX_DOWNLOAD_MTU = 4000")
        // Micro-burst qualification delays first connect and only
        // ranks throughput; runtime balancing feedback covers it.
        appendLine("MICRO_BURST_TEST_ENABLED = false")
        appendLine("MAX_ACTIVE_RESOLVERS = 20")
        // Session setup: race more attempts, retry fast, and do
        // not sit 60s on SESSION_BUSY.
        appendLine("SESSION_INIT_RACING_COUNT = 5")
        appendLine("SESSION_INIT_RETRY_BASE_SECONDS = 0.5")
        appendLine("SESSION_INIT_RETRY_STEP_SECONDS = 0.5")
        appendLine("SESSION_INIT_RETRY_LINEAR_AFTER = 3")
        appendLine("SESSION_INIT_RETRY_MAX_SECONDS = 8.0")
        appendLine("SESSION_INIT_BUSY_RETRY_INTERVAL_SECONDS = 5.0")
        appendLine("SETUP_PACKET_DUPLICATION_COUNT = 6")
        appendLine("STREAM_RESOLVER_FAILOVER_RESEND_THRESHOLD = 2")
        appendLine("STREAM_RESOLVER_FAILOVER_COOLDOWN = 1.0")
        appendLine("AUTO_DISABLE_TIMEOUT_WINDOW_SECONDS = 20.0")
        appendLine("DISPATCHER_IDLE_POLL_INTERVAL_SECONDS = 0.005")
        appendLine("TUNNEL_PACKET_TIMEOUT_SECONDS = 8.0")
        appendLine("RUNTIME_STATS_INTERVAL_SECONDS = 0.0")

        appendLine("LOG_LEVEL = ${tomlString(if (logLevel.trim().equals("DEBUG", ignoreCase = true)) "DEBUG" else "INFO")}")
    }

    private fun tomlString(raw: String): String = buildString {
        append('"')
        for (c in raw) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04X".fmt(c.code)) else append(c)
        }
        append('"')
    }

    /** Resolvers come from the DNS pool at connect time, so a stored
     *  profile needs only domains and key. */
    val isValid: Boolean
        get() = domains.isNotBlank() && encryptionKey.isNotBlank()

    companion object {
        fun splitResolvers(raw: String): List<String> =
            raw.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

        fun isNumericResolver(entry: String): Boolean {
            val text = entry.trim()
            if (text.isEmpty()) return false
            if (looksNumericHost(text)) return true
            val host: String
            if (text.startsWith("[")) {
                val close = text.indexOf(']')
                if (close < 0) return false
                host = text.substring(1, close)
                val rest = text.substring(close + 1)
                if (rest.isNotEmpty() && !isPort(rest.removePrefix(":"))) return false
            } else {
                val sep = text.lastIndexOf(':')
                if (sep < 0) return false
                host = text.substring(0, sep)
                if (!isPort(text.substring(sep + 1))) return false
            }
            return looksNumericHost(host)
        }

        fun invalidResolvers(raw: String): List<String> =
            splitResolvers(raw).filterNot { isNumericResolver(it) }

        private fun isPort(s: String): Boolean = s.toIntOrNull()?.let { it in 1..65535 } == true

        private fun looksNumericHost(h: String): Boolean {
            val bare = h.substringBefore('/')
            val suffix = h.substringAfter('/', "")
            if (h.contains('/') && suffix.toIntOrNull()?.let { it in 0..128 } != true) return false
            if (bare.isEmpty()) return false

            if (bare.count { it == ':' } >= 2) {
                return bare.all { it.isDigit() || it == ':' || it == '.' || it in "abcdefABCDEF" }
            }
            if (bare.contains(':')) return false
            val parts = bare.split('.')
            return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && p.toIntOrNull()?.let { it in 0..255 } == true }
        }

        const val ENC_NONE = 0
        const val ENC_XOR = 1
        const val ENC_CHACHA20 = 2
        const val ENC_AES128 = 3
        const val ENC_AES192 = 4
        const val ENC_AES256 = 5
    }
}
