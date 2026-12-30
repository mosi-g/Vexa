package dev.vexa.vpn.data.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateCheckerTest {

    @Test
    fun compareVersionsOrdersNumerically() {
        assertTrue(UpdateChecker.compareVersions("1.10.0", "1.9.9") > 0)
        assertTrue(UpdateChecker.compareVersions("1.9.9", "1.10.0") < 0)
        assertTrue(UpdateChecker.compareVersions("2.0", "1.999.999") > 0)
        assertEquals(0, UpdateChecker.compareVersions("1.2.3", "1.2.3"))
    }

    @Test
    fun compareVersionsIgnoresPrefixAndTrailingZeros() {
        assertEquals(0, UpdateChecker.compareVersions("v1.2.3", "1.2.3"))
        assertEquals(0, UpdateChecker.compareVersions("1.2", "1.2.0.0"))
        assertTrue(UpdateChecker.compareVersions("1.2.1", "1.2") > 0)
    }

    private fun releaseJson(tag: String, assets: List<Pair<String, String>>): String {
        val digest = "sha256:" + "a".repeat(64)
        val assetJson = assets.joinToString(",") { (name, url) ->
            """{"name":"$name","browser_download_url":"$url","digest":"$digest"}"""
        }
        return """
            {
              "tag_name": "$tag",
              "html_url": "https://github.com/mosi-g/Vexa/releases/tag/$tag",
              "body": "notes",
              "assets": [$assetJson]
            }
        """.trimIndent()
    }

    @Test
    fun parseGitHubReleasePicksMatchingAbiAsset() {
        val info = UpdateChecker.parseGitHubRelease(
            releaseJson(
                "v1.2.3",
                listOf(
                    "Vexa-1.2.3-universal.apk" to "https://example.com/universal.apk",
                    "Vexa-1.2.3-arm64-v8a.apk" to "https://example.com/arm64.apk",
                ),
            ),
            abis = listOf("arm64-v8a"),
        )
        assertEquals("1.2.3", info?.versionName)
        assertEquals("https://example.com/arm64.apk", info?.downloadUrl)
        assertEquals(2, info?.assets?.size)
    }

    @Test
    fun parseGitHubReleaseFallsBackToUniversalThenReleasePage() {
        val universal = UpdateChecker.parseGitHubRelease(
            releaseJson("v1.2.3", listOf("Vexa-1.2.3-universal.apk" to "https://example.com/u.apk")),
            abis = listOf("arm64-v8a"),
        )
        assertEquals("https://example.com/u.apk", universal?.downloadUrl)

        val noApk = UpdateChecker.parseGitHubRelease(
            releaseJson("v1.2.3", listOf("checksums.txt" to "https://example.com/sums")),
            abis = listOf("arm64-v8a"),
        )
        assertEquals("https://github.com/mosi-g/Vexa/releases/tag/v1.2.3", noApk?.downloadUrl)
    }

    @Test
    fun parseGitHubReleaseWithoutAbisLinksReleasePage() {
        val info = UpdateChecker.parseGitHubRelease(
            releaseJson("1.2.3", listOf("Vexa-1.2.3-arm64-v8a.apk" to "https://example.com/a.apk")),
            abis = emptyList(),
        )
        assertEquals("1.2.3", info?.versionName)
        assertEquals("https://github.com/mosi-g/Vexa/releases/tag/1.2.3", info?.downloadUrl)
    }

    @Test
    fun apkWithoutDigestIsNotOfferedAsDirectDownload() {
        val body = """
            {
              "tag_name": "v1.2.3",
              "html_url": "https://github.com/mosi-g/Vexa/releases/tag/v1.2.3",
              "body": "notes",
              "assets": [
                {"name":"Vexa-1.2.3-arm64-v8a.apk","browser_download_url":"https://example.com/a.apk"}
              ]
            }
        """.trimIndent()
        val info = UpdateChecker.parseGitHubRelease(body, listOf("arm64-v8a"))
        assertEquals(true, info?.apkDigestMissing)
        assertEquals(null, info?.apkSha256)
        // Fail closed to the release page, never the unverified APK.
        assertEquals("https://github.com/mosi-g/Vexa/releases/tag/v1.2.3", info?.downloadUrl)
    }

    @Test
    fun updateVerificationGate() {
        val hex = "a".repeat(64)
        assertEquals(hex, UpdateVerification.parseDigest("sha256:$hex"))
        assertEquals(null, UpdateVerification.parseDigest("md5:$hex"))
        assertEquals(null, UpdateVerification.parseDigest(null))
        assertTrue(UpdateVerification.verify(hex, hex))
        assertEquals(false, UpdateVerification.verify(hex, "b".repeat(64)))
        assertEquals(false, UpdateVerification.verify(null, hex))
    }

    @Test
    fun parseGitHubReleaseRejectsMissingOrVersionlessTag() {
        assertNull(UpdateChecker.parseGitHubRelease("""{"html_url":"https://example.com"}""", listOf("arm64-v8a")))
        assertNull(UpdateChecker.parseGitHubRelease(releaseJson("latest", emptyList()), listOf("arm64-v8a")))
        assertNull(UpdateChecker.parseGitHubRelease("""[]""", listOf("arm64-v8a")))
    }

    @Test
    fun releaseNotesExtractWhatsNewSectionAsPlainText() {
        val markdown = """
            ## Vexa 1.2.3

            ### What's new
            - **Faster** connect
            - See [the guide](https://example.com/guide) for `details`

            ### Downloads
            - Vexa-1.2.3-arm64-v8a.apk
        """.trimIndent()
        assertEquals(
            "• Faster connect\n• See the guide for details",
            UpdateChecker.releaseNotesFrom(markdown),
        )
    }

    @Test
    fun releaseNotesWithoutWhatsNewSectionIsEmpty() {
        assertEquals("", UpdateChecker.releaseNotesFrom("## Vexa 1.2.3\n\n- something"))
        assertEquals("", UpdateChecker.releaseNotesFrom(""))
    }
}
