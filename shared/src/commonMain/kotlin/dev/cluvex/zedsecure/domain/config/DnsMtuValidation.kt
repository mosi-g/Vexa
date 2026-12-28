package dev.cluvex.zedsecure.domain.config

/**
 * Validated DNS / MTU controls shared by the settings UI, the config
 * builders and the TUN setup. User-entered (or restored/imported)
 * values are sanitized here, once, instead of each consumer guessing:
 * an invalid DNS entry must never reach a generated config or the
 * TUN (garbage leaves the VPN network with no DNS, a lone IPv6
 * server with IPv6 off leaks around the tunnel, a non-HTTPS DoH URL
 * would send queries in clear), and an out-of-range MTU must never
 * reach sing-box/Android (the interface simply fails to come up).
 */
object DnsMtuValidation {

    /** TUN MTU bounds for a single tunnel (jumbo stays allowed). */
    const val MIN_TUN_MTU = 1280
    const val MAX_TUN_MTU = 9000
    const val DEFAULT_TUN_MTU = 1500

    /**
     * Chain TUN cap: two encapsulations stack their overhead
     * (carrier + exit), so a 1500 TUN inside a chain fragments or
     * stalls on large responses. 1400 leaves room for both hops on a
     * normal 1500 path while staying at/above the IPv6 minimum.
     */
    const val MAX_CHAIN_TUN_MTU = 1400

    fun clampTunMtu(mtu: Int): Int =
        if (mtu <= 0) DEFAULT_TUN_MTU else mtu.coerceIn(MIN_TUN_MTU, MAX_TUN_MTU)

    /** Effective TUN MTU: user value clamped, chains capped lower. */
    fun effectiveTunMtu(userMtu: Int, chain: Boolean, dnsTunnel: Boolean = false): Int = when {
        // DNS tunnels move tiny payloads; the existing 1280 cap.
        dnsTunnel -> MIN_TUN_MTU
        chain -> clampTunMtu(userMtu).coerceAtMost(MAX_CHAIN_TUN_MTU)
        else -> clampTunMtu(userMtu)
    }

    fun isIpv4Literal(value: String): Boolean {
        val parts = value.trim().split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) &&
                (part.length == 1 || part[0] != '0') && part.toInt() <= 255
        }
    }

    fun isIpv6Literal(value: String): Boolean {
        val v = value.trim().removePrefix("[").removeSuffix("]")
        if (v.isEmpty() || !v.contains(':') || v.contains('%')) return false
        if (v.count { it == ':' } < 2 && !v.startsWith("::")) return false
        // At most one "::" compression, groups of 1-4 hex digits,
        // an embedded IPv4 tail counts as two groups.
        if (v.split("::").size > 2) return false
        val compressed = v.contains("::")
        val groups = v.split(':').filter { it.isNotEmpty() }
        var count = 0
        for ((index, group) in groups.withIndex()) {
            if (group.contains('.')) {
                if (index != groups.lastIndex || !isIpv4Literal(group)) return false
                count += 2
            } else {
                if (group.length > 4 || !group.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                    return false
                }
                count++
            }
        }
        return if (compressed) count < 8 else count == 8
    }

    fun isIpLiteral(value: String): Boolean = isIpv4Literal(value) || isIpv6Literal(value)

    /**
     * One user DNS server entry, sanitized: an IP literal of an
     * enabled family (optional :port for IPv4 / [v6]:port), or null
     * when the entry is not usable as a TUN/config DNS server.
     * Hostnames are rejected here: resolving them would need the
     * system resolver, outside the tunnel.
     */
    fun sanitizeDnsServer(entry: String, ipv6Enabled: Boolean): String? {
        val v = entry.trim()
        if (v.isEmpty() || v.contains('$') || v.contains("://")) return null
        val host = when {
            v.startsWith("[") -> {
                val close = v.indexOf(']')
                if (close < 0) return null
                val rest = v.substring(close + 1)
                if (rest.isNotEmpty() && !validPortSuffix(rest)) return null
                v.substring(1, close)
            }
            v.count { it == ':' } == 1 -> {
                val port = v.substringAfter(':')
                if (port.toIntOrNull() !in 1..65535) return null
                v.substringBefore(':')
            }
            else -> v
        }
        return when {
            isIpv4Literal(host) -> host
            ipv6Enabled && isIpv6Literal(host) -> host
            else -> null
        }
    }

    private fun validPortSuffix(rest: String): Boolean =
        rest.startsWith(":") && rest.substring(1).toIntOrNull() in 1..65535

    /** Split + sanitize a comma/space separated DNS server list. */
    fun sanitizeDnsServers(value: String, ipv6Enabled: Boolean): List<String> =
        value.split(',', ' ', '\n', ';')
            .mapNotNull { sanitizeDnsServer(it, ipv6Enabled) }
            .distinct()

    /**
     * A DoH endpoint the builders may embed: https only, a real host
     * (name or IP literal), no credentials, no fragment. Returns the
     * trimmed URL, or null when unusable.
     */
    fun sanitizeDohUrl(entry: String): String? {
        val v = entry.trim()
        if (!v.startsWith("https://", ignoreCase = true)) return null
        if (v.any { it.isWhitespace() || it == '$' || it == '#' }) return null
        val rest = v.substring("https://".length)
        val authority = rest.substringBefore('/').substringBefore('?')
        if (authority.isEmpty() || authority.contains('@')) return null
        val host = when {
            authority.startsWith("[") -> {
                val close = authority.indexOf(']')
                if (close < 0) return null
                val suffix = authority.substring(close + 1)
                if (suffix.isNotEmpty() && !validPortSuffix(suffix)) return null
                authority.substring(1, close)
            }
            authority.count { it == ':' } == 1 -> {
                if (authority.substringAfter(':').toIntOrNull() !in 1..65535) return null
                authority.substringBefore(':')
            }
            else -> authority
        }
        val hostOk = isIpLiteral(host) || (
            host.length in 1..253 && host.contains('.') &&
                host.split('.').all { label ->
                    label.isNotEmpty() && label.length <= 63 &&
                        label.all { it.isLetterOrDigit() || it == '-' } &&
                        !label.startsWith('-') && !label.endsWith('-')
                }
            )
        return v.takeIf { hostOk }
    }

    /**
     * Remote/direct DNS for generated configs: a valid DoH URL or IP
     * literal passes through, anything else falls back to [fallback]
     * (a known-good DoH endpoint) instead of embedding garbage that
     * breaks resolution or leaks queries to a cleartext resolver.
     */
    fun sanitizeRemoteDns(entry: String, fallback: String): String {
        val v = entry.trim()
        return sanitizeDohUrl(v) ?: sanitizeDnsServer(v, ipv6Enabled = true) ?: fallback
    }

    /** True when [entry] is a usable custom DNS value (IP or DoH). */
    fun isValidDnsEntry(entry: String, ipv6Enabled: Boolean): Boolean =
        entry.isBlank() ||
            sanitizeDnsServer(entry, ipv6Enabled) != null ||
            sanitizeDohUrl(entry) != null
}
