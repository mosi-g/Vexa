package dev.cluvex.zedsecure.domain.power

object PowerPolicy {
    data class Cadence(

        val tickMs: Long,

        val notifySeconds: Int,

        val autoPollSeconds: Int,
    )

    /**
     * Stats-loop cadence. The 1s tick only earns its wakeups while the
     * user can actually see the numbers (screen on AND app in the
     * foreground). Screen on but app backgrounded still updates the
     * notification, just every 5s instead of every second; screen off
     * keeps the slow cadence it already had. [appForeground] defaults
     * to true so callers that cannot know keep the old behavior.
     */
    fun cadence(screenOn: Boolean, appForeground: Boolean = true): Cadence = when {
        !screenOn -> Cadence(tickMs = 10_000L, notifySeconds = 30, autoPollSeconds = 45)
        appForeground -> Cadence(tickMs = 1_000L, notifySeconds = 1, autoPollSeconds = 3)
        else -> Cadence(tickMs = 5_000L, notifySeconds = 5, autoPollSeconds = 10)
    }
}
