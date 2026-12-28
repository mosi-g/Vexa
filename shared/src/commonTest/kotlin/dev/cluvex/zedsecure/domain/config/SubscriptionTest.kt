package dev.cluvex.zedsecure.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubscriptionTest {

    @Test
    fun extractLinksFromPlainBodyKeepsOnlySupportedLinks() {
        val body = """
            vless://uuid@a.example.com:443#One

            some announcement text
            trojan://pw@b.example.com:443#Two
            https://example.com/not-a-server
        """.trimIndent()
        // The https line is a supported scheme (HTTP proxy), the
        // announcement line is not a link at all.
        assertEquals(
            listOf(
                "vless://uuid@a.example.com:443#One",
                "trojan://pw@b.example.com:443#Two",
                "https://example.com/not-a-server",
            ),
            SubscriptionParser.extractLinks(body),
        )
    }

    @Test
    fun extractLinksFromBase64Body() {
        // base64 of two link lines
        val body = "dmxlc3M6Ly91QGEuZXhhbXBsZS5jb206NDQzI09uZQp0cm9qYW46Ly9wd0BiLmV4YW1wbGUuY29tOjQ0MyNUd28K"
        assertEquals(
            listOf("vless://u@a.example.com:443#One", "trojan://pw@b.example.com:443#Two"),
            SubscriptionParser.extractLinks(body),
        )
    }

    @Test
    fun extractLinksFromGarbageIsEmpty() {
        assertEquals(emptyList(), SubscriptionParser.extractLinks("!!! not base64 or links !!!"))
        assertEquals(emptyList(), SubscriptionParser.extractLinks(""))
    }

    @Test
    fun userInfoHeaderParsing() {
        val info = SubscriptionHeaders.parseUserInfo(
            "upload=1024; download=2048; total=10737418240; expire=1893456000",
        )
        assertEquals(1024L, info.upload)
        assertEquals(2048L, info.download)
        assertEquals(10737418240L, info.total)
        // expire is in seconds in the header, stored as millis
        assertEquals(1893456000000L, info.expireAt)
    }

    @Test
    fun userInfoHeaderRejectsZeroTotalAndNegativeValues() {
        val info = SubscriptionHeaders.parseUserInfo("upload=-5; total=0; expire=0; download=abc")
        assertNull(info.upload)
        assertNull(info.download)
        assertNull(info.total)
        assertNull(info.expireAt)
    }

    @Test
    fun userInfoExpireAlreadyInMillisIsKept() {
        val info = SubscriptionHeaders.parseUserInfo("expire=1893456000000")
        assertEquals(1893456000000L, info.expireAt)
    }

    @Test
    fun headersAreCaseInsensitiveAndValidated() {
        val meta = SubscriptionHeaders.parse(
            mapOf(
                "Subscription-Userinfo" to "upload=1; download=2",
                "profile-title" to "base64:TXkgUHJvdmlkZXI=",
                "profile-update-interval" to "999",
                "support-url" to "https://example.com/support",
                "profile-web-page-url" to "not a url",
            ),
        )
        assertEquals(1L, meta.upload)
        assertEquals(2L, meta.download)
        assertEquals("My Provider", meta.title)
        // interval is capped at a week
        assertEquals(168, meta.updateIntervalHours)
        assertEquals("https://example.com/support", meta.supportUrl)
        assertNull(meta.webPageUrl)
        assertFalse(meta.isEmpty)
    }

    @Test
    fun emptyHeadersGiveEmptyMeta() {
        assertTrue(SubscriptionHeaders.parse(emptyMap()).isEmpty)
    }

    @Test
    fun scheduleDueLogic() {
        val hour = 3_600_000L
        val now = 100 * hour
        val sub = Subscription(
            id = "1", name = "s", url = "https://example.com/sub",
            lastUpdated = now - 12 * hour,
        )
        // 12h interval, exactly 12h old: due (10 min early slack)
        assertTrue(SubscriptionSchedule.isDue(sub, globalHours = 12, nowMs = now))
        // 24h interval: not due yet
        assertFalse(SubscriptionSchedule.isDue(sub, globalHours = 24, nowMs = now))
        // never updated: due
        assertTrue(SubscriptionSchedule.isDue(sub.copy(lastUpdated = 0), 12, now))
        // disabled or url-less: never due
        assertFalse(SubscriptionSchedule.isDue(sub.copy(enabled = false, lastUpdated = 0), 12, now))
        assertFalse(SubscriptionSchedule.isDue(sub.copy(url = "", lastUpdated = 0), 12, now))
    }

    @Test
    fun scheduleIntervalUsesShorterOfSubscriptionAndGlobal() {
        val sub = Subscription(
            id = "1", name = "s", url = "https://example.com/sub",
            updateIntervalHours = 6,
        )
        assertEquals(6, SubscriptionSchedule.intervalHours(sub, globalHours = 12))
        assertEquals(3, SubscriptionSchedule.intervalHours(sub, globalHours = 3))
        assertEquals(12, SubscriptionSchedule.intervalHours(sub.copy(updateIntervalHours = null), 12))
    }

    @Test
    fun subscriptionUsedBytes() {
        val sub = Subscription(id = "1", name = "s", url = "u", upload = 10, download = 32)
        assertEquals(42L, sub.used)
        assertEquals(10L, sub.copy(download = null).used)
        assertNull(sub.copy(upload = null, download = null).used)
    }
}
