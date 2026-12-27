package dev.cluvex.zedsecure.platform

// hide.me is not available on iOS yet (IosPlanner refuses the
// profile); the REST dial itself is JVM-only for now.
internal actual suspend fun hideMeRestPost(
    hostname: String,
    port: Int,
    action: String,
    jsonBody: String,
    socksPort: Int?,
): HttpTextResponse = throw IllegalStateException("hide.me is not available on iOS yet")
