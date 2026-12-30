package dev.vexa.vpn.domain.config

import kotlinx.serialization.Serializable

@Serializable
data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val lastUpdated: Long = 0,
    val serverCount: Int = 0,

    val userAgent: String? = null,

    val upload: Long? = null,

    val download: Long? = null,

    val total: Long? = null,

    val expireAt: Long? = null,

    val title: String? = null,

    val updateIntervalHours: Int? = null,

    val preset: SubscriptionPreset = SubscriptionPreset(),

    val supportUrl: String? = null,

    val webPageUrl: String? = null,

    /** "" for a normal link subscription; otherwise the account kind (see KIND_*). */
    val kind: String = "",
    val windscribeUsername: String = "",
    val windscribePremium: Boolean = false,
    val windscribeOverAether: Boolean = false,
    // Account transport (Windscribe / Proton): "direct" (WireGuard)
    // or "aether" (WireGuard over Aether, from the Over Aether
    // section switches). A legacy "https" value from older builds
    // is never effective any more: [accountMode] maps it back to
    // WireGuard (direct, or over Aether when that flag is on) and
    // the next fetch/refresh reinstalls WireGuard profiles.
    val accountTransport: String = "",
    // Chosen Aether carrier profile id for Windscribe/Proton over-Aether;
    // blank = first Aether profile / auto-created MASQUE-HTTP3 default.
    val aetherProfileId: String = "",
    // Windscribe split-by-protocol bucket: "WireGuard" / "OpenVPN" /
    // "IKEv2"; "" = legacy single sub (adopted as the WireGuard
    // bucket on next install).
    val windscribeProtocol: String = "",

    // Import warnings the user explicitly confirmed for THIS
    // subscription (its current URL). All default false, so a
    // subscription saved before these existed — or restored from a
    // backup — fails closed on unattended auto-update until the
    // user confirms once in a manual refresh. Changing the URL
    // resets them (see ConfigRepository.editSubscription).
    val cleartextConfirmed: Boolean = false,
    val insecureTlsConfirmed: Boolean = false,
    val rawLeakConfirmed: Boolean = false,
) {
    val used: Long? get() = if (upload == null && download == null) null else (upload ?: 0L) + (download ?: 0L)
    val isWindscribe: Boolean get() = kind == KIND_WINDSCRIBE
    val isProton: Boolean get() = kind == KIND_PROTON
    val isLantern: Boolean get() = kind == KIND_LANTERN

    /** WhiteDNS panel account: [url] is the panel subscription link. */
    val isWhiteDns: Boolean get() = kind == KIND_WHITEDNS

    /** Rakhsh (mosi VPN) account: profiles carry the entry TOML in their note. */
    val isRakhsh: Boolean get() = kind == KIND_RAKHSH

    /** Geph: one geph5 account (secret sealed in the repository). */
    val isGeph: Boolean get() = kind == KIND_GEPH

    /** Amnezia: on-device WARP identity + BPB-scanned AmneziaWG profiles. */
    val isAmnezia: Boolean get() = kind == KIND_AMNEZIA


    /** Firefox VPN: Mozilla account; refresh token sealed in the repository. */
    val isFirefox: Boolean get() = kind == KIND_FIREFOX

    val isAccount: Boolean get() =
        isWindscribe || isProton || isLantern || isWhiteDns || isRakhsh ||
            isGeph || isAmnezia || isFirefox

    /** Effective account transport: see [accountTransport]. */
    val accountMode: String
        get() = when (accountTransport.lowercase()) {
            MODE_DIRECT, MODE_AETHER -> accountTransport.lowercase()
            // Legacy HTTPS-proxy installs convert back to WireGuard.
            else -> if (windscribeOverAether) MODE_AETHER else MODE_DIRECT
        }

    companion object {
        const val KIND_WINDSCRIBE = "windscribe"
        const val KIND_PROTON = "proton"
        const val KIND_LANTERN = "lantern"
        const val KIND_WHITEDNS = "whitedns"
        const val KIND_RAKHSH = "rakhsh"
        const val KIND_GEPH = "geph"
        const val KIND_AMNEZIA = "amnezia-warp"
        const val KIND_FIREFOX = "firefox"

        const val MODE_DIRECT = "direct"
        const val MODE_AETHER = "aether"
        const val MODE_HTTPS = "https"
    }
}

object SubscriptionParser {
    fun extractLinks(body: String): List<String> {
        val direct = splitLines(body)
        if (direct.isNotEmpty()) return direct

        val decoded = runCatching { ConfigParser.decodeBase64Utf8(body) }.getOrNull() ?: return emptyList()
        return splitLines(decoded)
    }

    private fun splitLines(text: String): List<String> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && ConfigParser.isSupportedLink(it) }
            .toList()
}
