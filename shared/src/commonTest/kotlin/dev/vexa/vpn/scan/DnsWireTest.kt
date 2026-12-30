package dev.vexa.vpn.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DnsWireTest {

    private fun response(id: Int, flags: Int, answers: List<ByteArray>): ByteArray {
        val question = DnsWire.buildQuery(id, "google.com", DnsWire.TYPE_A)
        val out = ArrayList<Byte>()
        out += (id ushr 8).toByte(); out += id.toByte()
        out += (flags ushr 8).toByte(); out += flags.toByte()
        out += 0; out += 1 // QD
        out += (answers.size ushr 8).toByte(); out += answers.size.toByte()
        out += 0; out += 0 // NS
        out += 0; out += 0 // AR
        question.drop(12).forEach { out += it }
        for (ip in answers) {
            out += 0xC0.toByte(); out += 0x0C // name pointer
            out += 0; out += 1 // A
            out += 0; out += 1 // IN
            out += 0; out += 0; out += 0; out += 60 // TTL
            out += 0; out += 4 // RDLEN
            ip.forEach { out += it }
        }
        return ByteArray(out.size) { out[it] }
    }

    @Test
    fun parsesAnswerIps() {
        val data = response(0x1234, 0x8180, listOf(byteArrayOf(8, 8, 8, 8), byteArrayOf(1, 1, 1, 1)))
        val parsed = DnsWire.parseResponse(data)
        assertEquals(0x1234, parsed?.id)
        assertEquals(0, parsed?.rcode)
        assertEquals(listOf("8.8.8.8", "1.1.1.1"), parsed?.answerIps)
        assertTrue(parsed?.recursionAvailable == true)
    }

    @Test
    fun parsesNxDomainAndRejectsGarbage() {
        val nx = DnsWire.parseResponse(response(7, 0x8183, emptyList()))
        assertTrue(nx?.nxDomain == true)
        assertNull(DnsWire.parseResponse(ByteArray(5)))
        assertNull(DnsWire.parseResponse(DnsWire.buildQuery(1, "google.com", DnsWire.TYPE_A)))
        assertNull(DnsWire.parseResponse(response(1, 0x8180, listOf(byteArrayOf(8, 8, 8, 8))).copyOf(20)))
    }

    @Test
    fun buildQueryShape() {
        val q = DnsWire.buildQuery(0xABCD, "example.com", DnsWire.TYPE_TXT, edns = true)
        assertEquals(0xAB.toByte(), q[0])
        assertEquals(1, q[11].toInt()) // ARCOUNT for OPT
        assertEquals(7, q[12].toInt())
    }

    @Test
    fun hijackedScoresZeroAndRankingFacts() {
        assertEquals(0, DnsWire.score(true, hijacked = true, rttMs = 10, loss = 0f, nxOk = true, censored = false, tcpOk = true, tunnelOk = true))
        assertEquals(0, DnsWire.score(false, hijacked = false, rttMs = 10, loss = 0f, nxOk = null, censored = null, tcpOk = null, tunnelOk = null))
        val fast = DnsWire.score(true, false, 40, 0f, true, false, true, true)
        val slow = DnsWire.score(true, false, 900, 0.5f, false, true, false, false)
        assertEquals(100, fast)
        assertTrue(slow < fast)
    }

    @Test
    fun concurrencyIsBounded() {
        assertEquals(8, DnsWire.concurrencyForRate(1))
        assertEquals(12, DnsWire.concurrencyForRate(300))
        assertEquals(60, DnsWire.concurrencyForRate(1500))
        assertEquals(64, DnsWire.concurrencyForRate(20000))
    }

    @Test
    fun expandsCidrRangeAndCaps() {
        assertEquals(
            listOf("192.0.2.1", "192.0.2.2"),
            DnsWire.expandTargets(listOf("192.0.2.0/30"), limit = 0, seed = 1, smartOrder = false),
        )
        assertEquals(
            listOf("192.0.2.1", "192.0.2.2", "192.0.2.3"),
            DnsWire.expandTargets(listOf("192.0.2.1-3"), limit = 0, seed = 1, smartOrder = false),
        )
        assertEquals(10, DnsWire.expandTargets(listOf("198.51.100.0/24"), limit = 10, seed = 1, smartOrder = true).size)
        assertTrue(DnsWire.expandTargets(listOf("10.0.0.0/8"), limit = 100, seed = 1, smartOrder = false).size <= 100)
    }

    @Test
    fun specialIpsDetected() {
        assertTrue(DnsWire.isSpecialIpv4(DnsWire.parseIpv4("192.168.1.1")!!))
        assertTrue(DnsWire.isSpecialIpv4(DnsWire.parseIpv4("10.202.10.10")!!))
        assertFalse(DnsWire.isSpecialIpv4(DnsWire.parseIpv4("8.8.8.8")!!))
        assertNull(DnsWire.parseIpv4("999.1.1.1"))
    }

    @Test
    fun geoipReaderExtractsCountryCidrs() {
        fun varint(v: Int): ByteArray {
            val out = ArrayList<Byte>()
            var x = v
            while (true) {
                if (x < 128) { out += x.toByte(); break }
                out += ((x and 0x7F) or 0x80).toByte(); x = x ushr 7
            }
            return ByteArray(out.size) { out[it] }
        }
        fun field(num: Int, payload: ByteArray): ByteArray =
            varint((num shl 3) or 2) + varint(payload.size) + payload
        fun cidr(ip: ByteArray, prefix: Int): ByteArray =
            field(2, field(1, ip) + varint((2 shl 3) or 0) + varint(prefix))
        val ir = field(1, field(1, "IR".encodeToByteArray()) + cidr(byteArrayOf(5, 202.toByte(), 0, 0), 16))
        val us = field(1, field(1, "US".encodeToByteArray()) + cidr(byteArrayOf(8, 8, 0, 0), 16))
        assertEquals(listOf("5.202.0.0/16"), DnsWire.geoipCidrs(ir + us, "IR"))
        assertEquals(emptyList(), DnsWire.geoipCidrs(ir + us, "DE"))
    }

    @Test
    fun legacySavedResultsWithRemovedFieldsStillDecode() {
        // Results/checkpoints saved before the empty native-engine
        // fields (burst/DoT/TTL/hops/pcap...) were removed must keep
        // loading: DnsScanHub.json ignores unknown keys.
        val legacy = """[{"ip":"8.8.8.8","port":53,"score":90,"alive":true,"rtt":12,"burst":0.5,"dot":true,"dotRtt":30,"ttlUdp":64,"ttlTcp":64,"hops":9,"proxySuspect":false,"dupAnswers":0,"maxQname":200}]"""
        val decoded = DnsScanHub.json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(ResolverResult.serializer()), legacy,
        )
        assertEquals(1, decoded.size)
        assertEquals("8.8.8.8", decoded[0].ip)
        assertEquals(90, decoded[0].score)
        val legacyCheckpoint = """{"request":{"targets":["8.8.8.8"],"checkBurst":true,"burstSize":16,"checkDot":true,"capture":true,"pcapPath":"/tmp/x.pcap","neighbors":true},"walked":1,"planned":1,"results":[],"savedAt":1}"""
        assertTrue(DnsScanHub.decodeCheckpoint(legacyCheckpoint) != null)
    }
}
