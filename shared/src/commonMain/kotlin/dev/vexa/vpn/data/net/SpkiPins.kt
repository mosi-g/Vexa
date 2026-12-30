package dev.vexa.vpn.data.net

/**
 * SPKI pinning framework for the few fixed, sensitive destinations
 * the app itself chooses (update check, DoH presets). User-entered
 * hosts are never pinned: their certificates rotate outside our
 * control and pinning them would break working configs.
 *
 * Pins are deliberately EMPTY for now: a pin value that was not
 * verified against the live service is worse than no pin, because
 * a wrong/rotated pin bricks the connection. To enable, verify
 * each pin from a trusted network, add a primary AND a backup pin
 * (next key or issuing CA), set an expiry, and mirror the same
 * set into network_security_config.xml <pin-set>. Rotation steps
 * are documented in docs/BUILD.md ("SPKI pins").
 *
 *   openssl s_client -connect HOST:443 -servername HOST </dev/null \
 *     | openssl x509 -pubkey -noout \
 *     | openssl pkey -pubin -outform der \
 *     | openssl dgst -sha256 -binary | openssl enc -base64
 */
object SpkiPins {

    /** host -> base64 SHA-256 SPKI pins (primary + backup). */
    val PINS: Map<String, List<String>> = emptyMap()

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
        host in PINNABLE_HOSTS &&
            pins.size >= 2 &&
            pins.all { isWellFormedPin(it) } &&
            pins.distinct().size == pins.size

    fun pinsFor(host: String): List<String> =
        PINS[host]?.takeIf { isShippable(host, it) } ?: emptyList()
}
