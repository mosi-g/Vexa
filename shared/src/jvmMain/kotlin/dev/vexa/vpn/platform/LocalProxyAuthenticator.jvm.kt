package dev.vexa.vpn.platform

import dev.vexa.vpn.domain.config.InternalSocketAuth
import dev.vexa.vpn.domain.config.LocalProxyAuth
import java.net.Authenticator
import java.net.PasswordAuthentication

private val LOOPBACK = setOf("127.0.0.1", "localhost", "::1", "0:0:0:0:0:0:0:1")

@Volatile private var installed = false

internal actual fun installLocalProxyAuthenticator() {
    if (installed) return
    synchronized(LOOPBACK) {
        if (installed) return
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                // Internal hops first (per-port token), then the
                // user-facing front pair.
                val credentials = InternalSocketAuth.forPort(requestingPort)
                    ?: LocalProxyAuth.current ?: return null
                if (requestingProtocol?.startsWith("SOCKS", ignoreCase = true) != true) return null
                val host = requestingHost ?: requestingSite?.hostAddress
                if (host != null && host !in LOOPBACK) return null
                return PasswordAuthentication(credentials.user, credentials.pass.toCharArray())
            }
        })
        installed = true
    }
}
