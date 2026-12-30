package dev.vexa.vpn.platform

/**
 * Pure logic for the Relay-style DNS-over-HTTPS pinned path: resolve
 * the real addresses over DoH from several providers, reject forged
 * answers, and pin the connection to a resolved address while TLS
 * still verifies the original host name.
 *
 * Used for core downloads only (app-side DohDownloadLogic
 * delegates here); subscription and account traffic never takes
 * this path. No platform imports, so the selection/rejection
 * rules are unit-testable.
 */
object DohLogic {

    data class Provider(
        val name: String,
        val host: String,
        val path: String,
        /** Well-known anycast addresses, so reaching the provider
         * itself never depends on the (possibly forged) system DNS. */
        val bootstrapIps: List<String>,
        /**
         * Connect to the bootstrap IP with no SNI and the IP as
         * Host, verifying the certificate's IP SAN instead of a
         * name. Only providers whose certificate carries the IP
         * (Cloudflare, Google) can do this; it is the one trick
         * that gets past SNI-based DPI resets, because no DoH
         * host name ever appears on the wire.
         */
        val sniLessIpLiteral: Boolean = false,
    )

    // Less-known endpoints first: on a censored line the famous
    // DoH host names (cloudflare-dns.com, dns.google, ...) are
    // exactly what DPI resets by SNI, while smaller providers
    // often still answer. Attempts race in parallel, so order is
    // only a tie-breaker; the last provider that worked still
    // goes first (orderProviders).
    val PROVIDERS = listOf(
        // SNI-less IP-literal first (see Provider.sniLessIpLiteral):
        // no DoH name on the wire, so SNI DPI has nothing to reset.
        Provider("Cloudflare", "cloudflare-dns.com", "/dns-query", listOf("1.1.1.1", "1.0.0.1"), sniLessIpLiteral = true),
        Provider("Google", "dns.google", "/resolve", listOf("8.8.8.8", "8.8.4.4"), sniLessIpLiteral = true),
        Provider("Cloudflare Security", "security.cloudflare-dns.com", "/dns-query", listOf("1.1.1.2", "1.0.0.2"), sniLessIpLiteral = true),
        Provider("Cloudflare Family", "family.cloudflare-dns.com", "/dns-query", listOf("1.1.1.3", "1.0.0.3"), sniLessIpLiteral = true),
        // Less-known endpoints next: famous DoH names are exactly
        // what DPI resets by SNI, smaller providers often answer.
        Provider("NextDNS", "dns.nextdns.io", "/dns-query", listOf("45.90.28.0", "45.90.30.0")),
        Provider("DNS.SB", "doh.dns.sb", "/dns-query", listOf("185.222.222.222", "45.11.45.11")),
        Provider("AliDNS", "dns.alidns.com", "/dns-query", listOf("223.5.5.5", "223.6.6.6")),
        Provider("Tencent", "doh.pub", "/dns-query", listOf("1.12.12.12", "120.53.53.53")),
        Provider("360", "dns.360.cn", "/dns-query", listOf("101.226.4.6", "218.30.118.6")),
        Provider("Yandex", "common.dot.dns.yandex.net", "/dns-query", listOf("77.88.8.8", "77.88.8.1")),
        Provider("Yandex Safe", "safe.dot.dns.yandex.net", "/dns-query", listOf("77.88.8.2")),
        Provider("Yandex Family", "family.dot.dns.yandex.net", "/dns-query", listOf("77.88.8.3")),
        Provider("ControlD", "dns.controld.com", "/dns-query", listOf("76.76.2.0", "76.76.10.0")),
        Provider("ControlD Unfiltered", "freedns.controld.com", "/p0", listOf("76.76.2.0", "76.76.10.0")),
        Provider("ControlD Malware", "freedns.controld.com", "/p1", listOf("76.76.2.1", "76.76.10.1")),
        Provider("ControlD Ads", "freedns.controld.com", "/p2", listOf("76.76.2.2", "76.76.10.2")),
        Provider("CleanBrowsing", "doh.cleanbrowsing.org", "/doh/family-filter/", listOf("185.228.168.168", "185.228.169.168")),
        Provider("CleanBrowsing Adult", "doh.cleanbrowsing.org", "/doh/adult-filter/", listOf("185.228.168.10", "185.228.169.11")),
        Provider("CleanBrowsing Security", "doh.cleanbrowsing.org", "/doh/security-filter/", listOf("185.228.168.9", "185.228.169.9")),
        Provider("TWNIC", "dns.twnic.tw", "/dns-query", listOf("101.101.101.101", "101.102.103.104")),
        Provider("DNS0", "dns0.eu", "/dns-query", listOf("193.110.81.0", "185.253.5.0")),
        Provider("DNS0 Zero", "zero.dns0.eu", "/dns-query", listOf("193.110.81.9", "185.253.5.9")),
        Provider("Wikimedia", "wikimedia-dns.org", "/dns-query", listOf("185.71.138.138")),
        Provider("UncensoredDNS", "anycast.censurfridns.dk", "/dns-query", listOf("91.239.100.100")),
        Provider("UncensoredDNS Unicast", "unicast.censurfridns.dk", "/dns-query", listOf("89.233.43.71")),
        Provider("CZ.NIC", "odvr.nic.cz", "/doh", listOf("193.17.47.1")),
        Provider("LibreDNS", "doh.libredns.gr", "/dns-query", listOf("116.202.176.26")),
        Provider("Digitale Gesellschaft", "dns.digitale-gesellschaft.ch", "/dns-query", listOf("185.95.218.42")),
        Provider("Njalla", "dns.njal.la", "/dns-query", listOf("95.215.19.53")),
        Provider("SafeDNS", "doh.safedns.com", "/dns-query", listOf("195.46.39.39", "195.46.39.40")),
        Provider("Hurricane Electric", "ordns.he.net", "/dns-query", listOf("74.82.42.42")),
        // Famous names last; they still work where SNI is not reset.
        Provider("Cloudflare One", "one.one.one.one", "/dns-query", listOf("1.1.1.1", "1.0.0.1")),
        Provider("Quad9", "dns.quad9.net", "/dns-query", listOf("9.9.9.9", "149.112.112.112")),
        Provider("Quad9 Unfiltered", "dns10.quad9.net", "/dns-query", listOf("9.9.9.10", "149.112.112.10")),
        Provider("Quad9 ECS", "dns11.quad9.net", "/dns-query", listOf("9.9.9.11", "149.112.112.11")),
        Provider("AdGuard", "dns.adguard-dns.com", "/dns-query", listOf("94.140.14.14", "94.140.15.15")),
        Provider("AdGuard Family", "family.adguard-dns.com", "/dns-query", listOf("94.140.14.15", "94.140.15.16")),
        Provider("AdGuard Unfiltered", "unfiltered.adguard-dns.com", "/dns-query", listOf("94.140.14.140", "94.140.14.141")),
        Provider("Mullvad", "base.dns.mullvad.net", "/dns-query", listOf("194.242.2.2")),
        Provider("Mullvad Adblock", "adblock.dns.mullvad.net", "/dns-query", listOf("194.242.2.3")),
        Provider("OpenDNS", "doh.opendns.com", "/dns-query", listOf("208.67.222.222", "208.67.220.220")),
        Provider("OpenDNS FamilyShield", "doh.familyshield.opendns.com", "/dns-query", listOf("208.67.222.123", "208.67.220.123")),
    )

