package dev.vexa.vpn.core

import android.net.VpnService
import java.net.DatagramSocket
import java.net.Socket

object VpnSocketGuard {
    @Volatile
    var service: VpnService? = null

    fun protect(fd: Int): Boolean = service?.let { runCatching { it.protect(fd) }.getOrDefault(false) } ?: true

    fun protect(socket: DatagramSocket): Boolean =
        service?.let { runCatching { it.protect(socket) }.getOrDefault(false) } ?: true

    fun protect(socket: Socket): Boolean =
        service?.let { runCatching { it.protect(socket) }.getOrDefault(false) } ?: true
}
