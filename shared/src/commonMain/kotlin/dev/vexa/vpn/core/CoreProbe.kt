package dev.vexa.vpn.core

import kotlin.concurrent.Volatile

object CoreProbe {
    @Volatile
    var measureDelay: (url: String) -> Long = { -1L }

    data class DelayOutcome(val ms: Long, val error: String?) {
        val ok: Boolean get() = ms > 0
    }

    @Volatile
    var measureDelayDetailed: (url: String) -> DelayOutcome = { DelayOutcome(measureDelay(it), null) }

    /**
     * Real-delay probe of a standalone outbound config in a
     * temporary core process. [timeoutMs] bounds each GET attempt
     * inside the probe (two attempts share the process: the first
     * warms the tunnel/DNS, the reported number is the faster).
     * Callers probing a cold UDP tunnel over a carrier must pass a
     * budget that fits handshake + DNS + TLS; the old fixed 8s
     * socket timeout was shorter than sing-box's 10s DNS deadline,
     * so a slow-but-working server read as Timeout.
     */
    @Volatile
    var measureOutboundDelay:
        (configJson: String, url: String, timeoutMs: Int, attempts: Int) -> Long =
        { _, _, _, _ -> -1L }
}
