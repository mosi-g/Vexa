package dev.vexa.vpn.scan

import kotlin.random.Random

/**
 * Pure DNS wire-format helpers for the built-in scanner. No sockets
 * here, so the parser, scoring and target expansion are unit-testable
 * on every platform. The socket work lives in the JVM backend.
 */
object DnsWire {
    const val TYPE_A = 1
    const val TYPE_CNAME = 5
    const val TYPE_MX = 15
    const val TYPE_TXT = 16
    const val TYPE_AAAA = 28
    const val TYPE_NULL = 10
    const val TYPE_OPT = 41

    fun typeOf(name: String): Int = when (name.uppercase()) {
        "A" -> TYPE_A
        "AAAA" -> TYPE_AAAA
        "CNAME" -> TYPE_CNAME
        "MX" -> TYPE_MX
        "NULL" -> TYPE_NULL
        else -> TYPE_TXT
    }

    fun buildQuery(id: Int, domain: String, qtype: Int, edns: Boolean = false): ByteArray {
        val labels = domain.trim().trim('.').split('.').filter { it.isNotEmpty() }
        require(labels.isNotEmpty() && labels.all { it.length in 1..63 }) { "bad domain" }
        val qnameSize = labels.sumOf { it.length + 1 } + 1
        val size = 12 + qnameSize + 4 + if (edns) 11 else 0
        val out = ByteArray(size)
        out[0] = (id ushr 8).toByte()
        out[1] = id.toByte()
        out[2] = 0x01 // RD
        out[3] = 0x00
        out[4] = 0x00
        out[5] = 0x01 // QDCOUNT=1
        out[10] = 0x00
        out[11] = if (edns) 0x01 else 0x00 // ARCOUNT
        var p = 12
        for (label in labels) {
            out[p++] = label.length.toByte()
            for (c in label) out[p++] = c.code.toByte()
        }
        out[p++] = 0
        out[p++] = (qtype ushr 8).toByte()
        out[p++] = qtype.toByte()
        out[p++] = 0x00
        out[p++] = 0x01 // IN
        if (edns) {
            out[p++] = 0 // root name
            out[p++] = (TYPE_OPT ushr 8).toByte()
            out[p++] = TYPE_OPT.toByte()
            out[p++] = 0x04 // UDP size 1024
            out[p++] = 0x00
            out[p++] = 0
            out[p++] = 0
            out[p++] = 0
            out[p++] = 0
            out[p++] = 0
            out[p] = 0
        }
        return out
    }

    data class Response(
        val id: Int,
        val rcode: Int,
        val truncated: Boolean,
        val recursionAvailable: Boolean,
        val answerCount: Int,
        val answerIps: List<String>,
        val hasOpt: Boolean,
        val size: Int,
    ) {
        val ok: Boolean get() = rcode == 0
        val nxDomain: Boolean get() = rcode == 3
    }

