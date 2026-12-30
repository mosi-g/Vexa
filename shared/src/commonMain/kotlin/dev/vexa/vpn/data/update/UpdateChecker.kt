package dev.vexa.vpn.data.update

import dev.vexa.vpn.platform.AppInfo
import dev.vexa.vpn.platform.httpGetViaSocks
import dev.vexa.vpn.platform.httpJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object PlayStore {
    const val PACKAGE = "com.vexa.vpn"

    const val MARKET_URL = "market://details?id=$PACKAGE"
    const val WEB_URL = "https://play.google.com/store/apps/details?id=$PACKAGE"

    fun listingUrl(lang: String): String = "$WEB_URL&hl=$lang"

    // No Play listing for Vexa: this placeholder never matches a
    // real signing cert, so builds correctly detect as
    // Distribution.GitHub. Replace with the Play app-signing cert
    // SHA-256 if Vexa is ever published on Play.
    const val SIGNING_CERT_SHA256 = ""
}

enum class Distribution { PlayStore, GitHub, AppStore }

object GitHubReleases {
    const val REPO = "mosi-g/Vexa"

    const val PROJECT_URL = "https://github.com/$REPO"

    const val LATEST_URL = "$PROJECT_URL/releases/latest"

    const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
}

data class UpdateInfo(
    val versionName: String,
    val releaseNotes: String,
    val downloadUrl: String? = null,
    val assets: Map<String, String> = emptyMap(),
    /** SHA-256 (lowercase hex) of the chosen APK asset, from the
     *  GitHub release asset digest. Null when no APK was chosen. */
    val apkSha256: String? = null,
    /** True when an APK asset exists but carries no usable digest:
     *  the direct download is withheld (fail closed) and only the
     *  release page is offered. Manual download/install from the
     *  release page is unaffected. */
    val apkDigestMissing: Boolean = false,
)

/**
 * Verification gate for a downloaded update APK. Any in-app
 * installer must compare the downloaded file's SHA-256 with
 * [UpdateInfo.apkSha256] through here and refuse on mismatch or
 * on a missing digest; there is no "install anyway" path.
 */
object UpdateVerification {
    private val HEX_64 = Regex("[0-9a-f]{64}")

    /** Normalises a GitHub asset digest ("sha256:<hex>") or null. */
    fun parseDigest(digest: String?): String? {
        val hex = digest?.trim()?.lowercase()
            ?.removePrefix("sha256:") ?: return null
        return hex.takeIf { HEX_64.matches(it) }
    }

    fun verify(expectedSha256: String?, actualSha256Hex: String?): Boolean {
        val expected = parseDigest(expectedSha256) ?: return false
        val actual = actualSha256Hex?.trim()?.lowercase() ?: return false
        return HEX_64.matches(actual) && actual == expected
    }
}

object UpdateChecker {
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"

    private val VERSION_ANCHOR = Regex("""\[\[\["([0-9][0-9A-Za-z._\- ]{0,31})"]],\[\[\[""")

    private const val NOTES_ANCHOR = "[null,[null,\""

    private const val NOTES_WINDOW = 8_000

    suspend fun fetchLatest(
        distribution: Distribution,
        abis: List<String>,
        socksPort: Int?,
        lang: String,
    ): UpdateInfo? {
        // The route is resolved here, not trusted from the caller:
        // while a session is up the check goes through its SOCKS
        // and fails closed (returns null) instead of revealing
        // the real IP to GitHub/Play; direct only when no session
        // is active or the tunnel carries this app itself.
        val routePort = when (val route = dev.vexa.vpn.core.VpnManager.appTrafficRoute()) {
            is dev.vexa.vpn.core.VpnManager.AppTrafficRoute.ViaSocks -> route.port
            dev.vexa.vpn.core.VpnManager.AppTrafficRoute.Direct,
            dev.vexa.vpn.core.VpnManager.AppTrafficRoute.TunneledSelf,
            -> null
            is dev.vexa.vpn.core.VpnManager.AppTrafficRoute.Blocked -> return null
        }
        return when (distribution) {
            Distribution.PlayStore -> fetchFromPlay(routePort, lang)
            Distribution.GitHub -> fetchFromGitHub(abis, routePort)
            Distribution.AppStore -> null
        }
    }

    private suspend fun fetchFromGitHub(abis: List<String>, socksPort: Int?): UpdateInfo? = runCatching {
        val response = httpJson(
            method = "GET",
            url = GitHubReleases.LATEST_API,
            headers = mapOf(
                "Accept" to "application/vnd.github+json",
                "User-Agent" to AppInfo.userAgent,
                "X-GitHub-Api-Version" to "2022-11-28",
            ),
            body = null,
            connectTimeoutMs = 12_000,
            readTimeoutMs = 15_000,
            socksPort = socksPort,
        )
        if (response.code !in 200..299) return@runCatching null
        parseGitHubRelease(response.body, abis)
    }.getOrNull()

