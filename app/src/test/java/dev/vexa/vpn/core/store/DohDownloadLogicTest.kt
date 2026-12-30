package dev.vexa.vpn.core.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DohDownloadLogicTest {

    @Test
    fun severalProvidersWithBootstrapAddresses() {
        assertTrue(DohDownloadLogic.PROVIDERS.size >= 5)
        for (provider in DohDownloadLogic.PROVIDERS) {
            assertTrue(provider.bootstrapIps.isNotEmpty())
            assertTrue(provider.bootstrapIps.all {
                DohDownloadLogic.isPlausiblePublicIpv4(it)
            })
        }
    }

    @Test
    fun lastGoodProviderIsTriedFirst() {
        val ordered = DohDownloadLogic.orderProviders("Quad9")
        assertEquals("Quad9", ordered.first().name)
        assertEquals(DohDownloadLogic.PROVIDERS.size, ordered.size)
        assertEquals(
            DohDownloadLogic.PROVIDERS.map { it.name },
            DohDownloadLogic.orderProviders(null).map { it.name },
        )
        assertEquals(
            DohDownloadLogic.PROVIDERS.map { it.name },
            DohDownloadLogic.orderProviders("Nope").map { it.name },
        )
    }

    @Test
    fun parsesRealDohAnswers() {
        val json = """{"Status":0,"Answer":[
            {"name":"github.com","type":1,"TTL":60,"data":"140.82.121.4"}]}"""
        assertEquals(listOf("140.82.121.4"), DohDownloadLogic.parseDohAnswers(json))
    }

    @Test
    fun forgedAnswersAreRejected() {
        // Censor-style forged answers: private / loopback / CGNAT.
        for (bad in listOf(
            "10.10.34.36", "192.168.1.1", "127.0.0.1", "100.64.0.1",
            "172.16.0.5", "169.254.1.1", "0.0.0.0", "224.0.0.1",
            "not-an-ip", "999.1.1.1", "1.2.3",
        )) {
            assertFalse(bad, DohDownloadLogic.isPlausiblePublicIpv4(bad))
            val json = """{"Status":0,"Answer":[
                {"name":"github.com","type":1,"TTL":60,"data":"$bad"}]}"""
            assertTrue(bad, DohDownloadLogic.parseDohAnswers(json).isEmpty())
        }
    }

    @Test
    fun errorStatusAndMissingAnswerGiveNothing() {
        assertTrue(DohDownloadLogic.parseDohAnswers("""{"Status":3}""").isEmpty())
        assertTrue(DohDownloadLogic.parseDohAnswers("""{"Status":0}""").isEmpty())
        assertTrue(DohDownloadLogic.parseDohAnswers("garbage").isEmpty())
    }

    @Test
    fun onlyGithubHostsAreAllowed() {
        assertTrue(DohDownloadLogic.isAllowedDownloadHost("github.com"))
        assertTrue(DohDownloadLogic.isAllowedDownloadHost("objects.githubusercontent.com"))
        assertTrue(DohDownloadLogic.isAllowedDownloadHost("release-assets.githubusercontent.com"))
        assertFalse(DohDownloadLogic.isAllowedDownloadHost("evil.example.com"))
        assertFalse(DohDownloadLogic.isAllowedDownloadHost("github.com.evil.example.com"))
        assertFalse(DohDownloadLogic.isAllowedDownloadHost("notgithubusercontent.com"))
    }
}
