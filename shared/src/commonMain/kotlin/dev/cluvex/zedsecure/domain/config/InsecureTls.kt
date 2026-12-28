package dev.cluvex.zedsecure.domain.config

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Detects configs or links that ask to skip TLS certificate
 * verification. Covers share-link query flags
 * (`allowInsecure=1`, `insecure=1`, `allow_insecure=true`,
 * `skip-cert-verify=1`, `skipVerify=true`), Xray JSON
 * (`"allowInsecure": true`), sing-box JSON (`"insecure": true`),
 * Clash YAML (`skip-cert-verify: true`), vmess payloads, and a
 * whole base64-wrapped subscription body. A link's `#remark`
 * fragment is not a setting, so it is ignored.
 */
object InsecureTls {
    private val FLAG = Regex(
        """(?<![A-Za-z0-9_-])(allow_?insecure|insecure|skip-?cert-?verify|skipVerify)["']?\s*[=:]\s*["']?(1|true|yes)(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    private val SCHEME_LINE = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")

    fun found(text: String): Boolean {
        if (FLAG.containsMatchIn(withoutLinkFragments(text))) return true
        if (vmessPayloadInsecure(text)) return true
        // Subscription bodies are often one base64 blob of links.
        val decoded = runCatching { ConfigParser.decodeBase64Utf8(text.trim()) }
            .getOrNull()?.trim().orEmpty()
        return decoded.isNotEmpty() && decoded != text.trim() &&
            (FLAG.containsMatchIn(withoutLinkFragments(decoded)) || vmessPayloadInsecure(decoded))
    }

    private fun withoutLinkFragments(text: String): String =
        text.lineSequence().joinToString("\n") { line ->
            if (SCHEME_LINE.containsMatchIn(line.trim())) line.substringBefore('#') else line
        }

    @OptIn(ExperimentalEncodingApi::class)
    private fun vmessPayloadInsecure(text: String): Boolean =
        text.lineSequence().map { it.trim() }.filter { it.startsWith("vmess://", true) }.any { line ->
            runCatching {
                val body = line.substring(8).substringBefore('#').substringBefore('?')
                val decoded = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(body)
                FLAG.containsMatchIn(decoded.decodeToString())
            }.getOrDefault(false)
        }
}
