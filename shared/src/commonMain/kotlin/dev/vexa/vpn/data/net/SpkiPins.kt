package dev.vexa.vpn.data.net

/**
 * SPKI pinning for the few fixed, sensitive destinations the app
 * itself chooses (update check, DoH presets). User-entered hosts
 * are never pinned: their certificates rotate outside our control
 * and pinning them would break working configs.
 *
 * Wiring is live, pins are deliberately EMPTY (inactive): a pin
 * value that was not verified against the live service from a
 * trusted network is worse than no pin, because a wrong/rotated
 * pin bricks the connection. The consumers already enforce
 * [verify] on the raw TLS paths that bypass the platform stack
 * (DohPinnedDownloader, SocksHttp, DNS-over-TLS — see
 * SpkiPinCheck), and the platform stack is covered by mirroring
 * the same set into network_security_config.xml <pin-set>.
 * Activating is therefore only recording verified values:
 *
 *  1. From a trusted network (NOT behind a TLS-intercepting
 *     proxy — the leaf must be the service's own, issued by a
 *     public CA), for each host take the leaf SPKI as primary
 *     and the issuing CA SPKI as backup:
 *
 *       openssl s_client -connect HOST:443 -servername HOST \
 *         -showcerts </dev/null   # leaf first, then chain
 *       # per certificate:
 *       openssl x509 -pubkey -noout | openssl pkey -pubin \
 *         -outform der | openssl dgst -sha256 -binary | \
 *         openssl enc -base64
 *
 *  2. Put both pins in [PINS], set [EXPIRY] (<= 12 months out),
 *     and mirror the identical pins + expiration into
 *     network_security_config.xml.
 *  3. Rotate before expiry; the backup (CA) pin keeps the app
 *     working across leaf renewals in between.
 */
object SpkiPins {

    /** host -> base64 SHA-256 SPKI pins (primary + backup). */
    val PINS: Map<String, List<String>> = emptyMap()

    /** ISO date (yyyy-MM-dd) after which pins stop enforcing; "" = unset. */
    const val EXPIRY: String = ""

    /** Hosts eligible for pinning once verified pins exist. */
    val PINNABLE_HOSTS: Set<String> = setOf(
        "api.github.com",
        "cloudflare-dns.com",
        "dns.google",
    )

    private val PIN_SHAPE = Regex("[A-Za-z0-9+/]{43}=")

    fun isWellFormedPin(pin: String): Boolean = PIN_SHAPE.matches(pin.trim())

    /**
     * A pin set is only safe to ship with at least two well-formed
     * pins (primary + backup) for a pinnable host; anything less
     * stays disabled so a single key rotation cannot brick users.
     */
    fun isShippable(host: String, pins: List<String>): Boolean =
        host.lowercase() in PINNABLE_HOSTS &&
            pins.size >= 2 &&
            pins.all { isWellFormedPin(it) } &&
            pins.distinct().size == pins.size

    fun pinsFor(host: String): List<String> =
        PINS[host.lowercase()]?.takeIf { isShippable(host, it) } ?: emptyList()

    /**
     * True when the connection may proceed: no active pins for
     * [host] (unpinned host, unshippable set, or past [EXPIRY]),
     * or at least one presented SPKI (leaf or chain, base64
     * SHA-256) matches a pin. Fail-closed only once real pins
     * ship; [todayIso] is yyyy-MM-dd, compared lexicographically.
     */
    fun verify(
        host: String,
        presentedSpkiBase64: Collection<String>,
        todayIso: String,
        pins: Map<String, List<String>> = PINS,
        expiry: String = EXPIRY,
    ): Boolean {
        if (expiry.isNotEmpty() && todayIso > expiry) return true
        val active = pins[host.lowercase()]
            ?.takeIf { isShippable(host, it) } ?: return true
        return presentedSpkiBase64.any { it.trim() in active }
    }
}
