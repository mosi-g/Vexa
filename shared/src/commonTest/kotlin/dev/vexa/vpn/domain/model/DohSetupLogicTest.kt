package dev.vexa.vpn.domain.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DohSetupLogicTest {

    @Test
    fun storedFlagWins() {
        assertTrue(
            DohSetupLogic.resolveSetupDone(
                storedFlag = true,
                lastProvider = null,
                routing = DohRouting(),
                routeOverAether = false,
            ),
        )
    }

    @Test
    fun freshInstallStillSeesPopupOnce() {
        // No key written, default routes, no provider yet.
        assertFalse(
            DohSetupLogic.resolveSetupDone(
                storedFlag = null,
                lastProvider = null,
                routing = DohRouting(),
                routeOverAether = false,
            ),
        )
        assertTrue(DohSetupLogic.shouldShowPopup(setupDone = false, onSetupPage = false))
    }

    @Test
    fun rememberedProviderMigratesAsDone() {
        // Tested/connected fine in an earlier version but the
        // Finish button never recorded the flag.
        assertTrue(
            DohSetupLogic.resolveSetupDone(
                storedFlag = false,
                lastProvider = "Cloudflare",
                routing = DohRouting(),
                routeOverAether = false,
            ),
        )
    }

    @Test
    fun chosenRoutesMigrateAsDone() {
        // Core-download switch moved away from its default.
        assertTrue(
            DohSetupLogic.resolveSetupDone(
                storedFlag = false,
                lastProvider = null,
                routing = DohRouting(cores = false),
                routeOverAether = false,
            ),
        )
        // A legacy subscription/account DoH switch left on by an
        // older build: no longer applied, but still proof the
        // setup page was visited, so no popup after the update.
        assertTrue(
            DohSetupLogic.resolveSetupDone(
                storedFlag = false,
                lastProvider = null,
                routing = DohRouting(),
                routeOverAether = false,
                legacyRouteChosen = true,
            ),
        )
        assertTrue(
            DohSetupLogic.resolveSetupDone(
                storedFlag = null,
                lastProvider = "  ",
                routing = DohRouting(),
                routeOverAether = true,
            ),
        )
    }

    @Test
    fun popupHiddenWhenDoneOrOnSetupPage() {
        assertFalse(DohSetupLogic.shouldShowPopup(setupDone = true, onSetupPage = false))
        assertFalse(DohSetupLogic.shouldShowPopup(setupDone = false, onSetupPage = true))
    }

    @Test
    fun finishEnabledAfterPassFailureOrKnownProvider() {
        assertTrue(DohSetupLogic.finishEnabled(true, false, true, null))
        assertTrue(DohSetupLogic.finishEnabled(false, true, true, null))
        assertTrue(DohSetupLogic.finishEnabled(false, false, false, null))
        assertTrue(DohSetupLogic.finishEnabled(false, false, true, "Cloudflare"))
        assertFalse(DohSetupLogic.finishEnabled(false, false, true, null))
    }
}
