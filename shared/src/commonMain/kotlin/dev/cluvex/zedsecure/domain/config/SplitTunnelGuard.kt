package dev.cluvex.zedsecure.domain.config

import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.domain.model.RulesetItem

/**
 * Fail-closed decisions for split tunnelling.
 *
 * Two different things both end with traffic leaving outside the
 * main tunnel, and they must never be confused:
 *
 *  - EXPLICIT bypass: the user deliberately chose it -- a routing
 *    rule whose outbound is `direct`, the per-app "all except
 *    selected" list, a bypass-LAN/Iran preset. Those keep working
 *    exactly as configured.
 *  - FAILURE fallback: a split selection (a rule pointing at one
 *    specific profile / auto group, or the per-app "only selected
 *    apps" list) cannot be honoured because the profile is gone,
 *    unbuildable, the group is empty, or the engine died. Falling
 *    back to `direct` -- or silently to a different exit -- would
 *    leak exactly the traffic the user singled out, so failure
 *    always resolves to BLOCKED, never to direct.
 *
 * This object is the single place that distinction is decided, so
 * the Xray builder, the TUN builders and the kill-switch hold all
 * agree, and so the decision can be unit-tested without Android.
 */
object SplitTunnelGuard {

    /** Outbound tags a rule may name directly. `direct` here is
     * always an explicit user choice, never a fallback. */
    val BUILTIN_RULE_TAGS = setOf(
        RulesetItem.OUTBOUND_PROXY,
        RulesetItem.OUTBOUND_DIRECT,
        RulesetItem.OUTBOUND_BLOCK,
    )

    /**
     * The outbound tag a routing rule is emitted with.
     *
     * [builtTag] is the emitted tag of the rule's own outbound when
     * that outbound was actually built (the named profile resolved
     * and the core can build it, or the auto group has members);
     * null when it was not. A rule naming a specific config that
     * cannot be built is BLOCKED: it must not fall back to the main
     * proxy exit, and never to direct.
     */
    fun ruleOutboundTag(ruleTag: String, builtTag: String?): String = when {
        ruleTag in BUILTIN_RULE_TAGS -> ruleTag
        builtTag != null -> builtTag
        else -> RulesetItem.OUTBOUND_BLOCK
    }

    /** True only for a rule the user explicitly pointed at direct. */
    fun isExplicitDirect(ruleTag: String): Boolean =
        ruleTag == RulesetItem.OUTBOUND_DIRECT

    /**
     * True when a per-app split selection is active: "only selected
     * apps" with a non-empty list. Those apps were singled out to
     * exit through the tunnel while everything else intentionally
     * stays direct, so an engine failure must hold (block) them
     * instead of quietly letting them out direct. The bypass mode
     * is an explicit-direct choice and does not arm the hold on its
     * own; the kill switch still covers it when enabled.
     */
    fun perAppIncludeActive(settings: AppSettings): Boolean =
        settings.perAppProxyEnabled && !settings.perAppBypassMode &&
            settings.perAppPackages.isNotEmpty()

    /**
     * Whether a failed session holds traffic on a blocking TUN
     * (and retries) instead of tearing down to a direct connection.
     * Explicit user stop and proxy-only sessions never hold.
     */
    fun holdOnFailure(
        userStop: Boolean,
        sessionIntent: Boolean,
        proxyOnly: Boolean,
        killSwitchEnabled: Boolean,
        chainSession: Boolean,
        splitIncludeSession: Boolean,
    ): Boolean =
        !userStop && sessionIntent && !proxyOnly &&
            (killSwitchEnabled || chainSession || splitIncludeSession)

    /**
     * Whether an allow-list TUN builder must add this app itself as
     * the sole allowed application. Android treats a builder with
     * NO successfully-added allowed application as "every app may
     * use the VPN", so when every selected package failed to add
     * (uninstalled, renamed, only-self selected) the split
     * selection would silently widen to all apps. Adding self
     * keeps it fail-closed: no user app enters the tunnel.
     */
    fun needsSelfOnlyFallback(appliedAllowedCount: Int): Boolean =
        appliedAllowedCount <= 0
}
