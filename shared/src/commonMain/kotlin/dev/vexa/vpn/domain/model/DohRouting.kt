package dev.vexa.vpn.domain.model

import kotlinx.serialization.Serializable

/**
 * The Relay-style DNS-over-HTTPS pinned path (resolve the real
 * address over DoH, pin it, TLS still verifies the original host
 * name) exists for core downloads only.
 *
 * Product decision: subscriptions and account traffic never use
 * DoH; they connect directly, or over Aether when their section
 * switch is on (see AetherRouting). Earlier builds let the user
 * route those through DoH;
 * those switches are gone and their stored values are ignored,
 * so an old "on" can never pin that traffic again. Only
 * [AppSettings.dohRouteCores] remains.
 */
@Serializable
data class DohRouting(
    val cores: Boolean = true,
)

/**
 * Process-wide view of the user's DoH choice, synced from
 * AppSettings whenever settings load or change. The default
 * matches [DohRouting] so a background job that runs before any
 * UI sync keeps the safe default (core downloads on).
 */
object DohRoutingState {
    @Volatile
    var current: DohRouting = DohRouting()
        private set

    /** Name of the DoH provider that last connected, if any. */
    @Volatile
    var lastProvider: String? = null

    /** Global over-Aether switch from the setup page. */
    @Volatile
    var overAether: Boolean = false
        private set

    fun update(routing: DohRouting, overAether: Boolean = this.overAether) {
        current = routing
        this.overAether = overAether
    }
}
