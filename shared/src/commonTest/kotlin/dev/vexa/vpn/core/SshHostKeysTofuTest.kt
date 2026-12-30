package dev.vexa.vpn.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SshHostKeysTofuTest {

    private val offered = SshHostKeys.Key("ssh-ed25519", "SHA256:offered")
    private val other = SshHostKeys.Key("ssh-ed25519", "SHA256:other")

    @Test
    fun firstConnectionNeedsConfirmation() {
        assertEquals(
            SshHostKeys.Decision.NeedsConfirmation,
            SshHostKeys.decide(emptyList(), emptyList(), offered),
        )
    }

    @Test
    fun confirmedKeyIsTrusted() {
        assertEquals(
            SshHostKeys.Decision.Trusted,
            SshHostKeys.decide(emptyList(), listOf(other, offered), offered),
        )
    }

    @Test
    fun changedKeyIsRefused() {
        assertEquals(
            SshHostKeys.Decision.Changed,
            SshHostKeys.decide(emptyList(), listOf(other), offered),
        )
    }

    @Test
    fun pinDecidesWithoutPrompt() {
        assertEquals(
            SshHostKeys.Decision.Trusted,
            SshHostKeys.decide(listOf(offered.fingerprint), emptyList(), offered),
        )
        assertEquals(
            SshHostKeys.Decision.PinMismatch,
            SshHostKeys.decide(listOf(other.fingerprint), listOf(offered), offered),
        )
    }

    @Test
    fun confirmationAnswerReachesTheWaiter() {
        var accepted: Boolean? = null
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            accepted = SshHostKeys.awaitConfirmation("host.example:22", offered)
        }
        assertEquals("host.example:22", SshHostKeys.pending.value?.place)
        assertEquals(offered, SshHostKeys.pending.value?.key)
        SshHostKeys.answerPending(true)
        assertTrue(job.isCompleted)
        assertEquals(true, accepted)
        assertNull(SshHostKeys.pending.value)
    }

    @Test
    fun decliningAndCancellingBothRefuse() {
        var accepted: Boolean? = null
        CoroutineScope(Dispatchers.Unconfined).launch {
            accepted = SshHostKeys.awaitConfirmation("a.example:22", offered)
        }
        SshHostKeys.answerPending(false)
        assertEquals(false, accepted)
        assertNull(SshHostKeys.pending.value)

        // A timed-out prompt leaves the queue, so a late tap has
        // nothing to trust.
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            SshHostKeys.awaitConfirmation("b.example:22", offered)
        }
        assertEquals("b.example:22", SshHostKeys.pending.value?.place)
        job.cancel()
        assertNull(SshHostKeys.pending.value)
    }

    @Test
    fun promptsQueueOneAtATime() {
        val answers = mutableListOf<Boolean>()
        CoroutineScope(Dispatchers.Unconfined).launch {
            answers += SshHostKeys.awaitConfirmation("a.example:22", offered)
        }
        CoroutineScope(Dispatchers.Unconfined).launch {
            answers += SshHostKeys.awaitConfirmation("b.example:22", other)
        }
        assertEquals("a.example:22", SshHostKeys.pending.value?.place)
        SshHostKeys.answerPending(true)
        assertEquals("b.example:22", SshHostKeys.pending.value?.place)
        SshHostKeys.answerPending(false)
        assertEquals(listOf(true, false), answers)
        assertNull(SshHostKeys.pending.value)
    }
}
