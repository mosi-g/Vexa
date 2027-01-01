package dev.vexa.vpn.core

import dev.vexa.vpn.core.ExitVerification.Decision
import dev.vexa.vpn.core.ExitVerification.ObservedExit
import kotlin.test.Test
import kotlin.test.assertEquals

class ExitReverificationTest {

    @Test
    fun verifiedContinues() {
        assertEquals(
            ExitReverification.Action.Continue,
            ExitReverification.actionFor(
                Decision.Verified(ObservedExit("203.0.113.9", "DE")),
                attempt = 1,
            ),
        )
    }

    @Test
    fun definiteMismatchClosesImmediately() {
        assertEquals(
            ExitReverification.Action.Close,
            ExitReverification.actionFor(
                Decision.Mismatch.EqualsDirect(ObservedExit("198.51.100.7", "IR")),
                attempt = 1,
            ),
        )
        assertEquals(
            ExitReverification.Action.Close,
            ExitReverification.actionFor(
                Decision.Mismatch.Country("DE", "NL", ObservedExit("203.0.113.9", "NL")),
                attempt = 1,
            ),
        )
    }

    @Test
    fun unverifiableRetriesThenCloses() {
        val unverifiable = Decision.Unverifiable(null)
        assertEquals(
            ExitReverification.Action.Retry,
            ExitReverification.actionFor(unverifiable, attempt = 1),
        )
        assertEquals(
            ExitReverification.Action.Retry,
            ExitReverification.actionFor(
                unverifiable,
                attempt = ExitReverification.MAX_ATTEMPTS - 1,
            ),
        )
        assertEquals(
            ExitReverification.Action.Close,
            ExitReverification.actionFor(
                unverifiable,
                attempt = ExitReverification.MAX_ATTEMPTS,
            ),
        )
    }
}
