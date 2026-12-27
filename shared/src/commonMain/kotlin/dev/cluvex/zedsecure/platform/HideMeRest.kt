package dev.cluvex.zedsecure.platform

/**
 * POST to a hide.me server's dynamic-WireGuard REST endpoint
 * (https://<hostname>:<port>/v1.0.0/<action>). That endpoint does
 * not chain to a public CA: it uses hide.me's own root CA over
 * TLS 1.3, so the platform implementation pins the bundled
 * Hide.Me Root CA and requires a hideservers.net hostname —
 * never trust-all. [socksPort] routes the dial through the local
 * SOCKS5 of an already-running engine (bootstrap when the direct
 * path is filtered); null dials direct.
 *
 * Transport failures throw; HTTP answers come back as a response
 * so the caller can tell "server refused" from "unreachable".
 */
internal expect suspend fun hideMeRestPost(
    hostname: String,
    port: Int,
    action: String,
    jsonBody: String,
    socksPort: Int?,
): HttpTextResponse
