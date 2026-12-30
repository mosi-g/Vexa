package dev.vexa.vpn.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DohLogicTest {

    @Test
    fun severalProvidersWithBootstrapAddresses() {
        assertTrue(DohLogic.PROVIDERS.size >= 5)
        for (provider in DohLogic.PROVIDERS) {
            assertTrue(provider.bootstrapIps.isNotEmpty())
            assertTrue(provider.bootstrapIps.all {
                DohLogic.isPlausiblePublicIpv4(it)
            })
        }
    }

    @Test
    fun manyProvidersWithUniqueHosts() {
        assertTrue(DohLogic.PROVIDERS.size >= 40)
        // Variants may share a host (CleanBrowsing filters), so
        // uniqueness is host + path.
        assertEquals(
            DohLogic.PROVIDERS.size,
            DohLogic.PROVIDERS.map { it.host + it.path }.distinct().size,
        )
        assertEquals(
            DohLogic.PROVIDERS.size,
            DohLogic.PROVIDERS.map { it.name }.distinct().size,
        )
    }

    @Test
    fun sniLessIpLiteralProvidersComeFirst() {
        val first = DohLogic.PROVIDERS.takeWhile { it.sniLessIpLiteral }
        assertTrue(first.size >= 2)
        assertEquals("Cloudflare", first.first().name)
        // Google's JSON API lives on /resolve, not /dns-query.
        val google = DohLogic.PROVIDERS.first { it.name == "Google" }
        assertEquals("/resolve", google.path)
        assertTrue(google.sniLessIpLiteral)
    }

    @Test
    fun failureSummaryIsShortAndNamesTheCause() {
        val resets = List(10) { "Cloudflare: Connection reset" } +
            listOf("Mullvad: failed to connect after 8000ms")
        val summary = DohLogic.summarizeFailure("github.com", resets)
        assertTrue(summary.contains("reset by the network"), summary)
        assertTrue(summary.length < 220, summary)
        val timeouts = List(6) { "X: connect timed out" }
        assertTrue(
            DohLogic.summarizeFailure("github.com", timeouts)
                .contains("timed out"),
        )
    }

    @Test
    fun lastGoodProviderIsTriedFirst() {
        val ordered = DohLogic.orderProviders("Quad9")
        assertEquals("Quad9", ordered.first().name)
        assertEquals(DohLogic.PROVIDERS.size, ordered.size)
        assertEquals(
            DohLogic.PROVIDERS.map { it.name },
            DohLogic.orderProviders(null).map { it.name },
        )
        assertEquals(
            DohLogic.PROVIDERS.map { it.name },
            DohLogic.orderProviders("Nope").map { it.name },
        )
    }

    @Test
    fun parsesRealDohAnswersAndRejectsForgedOnes() {
        val json = """{"Status":0,"Answer":[
            {"name":"github.com","type":1,"TTL":60,"data":"140.82.121.4"}]}"""
        assertEquals(listOf("140.82.121.4"), DohLogic.parseDohAnswers(json))
        for (bad in listOf(
            "10.10.34.36", "192.168.1.1", "127.0.0.1", "100.64.0.1",
            "172.16.0.5", "169.254.1.1", "0.0.0.0", "224.0.0.1",
            "not-an-ip", "999.1.1.1", "1.2.3",
        )) {
            assertFalse(DohLogic.isPlausiblePublicIpv4(bad), bad)
            val forged = """{"Status":0,"Answer":[
                {"name":"github.com","type":1,"TTL":60,"data":"$bad"}]}"""
            assertTrue(DohLogic.parseDohAnswers(forged).isEmpty(), bad)
        }
        assertTrue(DohLogic.parseDohAnswers("""{"Status":3}""").isEmpty())
        assertTrue(DohLogic.parseDohAnswers("garbage").isEmpty())
    }

    @Test
    fun onlyGithubHostsAreAllowedForCoreDownloads() {
        assertTrue(DohLogic.isAllowedDownloadHost("github.com"))
        assertTrue(DohLogic.isAllowedDownloadHost("objects.githubusercontent.com"))
        assertFalse(DohLogic.isAllowedDownloadHost("evil.example.com"))
        assertFalse(DohLogic.isAllowedDownloadHost("github.com.evil.example.com"))
    }
}
