package dev.vexa.vpn.core

/**
 * User-understandable, redacted error report built from [LogBus].
 *
 * The report is only ever handed to the user (copy / system share
 * sheet); nothing is uploaded. Before any line leaves the app,
 * [redact] strips credentials and identifiers that routinely appear in
 * engine logs: passwords/tokens/keys, credential-bearing URLs, whole
 * share links, UUIDs, e-mail addresses, IP addresses (loopback kept,
 * it identifies nobody) and long opaque tokens.
 */
object ErrorReport {
    const val REDACTED = "•••"
    private const val MAX_LINES = 200
    private const val MAX_ERROR_LINES = 10

    data class Labels(
        val title: String,
        val version: String,
        val summary: String,
        val recentErrors: String,
        val noErrors: String,
        val logTail: String,
        val redactionNote: String,
    )

    private val shareLink = Regex(
        """(?i)\b(vless|vmess|trojan|ss|ssr|hysteria2?|hy2|tuic|wireguard|wg|awg|socks5?|http|https)://\S+""",
    )
    private val credentialUrl = Regex("""(?i)\b([a-z][a-z0-9+.-]*://)[^/\s@]+@""")
    private val bearer = Regex("""(?i)\bBearer\s+\S+""")
    private val secretPair = Regex(
        """(?i)("?(?:password|passwd|pwd|token|secret|api[_-]?key|access[_-]?key|private[_-]?key|public[_-]?key|uuid|psk|pre[_-]?shared[_-]?key|android[_-]?id|auth|credential|session|cookie)"?\s*[:=]\s*"?)[^"\s,}\]]+""",
    )
    private val uuid = Regex(
        """(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""",
    )
    private val email = Regex("""\b[^\s@]+@[^\s@]+\.[^\s@]+\b""")
    private val ipv4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
    private val ipv6 = Regex("""(?i)(?<![0-9a-f:])(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}(?![0-9a-f:])""")
    private val longToken = Regex("""\b[A-Za-z0-9+/=_-]{40,}\b""")

    private val authHeader = Regex("""(?i)\b((?:proxy-)?authorization)\s*[:=]\s*[^\r\n]+""")
    private val hostPair = Regex(
        """(?i)\b(sni|host|server|servername|peer|address|path)(\s*[:=]\s*"?)[^"\s,}\]]+""",
    )
    private val domain = Regex(
        """(?i)\b(?:[a-z0-9_](?:[a-z0-9_-]*[a-z0-9_])?\.)+(?:xn--[a-z0-9-]+|[a-z]{2,24})\b""",
    )
    private val fileSuffixes = setOf(
        "so", "json", "kt", "java", "toml", "conf", "log",
        "dat", "txt", "yaml", "ovpn", "aar", "apk", "zip",
    )
    private val codePrefixes = listOf(
        "java.", "javax.", "kotlin.", "kotlinx.",
        "android.", "androidx.", "dev.vexa.", "dev.cluvex.", // cluvex: legacy package in old logs
    )

    fun redact(text: String): String {
        var out = text
        // Whole share links first: they embed host, port and secret.
        out = shareLink.replace(out) { m -> "${m.groupValues[1]}://$REDACTED" }
        out = credentialUrl.replace(out) { m -> "${m.groupValues[1]}$REDACTED@" }
        out = authHeader.replace(out) { m -> "${m.groupValues[1]}: $REDACTED" }
        out = hostPair.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}$REDACTED" }
        out = bearer.replace(out, "Bearer $REDACTED")
        out = secretPair.replace(out) { m -> "${m.groupValues[1]}$REDACTED" }
        out = uuid.replace(out, REDACTED)
        out = email.replace(out, REDACTED)
        out = domain.replace(out) { m ->
            val v = m.value
            val isFile = v.substringAfterLast('.').lowercase() in fileSuffixes
            val isCode = codePrefixes.any { v.startsWith(it) }
            if (isFile || isCode) v else REDACTED
        }
        out = ipv4.replace(out) { m ->
            if (m.value == "127.0.0.1" || m.value == "0.0.0.0") m.value else REDACTED
        }
        out = ipv6.replace(out) { m -> if (m.value == "::1") m.value else REDACTED }
        out = longToken.replace(out, REDACTED)
        return out
    }

    /**
     * Plain-language report: what happened (error/warning counts and
     * the most recent error lines), then the redacted log tail for
     * whoever helps the user. [lines] are rendered LogBus lines.
     */
    fun build(lines: List<String>, appVersion: String, labels: Labels): String {
        val tail = lines.takeLast(MAX_LINES)
        val errors = tail.filter { it.contains(" E/") || it.contains(" F/") }
        val warnings = tail.count { it.contains(" W/") }
        return buildString {
            appendLine(labels.title)
            appendLine("${labels.version}: $appVersion")
            appendLine(labels.summary.replace("%1\$d", errors.size.toString()).replace("%2\$d", warnings.toString()))
            appendLine()
            appendLine(labels.recentErrors)
            if (errors.isEmpty()) {
                appendLine(labels.noErrors)
            } else {
                errors.takeLast(MAX_ERROR_LINES).forEach { appendLine(redact(it)) }
            }
            appendLine()
            appendLine(labels.logTail)
            tail.forEach { appendLine(redact(it)) }
            appendLine()
            append(labels.redactionNote)
        }
    }

    /** Convenience: report straight from the live log. */
    fun fromLogBus(appVersion: String, labels: Labels): String =
        build(LogBus.recent(MAX_LINES), appVersion, labels)
}