    /** Returns null for anything that is not a well-formed response. */
    fun parseResponse(data: ByteArray, length: Int = data.size): Response? {
        if (length < 12 || length > data.size) return null
        fun u16(at: Int): Int = ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)
        val flags = u16(2)
        if (flags and 0x8000 == 0) return null // not a response
        val qd = u16(4)
        val an = u16(6)
        val ns = u16(8)
        val ar = u16(10)
        var p = 12
        fun skipName(start: Int): Int {
            var at = start
            var guard = 0
            while (true) {
                if (at >= length || ++guard > 128) return -1
                val len = data[at].toInt() and 0xFF
                when {
                    len == 0 -> return at + 1
                    len and 0xC0 == 0xC0 -> return if (at + 1 < length) at + 2 else -1
                    len and 0xC0 != 0 -> return -1
                    else -> at += 1 + len
                }
            }
        }
        repeat(qd) {
            p = skipName(p)
            if (p < 0 || p + 4 > length) return null
            p += 4
        }
        val ips = ArrayList<String>()
        var hasOpt = false
        val total = an + ns + ar
        for (i in 0 until total) {
            p = skipName(p)
            if (p < 0 || p + 10 > length) return null
            val type = u16(p)
            val rdlen = u16(p + 8)
            val rdata = p + 10
            if (rdata + rdlen > length) return null
            if (type == TYPE_OPT) hasOpt = true
            if (i < an && type == TYPE_A && rdlen == 4) {
                ips += (0 until 4).joinToString(".") { (data[rdata + it].toInt() and 0xFF).toString() }
            }
            p = rdata + rdlen
        }
        return Response(
            id = u16(0),
            rcode = flags and 0x0F,
            truncated = flags and 0x0200 != 0,
            recursionAvailable = flags and 0x0080 != 0,
            answerCount = an,
            answerIps = ips,
            hasOpt = hasOpt,
            size = length,
        )
    }

    /**
     * Score 0..100 for one resolver from measured facts only.
     * Hijacked/injected answers score 0: a fast liar is not a resolver.
     */
    fun score(
        alive: Boolean,
        hijacked: Boolean,
        rttMs: Int,
        loss: Float,
        nxOk: Boolean?,
        censored: Boolean?,
        tcpOk: Boolean?,
        tunnelOk: Boolean?,
    ): Int {
        if (!alive || hijacked) return 0
        var s = 100
        s -= when {
            rttMs <= 50 -> 0
            rttMs <= 150 -> 10
            rttMs <= 400 -> 25
            rttMs <= 1000 -> 45
            else -> 65
        }
        s -= (loss.coerceIn(0f, 1f) * 40).toInt()
        if (nxOk == false) s -= 20
        if (censored == true) s -= 25
        if (tcpOk == false) s -= 5
        if (tunnelOk == false) s -= 15
        return s.coerceIn(0, 100)
    }

    fun concurrencyForRate(rate: Int): Int = (rate / 25).coerceIn(8, 64)

    /**
     * Expands target lines (IPs, CIDRs, a-b ranges, ip:port) into a
     * bounded list. Expansion is capped so a /8 can never allocate
     * millions of entries; [limit] (0 = default cap) bounds the result.
     */
    fun expandTargets(lines: List<String>, limit: Long, seed: Long, smartOrder: Boolean): List<String> {
        val cap = if (limit > 0) limit.coerceAtMost(200_000L).toInt() else 200_000
        val out = LinkedHashSet<String>()
        for (raw in lines) {
            for (token in raw.split('\n', ',', ' ', '\t', ';')) {
                val t = token.trim()
                if (t.isEmpty() || t.startsWith("#")) continue
                expandToken(t, out, cap)
                if (out.size >= cap) break
            }
            if (out.size >= cap) break
        }
        val list = out.toList()
        return if (smartOrder && list.size > 1) list.shuffled(Random(seed)) else list
    }

    private fun expandToken(token: String, out: MutableSet<String>, cap: Int) {
        val slash = token.indexOf('/')
        if (slash > 0) {
            val base = parseIpv4(token.substring(0, slash)) ?: return
            val prefix = token.substring(slash + 1).toIntOrNull() ?: return
            if (prefix !in 0..32) return
            val count = if (prefix >= 32) 1L else 1L shl (32 - prefix)
            val network = base and (if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL)
            var i = 0L
            while (i < count && out.size < cap) {
                // Skip network/broadcast on larger blocks, like the
                // native scanner did.
                if (count <= 2 || (i != 0L && i != count - 1)) out += ipv4ToString(network + i)
                i++
            }
            return
        }
        val dash = token.indexOf('-', 1)
        if (dash > 0) {
            val from = parseIpv4(token.substring(0, dash)) ?: return
            val toText = token.substring(dash + 1)
            val to = parseIpv4(toText) ?: run {
                val last = toText.toIntOrNull() ?: return
                (from and 0xFFFFFF00L) or last.toLong()
            }
            if (to < from || to - from > 1_000_000L) return
            var v = from
            while (v <= to && out.size < cap) {
                out += ipv4ToString(v)
                v++
            }
            return
        }
        out += token
    }

    fun parseIpv4(text: String): Long? {
        val parts = text.trim().split('.')
        if (parts.size != 4) return null
        var v = 0L
        for (part in parts) {
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            val n = part.toInt()
            if (n > 255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun ipv4ToString(v: Long): String =
        listOf(24, 16, 8, 0).joinToString(".") { ((v ushr it) and 0xFF).toString() }

    fun isSpecialIpv4(v: Long): Boolean {
        val a = (v ushr 24).toInt()
        val b = ((v ushr 16) and 0xFF).toInt()
        return a == 0 || a == 10 || a == 127 || a >= 224 ||
            (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }

    /**
     * Minimal reader for a v2ray geoip.dat (protobuf): returns the
     * CIDRs for [country] as "ip/prefix" strings, IPv4 only.
     */
    fun geoipCidrs(data: ByteArray, country: String): List<String> {
        val wanted = country.uppercase()
        val out = ArrayList<String>()
        var p = 0
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (p < data.size) {
                val b = data[p++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 63) return result
            }
            return result
        }
        fun skip(wire: Int): Boolean {
            when (wire) {
                0 -> varint()
                1 -> p += 8
                2 -> p += varint().toInt()
                5 -> p += 4
                else -> return false
            }
            return p <= data.size
        }
        while (p < data.size) {
            val tag = varint().toInt()
            val field = tag ushr 3
            val wire = tag and 7
            if (field != 1 || wire != 2) {
                if (!skip(wire)) break
                continue
            }
            val entryLen = varint().toInt()
            val entryEnd = (p + entryLen).coerceAtMost(data.size)
            var code: String? = null
            val cidrs = ArrayList<String>()
            while (p < entryEnd) {
                val t = varint().toInt()
                val f = t ushr 3
                val w = t and 7
                when {
                    f == 1 && w == 2 -> {
                        val len = varint().toInt()
                        code = data.decodeToString(p, (p + len).coerceAtMost(data.size))
                        p += len
                    }
                    f == 2 && w == 2 -> {
                        val len = varint().toInt()
                        val end = (p + len).coerceAtMost(data.size)
                        var ip: ByteArray? = null
                        var prefix = 32
                        while (p < end) {
                            val ct = varint().toInt()
                            val cf = ct ushr 3
                            val cw = ct and 7
                            when {
                                cf == 1 && cw == 2 -> {
                                    val l = varint().toInt()
                                    ip = data.copyOfRange(p, (p + l).coerceAtMost(data.size))
                                    p += l
                                }
                                cf == 2 && cw == 0 -> prefix = varint().toInt()
                                else -> if (!skip(cw)) p = end
                            }
                        }
                        p = end
                        val bytes = ip
                        if (bytes != null && bytes.size == 4) {
                            cidrs += bytes.joinToString(".") { (it.toInt() and 0xFF).toString() } + "/" + prefix
                        }
                    }
                    else -> if (!skip(w)) p = entryEnd
                }
            }
            p = entryEnd
            if (code?.uppercase() == wanted) out += cidrs
        }
        return out
    }
}
