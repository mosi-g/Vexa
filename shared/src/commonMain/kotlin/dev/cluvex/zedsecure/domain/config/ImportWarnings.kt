package dev.cluvex.zedsecure.domain.config

/**
 * The import-time warnings that need an explicit user confirmation
 * before anything is saved or downloaded: a config that turns off
 * TLS certificate verification, an unencrypted `http://`
 * subscription download, and raw-config leak risks (including an
 * open local proxy inbound). There is deliberately no setting to
 * turn these warnings off.
 */
data class ImportWarningSet(
    val insecureTls: Boolean = false,
    val cleartextSubscription: Boolean = false,
    val leakRisks: List<RawConfigLeak.Risk> = emptyList(),
) {
    val isEmpty: Boolean get() = !insecureTls && !cleartextSubscription && leakRisks.isEmpty()

    /** This set minus the kinds the user already confirmed for a subscription. */
    fun minusConfirmed(
        insecureTlsConfirmed: Boolean,
        cleartextConfirmed: Boolean,
        rawLeakConfirmed: Boolean,
    ): ImportWarningSet = ImportWarningSet(
        insecureTls = insecureTls && !insecureTlsConfirmed,
        cleartextSubscription = cleartextSubscription && !cleartextConfirmed,
        leakRisks = if (rawLeakConfirmed) emptyList() else leakRisks,
    )

    operator fun plus(other: ImportWarningSet): ImportWarningSet = ImportWarningSet(
        insecureTls = insecureTls || other.insecureTls,
        cleartextSubscription = cleartextSubscription || other.cleartextSubscription,
        leakRisks = (leakRisks + other.leakRisks).distinct(),
    )
}

object ImportWarnings {
    private val URL_IN_TEXT = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val SCHEME_IN_TEXT = Regex("""(?<![A-Za-z0-9+.-])([A-Za-z][A-Za-z0-9+.-]*)://""")

    fun isCleartextHttp(url: String): Boolean =
        url.trim().startsWith("http://", ignoreCase = true)

    /**
     * Warnings for text about to go through the general import path
     * (manual link, QR scan, clipboard, file/ZIP entry, deep link).
     * An `http://` URL that the import would fetch as a subscription
     * — the whole text, or the only URL in prose with no config
     * link beside it — needs confirmation before the download.
     */
    fun forImportText(text: String): ImportWarningSet = ImportWarningSet(
        insecureTls = InsecureTls.found(text),
        cleartextSubscription = cleartextSubscriptionUrlIn(text) != null,
        leakRisks = RawConfigLeak.analyzeImportText(text),
    )

    /** Warnings in a fetched subscription body (never the URL itself). */
    fun forFetchedBody(body: String): ImportWarningSet = ImportWarningSet(
        insecureTls = InsecureTls.found(body),
        leakRisks = RawConfigLeak.analyzeImportText(body),
    )

    fun forSubscriptionUrl(url: String): ImportWarningSet =
        ImportWarningSet(cleartextSubscription = isCleartextHttp(url))

    /**
     * The `http://` subscription URL [text] would be fetched from,
     * mirroring the repository: the whole text is one URL, or it
     * holds exactly one URL and no config link of its own.
     */
    fun cleartextSubscriptionUrlIn(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.any { it.isWhitespace() }) {
            return trimmed.takeIf { isCleartextHttp(it) }
        }
        val urls = URL_IN_TEXT.findAll(trimmed)
            .map { it.value.trimEnd('.', ',', ';', ')', ']', '}') }
            .distinct().toList()
        if (urls.size != 1 || !isCleartextHttp(urls.single())) return null
        val hasConfigLink = SCHEME_IN_TEXT.findAll(trimmed)
            .any { it.groupValues[1].lowercase() !in setOf("http", "https") }
        return if (hasConfigLink) null else urls.single()
    }
}