    /**
     * Short, readable failure summary instead of a wall of
     * per-provider errors. [errors] are the raw attempt messages.
     */
    fun summarizeFailure(host: String, errors: List<String>): String {
        val resets = errors.count { it.contains("reset", ignoreCase = true) }
        val timeouts = errors.count {
            it.contains("timed out", ignoreCase = true) ||
                it.contains("timeout", ignoreCase = true) ||
                it.contains("failed to connect", ignoreCase = true)
        }
        val cause = when {
            errors.isNotEmpty() && resets >= errors.size / 2 ->
                "most attempts were reset by the network, so the known " +
                    "DNS-over-HTTPS endpoints look blocked on this line"
            errors.isNotEmpty() && timeouts >= errors.size / 2 ->
                "most attempts timed out, so the line is very slow or " +
                    "the endpoints are unreachable"
            else -> "no provider gave a usable answer"
        }
        return "could not resolve $host over encrypted DNS " +
            "(${errors.size} attempts): $cause"
    }

    /** Hosts a core download may touch: the pinned release origin and
     * GitHub's asset redirect targets. Anything else is refused.
     * (Config fetches pin any https host; this allowlist is only
     * for the core downloader.) */
    fun isAllowedDownloadHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "github.com" || h.endsWith(".githubusercontent.com")
    }

    /** Last provider that worked goes first; the rest keep their order. */
    fun orderProviders(lastGood: String?): List<Provider> {
        if (lastGood.isNullOrBlank()) return PROVIDERS
        val good = PROVIDERS.firstOrNull { it.name == lastGood } ?: return PROVIDERS
        return listOf(good) + PROVIDERS.filter { it !== good }
    }

    fun dohQueryPath(provider: Provider, host: String): String =
        "${provider.path}?name=$host&type=A"

    /** A-record answers from a DoH JSON response (application/dns-json). */
    fun parseDohAnswers(json: String): List<String> {
        // Status must be NOERROR (0) when present.
        val status = Regex(""""Status"\s*:\s*(\d+)""").find(json)
            ?.groupValues?.get(1)?.toIntOrNull()
        if (status != null && status != 0) return emptyList()
        val answerSection = json.substringAfter("\"Answer\"", "")
        if (answerSection.isEmpty()) return emptyList()
        return Regex(""""type"\s*:\s*1\s*,\s*"TTL"\s*:\s*\d+\s*,\s*"data"\s*:\s*"([^"]+)"""")
            .findAll(answerSection)
            .map { it.groupValues[1].trim() }
            .filter { isPlausiblePublicIpv4(it) }
            .distinct()
            .toList()
    }

    /**
     * Forged-answer rejection: a real public address is a public
     * IPv4. Private, loopback, link-local, CGNAT, multicast,
     * reserved and documentation ranges are what a censor's forged
     * DNS (or a local middlebox) returns, so they are never pinned.
     * The final proof is still TLS hostname verification on the
     * pinned connection.
     */
    fun isPlausiblePublicIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val o = parts.map { it.toIntOrNull() ?: return false }
        if (o.any { it !in 0..255 }) return false
        val (a, b) = o
        return when {
            a == 0 || a == 10 || a == 127 -> false
            a == 100 && b in 64..127 -> false // CGNAT
            a == 169 && b == 254 -> false // link-local
            a == 172 && b in 16..31 -> false // private
            a == 192 && b == 168 -> false // private
            a == 192 && b == 0 -> false // IETF special / TEST-NET-1-ish
            a == 198 && (b == 18 || b == 19) -> false // benchmarking
            a == 198 && b == 51 -> false // TEST-NET-2
            a == 203 && b == 0 -> false // TEST-NET-3
            a >= 224 -> false // multicast / reserved
            else -> true
        }
    }
}
