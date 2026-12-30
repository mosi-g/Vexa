package dev.vexa.vpn.ui.cores

import dev.vexa.vpn.domain.config.ProfileSource
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.domain.cores.CoreId
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.RunMode

/**
 * Which downloadable cores the active profile needs, in gate order
 * (engine core first, then the Xray front, then the TUN bridge).
 * Mirrors StartPlanner.coreGateFailure on Android: the home banner and
 * the connect gate must agree, or the UI would promise a connection
 * the gate then refuses (or warn about a core nothing needs).
 *
 * Chain/auto-select profiles resolve their members at connect time;
 * for them only the always-needed front/TUN cores are listed here and
 * each hop still gates itself when it starts.
 */
object RequiredCores {

    fun of(profile: VpnProfile?, settings: AppSettings): List<String> {
        if (profile == null) return emptyList()
        val needed = mutableListOf<String>()
        fun add(id: CoreId) {
            if (id.wireName !in needed) needed += id.wireName
        }
        when {
            profile.isRakhsh -> {
                add(CoreId.RAKHSH); add(CoreId.XRAY)
            }
            profile.isPsiphon -> {
                add(CoreId.PSIPHON); add(CoreId.XRAY)
                if (profile.psiphonSettings()?.overAether == true) add(CoreId.AETHER)
            }
            profile.isDnsTunnel -> {
                val engine = profile.dnsTunnelSettings()?.engine?.trim()?.lowercase()
                if (profile.dnsTunnelSettings()?.isDohOnly == true) {
                    add(CoreId.XRAY)
                } else {
                    add(
                        if (engine in setOf("cottendns", "cotten", "cotton", "cottondns")) {
                            CoreId.COTTENDNS
                        } else {
                            CoreId.DNSTT
                        },
                    )
                    add(CoreId.XRAY)
                }
            }
            profile.isMasterDns -> {
                add(CoreId.MASTERDNS); add(CoreId.XRAY)
            }
            profile.isOpenConnect -> {
                add(CoreId.OPENCONNECT); add(CoreId.XRAY)
            }
            profile.ikev2Settings() != null -> {
                // System IKEv2 needs no core; the sing-box path does.
                if (profile.ikev2OnSingBox) {
                    add(CoreId.SINGBOX); add(CoreId.XRAY)
                }
            }
            profile.isTor -> {
                add(CoreId.TOR); add(CoreId.XRAY)
                if (profile.torSettings()?.overAether == true) add(CoreId.AETHER)
            }
            profile.isSingBoxConfig -> add(CoreId.SINGBOX)
            // A sing-box fragment runs inside an Xray config with a
            // sing-box sidecar process: both cores must exist.
            profile.isSingBox -> {
                add(CoreId.SINGBOX); add(CoreId.XRAY)
            }
            profile.isAether -> {
                add(CoreId.AETHER); add(CoreId.XRAY)
            }
            profile.isLantern -> {
                add(CoreId.LANTERN); add(CoreId.XRAY)
            }
            profile.isGeph -> {
                add(CoreId.GEPH); add(CoreId.XRAY)
            }
            profile.source is ProfileSource.Ssh -> add(CoreId.XRAY)
            profile.isAutoSelect || profile.isProxyChain || profile.isCrossChain ->
                add(CoreId.XRAY)
            else -> add(CoreId.XRAY)
        }
        // The TUN bridge: hev carries it (zeptun is an optional first
        // try with hev fallback, so hev is the one that must exist).
        // Proxy-only mode has no TUN and needs neither.
        if (settings.runMode == RunMode.Vpn) add(CoreId.HEV)
        return needed
    }
}
