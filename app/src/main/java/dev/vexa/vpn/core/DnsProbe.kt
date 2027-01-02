package dev.vexa.vpn.core

import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.platform.DnsRecordType
import dev.vexa.vpn.platform.DnsResult
import dev.vexa.vpn.platform.DnsTransport
import dev.vexa.vpn.platform.dnsQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.random.Random

object DnsProbe {
    private const val TAG = "DnsProbe"

    private const val CONCURRENCY = 64

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    fun fastest(
        candidates: List<String>,
        count: Int = 3,
        timeoutMs: Int = 1500,
        tunnelDomain: String = "",

        fullVerification: Boolean = false,
        concurrency: Int = CONCURRENCY,
        sampleCount: Int = 2,
    ): List<String> {
        val samples = if (fullVerification) 3 else sampleCount.coerceIn(1, 3)
        val hosts = candidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (hosts.isEmpty()) return emptyList()
        val domain = tunnelDomain.trim().trim('.').ifBlank { "google.com" }

        val ranked = runBlocking(Dispatchers.IO) {
            hosts.chunked(concurrency.coerceIn(1, 1000)).flatMap { group ->
                group.map { entry ->
                    async {
                        val (host, port) = splitHostPort(entry)
                        // Samples race in parallel: sequential
                        // samples doubled prescreen latency for no
                        // extra signal (best-of-N is what ranks).
                        val times = (1..samples).map {
                            async {
                            val result = dnsQuery(
                                server = host,
                                port = port,

                                name = "${randomLabel(8)}.$domain",
                                type = DnsRecordType.TXT,
                                transport = DnsTransport.UDP,
                                timeoutMs = timeoutMs,
                            )

                            // Only a real NOERROR answer counts. Forged
                            // SERVFAIL/NXDOMAIN replies arrive fastest of
                            // all on filtered networks; counting them (or
                            // Failed elapsed) ranked the forgers first and
                            // every engine then talked to dead resolvers.
                            if (result is DnsResult.Ok && result.reply.rcode == 0) {
                                result.reply.elapsedMs
                            } else {
                                null
                            }
                            }
                        }.awaitAll().filterNotNull()

                        times.minOrNull()?.let { entry to it }
                    }
                }.awaitAll()
            }.filterNotNull().sortedBy { it.second }
        }
        if (ranked.isEmpty()) Log.w(TAG, "no resolver answered with NOERROR for $domain")
        return ranked.take(count).map { it.first }
    }

    /**
     * Rank-only probe for tunnel resolvers: answerers first
     * (fastest first), then every non-answerer in its original
     * order. Nothing is dropped.
     *
     * A random-label TXT query under the tunnel domain is not a
     * valid tunnel packet, so a resolver that really carries the
     * tunnel may get SERVFAIL/NXDOMAIN/no answer from the
     * authoritative server, while a filtering resolver can forge
     * an instant NOERROR. Filtering the list down to NOERROR
     * answerers therefore handed the core exactly the resolvers
     * that cannot tunnel and discarded the ones that can — every
     * resolver was then rejected in the MTU scan. The core's own
     * MTU test is the only real verdict; this probe only queues.
     *
     * Returns (rankedAll, answeredCount).
     */
    fun rankedAll(
        candidates: List<String>,
        timeoutMs: Int = 1500,
        tunnelDomain: String = "",
        concurrency: Int = CONCURRENCY,
    ): Pair<List<String>, Int> {
        val hosts = candidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (hosts.isEmpty()) return emptyList<String>() to 0
        // One sample and bounded concurrency: this runs over the
        // whole list right before the core's MTU scan, and a
        // two-sample burst at slider parallelism (up to 1000)
        // floods the phone's NAT / the resolvers so the MTU scan
        // that follows times out on everything. The slider still
        // controls the core MTU parallelism itself.
        val answered = fastest(
            hosts, count = hosts.size, timeoutMs = timeoutMs,
            tunnelDomain = tunnelDomain,
            concurrency = concurrency.coerceIn(1, CONCURRENCY),
            sampleCount = 1,
        )
        return rankOrder(hosts, answered) to answered.size
    }

    /** Pure ordering behind [rankedAll], kept testable. */
    fun rankOrder(candidates: List<String>, answeredFastestFirst: List<String>): List<String> {
        val distinct = candidates.distinct()
        val candidateSet = distinct.toSet()
        val answered = answeredFastestFirst.distinct().filter { it in candidateSet }
        val answeredSet = answered.toSet()
        return answered + distinct.filter { it !in answeredSet }
    }

    private fun randomLabel(length: Int): String =
        buildString(length) { repeat(length) { append(ALPHABET[Random.nextInt(ALPHABET.length)]) } }

    private fun splitHostPort(value: String): Pair<String, Int> {
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close > 0) {
                return value.substring(1, close) to
                    (value.substring(close + 1).removePrefix(":").toIntOrNull() ?: 53)
            }
        }
        val colon = value.lastIndexOf(':')

        if (colon > 0 && value.indexOf(':') == colon) {
            value.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 }
                ?.let { return value.substring(0, colon) to it }
        }
        return value to 53
    }
}