    private val releaseJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseGitHubRelease(body: String, abis: List<String>): UpdateInfo? {
        val root = releaseJson.parseToJsonElement(body) as? JsonObject ?: return null
        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val tag = root.text("tag_name") ?: return null
        val version = Regex("""\d+(?:\.\d+)+""").find(tag)?.value ?: return null
        val assetObjects = (root["assets"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
        val assets = assetObjects.mapNotNull { asset ->
            val name = asset.text("name") ?: return@mapNotNull null
            val url = asset.text("browser_download_url") ?: return@mapNotNull null
            name to url
        }.toMap()
        val digests = assetObjects.mapNotNull { asset ->
            val name = asset.text("name") ?: return@mapNotNull null
            val digest = UpdateVerification.parseDigest(asset.text("digest"))
                ?: return@mapNotNull null
            name to digest
        }.toMap()
        val apkName = if (abis.isEmpty()) null else {
            (abis.flatMap { abi ->
                listOf("Vexa-$version-$abi.apk")
            } + listOf("Vexa-$version-universal.apk"))
                .firstOrNull { assets.containsKey(it) }
        }
        val apkSha256 = apkName?.let { digests[it] }
        // Fail closed: an APK asset without a digest is never
        // offered as a direct download; the release page (manual
        // download/install) remains available.
        val digestMissing = apkName != null && apkSha256 == null
        return UpdateInfo(
            versionName = version,
            releaseNotes = releaseNotesFrom(root.text("body").orEmpty()),
            downloadUrl = if (digestMissing) {
                root.text("html_url") ?: GitHubReleases.LATEST_URL
            } else {
                apkName?.let { assets[it] }
                    ?: root.text("html_url") ?: GitHubReleases.LATEST_URL
            },
            assets = assets,
            apkSha256 = apkSha256,
            apkDigestMissing = digestMissing,
        )
    }

    fun releaseNotesFrom(markdown: String): String {
        val start = markdown.indexOf(WHATS_NEW)
        if (start < 0) return ""
        val section = markdown.substring(start + WHATS_NEW.length).substringBefore("\n<sub>").substringBefore("\n### ")
        return section.lines()
            .map { line ->
                line.trim()
                    .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
                    .replace("**", "")
                    .replace("`", "")
                    .replace(Regex("<[^>]*>"), "")
                    .let { if (it.startsWith("- ") || it.startsWith("* ")) "• " + it.substring(2) else it }
            }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private const val WHATS_NEW = "### What's new"

    private suspend fun fetchFromPlay(socksPort: Int?, lang: String): UpdateInfo? = runCatching {
        val html = httpGetViaSocks(
            url = PlayStore.listingUrl(lang),
            socksPort = socksPort,
            userAgent = BROWSER_UA,
            connectTimeoutMs = 12_000,
            readTimeoutMs = 15_000,
        )
        parse(html)
    }.getOrNull()

    internal fun parse(html: String): UpdateInfo? {
        val version = VERSION_ANCHOR.find(html) ?: return null
        val name = version.groupValues[1].trim().ifBlank { return null }
        val from = version.range.last + 1
        val window = html.substring(from, minOf(from + NOTES_WINDOW, html.length))
        val notesAt = window.indexOf(NOTES_ANCHOR)

        val notes = if (notesAt < 0) "" else {
            htmlToPlainText(readJsString(window, notesAt + NOTES_ANCHOR.length))
        }
        return UpdateInfo(versionName = name, releaseNotes = notes)
    }

    fun compareVersions(a: String, b: String): Int {
        val x = numericSegments(a)
        val y = numericSegments(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    private fun numericSegments(v: String): List<Int> =
        Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    private fun readJsString(s: String, start: Int): String {
        val out = StringBuilder()
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (c == '"') break
            if (c != '\\' || i + 1 >= s.length) {
                out.append(c)
                i++
                continue
            }
            when (val esc = s[i + 1]) {
                'u' -> {
                    val code = if (i + 6 <= s.length) s.substring(i + 2, i + 6).toIntOrNull(16) else null
                    if (code != null) {
                        out.append(code.toChar())
                        i += 6
                    } else {
                        out.append(esc)
                        i += 2
                    }
                }
                'n' -> { out.append('\n'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'r' -> i += 2
                else -> { out.append(esc); i += 2 }
            }
        }
        return out.toString()
    }

    private fun htmlToPlainText(raw: String): String = raw
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|div|li)>"), "\n")
        .replace(Regex("(?i)<li[^>]*>"), "• ")
        .replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
        .replace(Regex("[ \t]+\n"), "\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

object NudgePolicy {
    const val UPDATE_CHECK_INTERVAL_MS = 12L * 60 * 60 * 1000

    const val UPDATE_DISMISS_SNOOZE_MS = 24L * 60 * 60 * 1000

    const val RATE_INTERVAL_MS = 24L * 60 * 60 * 1000

    const val RATE_MIN_CONNECTIONS = 5
}
