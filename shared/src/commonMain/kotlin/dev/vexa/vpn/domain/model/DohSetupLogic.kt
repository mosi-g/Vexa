package dev.vexa.vpn.domain.model

/**
 * When the mandatory DoH setup counts as done.
 *
 * The popup and the "Setup needed" entry key off
 * [AppSettings.dohSetupDone]. That flag used to be set only by the
 * Finish button at the bottom of the setup page, and only after a
 * test run in the same session -- so a user who tested fine,
 * picked their routes and left without finding Finish got the
 * popup again forever. Setup now completes itself: a successful
 * test or any route choice records it, and installs that already
 * show evidence of a finished setup (a remembered provider, the
 * core-download switch changed away from its default, or a legacy
 * subscription/account DoH switch left on by an older build) are
 * migrated on read.
 */
object DohSetupLogic {

    /**
     * Resolve the stored flag against evidence of a setup that
     * already happened. [storedFlag] is null when the key was
     * never written (installs from before the setup page, or a
     * fresh install). A fresh install has default routes and no
     * remembered provider, so it still sees the popup once; an
     * upgraded install that already configured routes or
     * connected through a provider does not.
     */
    fun resolveSetupDone(
        storedFlag: Boolean?,
        lastProvider: String?,
        routing: DohRouting,
        routeOverAether: Boolean,
        // A subscription/account DoH switch an older build stored
        // as on. Those routes no longer exist, but choosing one
        // back then still proves the setup page was visited.
        legacyRouteChosen: Boolean = false,
    ): Boolean {
        if (storedFlag == true) return true
        if (!lastProvider.isNullOrBlank()) return true
        return routing != DohRouting() || routeOverAether || legacyRouteChosen
    }

    /** The mandatory popup: only until setup is done, and never
     *  over the setup page itself. */
    fun shouldShowPopup(setupDone: Boolean, onSetupPage: Boolean): Boolean =
        !setupDone && !onSetupPage

    /**
     * The Finish button: after a pass or a failure (a clear way
     * out when every provider fails on this connection), when a
     * provider already answered in an earlier session, or when
     * this build has no test to run at all.
     */
    fun finishEnabled(
        testOk: Boolean,
        testFailed: Boolean,
        storeAvailable: Boolean,
        lastProvider: String?,
    ): Boolean =
        testOk || testFailed || !storeAvailable || !lastProvider.isNullOrBlank()
}
