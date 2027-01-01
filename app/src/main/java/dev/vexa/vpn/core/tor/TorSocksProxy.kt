package dev.vexa.vpn.core.tor

import android.net.LocalSocket
import android.net.LocalSocketAddress
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.Socks5ServerAuth
import dev.vexa.vpn.domain.config.LocalProxyAuth
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/**
 * The authenticated front for Tor's unix socket.
 *
 * Tor itself listens only on a unix domain socket inside the
 * app-private directory ([TorConfigBuilder] `SocksPort unix:...`),
 * so no other app can dial it at all — Android loopback TCP is
 * not isolated per app, a private filesystem socket is. The Xray
 * front cannot dial a unix socket, so this bridge listens on a
 * random loopback TCP port, demands the session's internal
 * socket token, and forwards the SOCKS5 request verbatim to Tor
 * over the unix socket. No token, no Tor: there is no no-auth
 * path and no TCP fallback if the unix socket is missing.
 */
class TorSocksProxy(
    private val unixPath: String,
    private val localAuth: LocalProxyAuth.Credentials,
) {
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "tor-socks-proxy").apply { isDaemon = true }
    }
    private val slots = Semaphore(MAX_STREAMS)
    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val openLocalSockets = ConcurrentHashMap.newKeySet<LocalSocket>()

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var running = false

    val isRunning: Boolean get() = running

    /** Binds a kernel-assigned loopback port; returns it or -1. */
    fun start(): Int {
        return try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", 0))
            server = socket
            running = true
            pool.execute { acceptLoop(socket) }
            Log.i(TAG, "authenticated Tor proxy on 127.0.0.1:${socket.localPort}")
            socket.localPort
        } catch (e: Exception) {
            Log.i(TAG, "cannot start: ${e.message}")
            stop()
            -1
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        openSockets.forEach { runCatching { it.close() } }
        openSockets.clear()
        openLocalSockets.forEach { runCatching { it.close() } }
        openLocalSockets.clear()
        pool.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                if (running) Log.i(TAG, "accept failed: ${e.message}")
                break
            }
            if (!slots.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            openSockets += client
            pool.execute {
                try {
                    handle(client)
                } catch (e: Exception) {
                    Log.i(TAG, "stream failed: ${e.message}")
                } finally {
                    openSockets -= client
                    runCatching { client.close() }
                    slots.release()
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = HANDSHAKE_TIMEOUT_MS
        val input = BufferedInputStream(client.inputStream)
        val output = client.outputStream
        if (!Socks5ServerAuth.authenticate(input, output, localAuth)) return
        // Read the SOCKS request header so it can be forwarded
        // verbatim; Tor parses it and replies itself.
        val request = readRequest(input) ?: return
        val tor = LocalSocket()
        openLocalSockets += tor
        try {
            tor.connect(
                LocalSocketAddress(unixPath, LocalSocketAddress.Namespace.FILESYSTEM),
            )
            tor.soTimeout = HANDSHAKE_TIMEOUT_MS
            // Tor expects its own greeting first.
            val torOut = tor.outputStream
            val torIn = tor.inputStream
            torOut.write(byteArrayOf(5, 1, 0))
            torOut.flush()
            val greeting = ByteArray(2)
            if (!readFully(torIn, greeting) ||
                greeting[0].toInt() != 5 || greeting[1].toInt() != 0
            ) {
                return
            }
            torOut.write(request)
            torOut.flush()
            client.soTimeout = 0
            tor.soTimeout = 0
            pumpBothWays(client, input, output, tor)
        } finally {
            openLocalSockets -= tor
            runCatching { tor.close() }
        }
    }

    /** VER CMD RSV ATYP DST.ADDR DST.PORT, exactly as sent. */
    private fun readRequest(input: InputStream): ByteArray? {
        val head = ByteArray(4)
        if (!readFully(input, head)) return null
        if (head[0].toInt() != 5) return null
        val addressLength = when (head[3].toInt() and 0xFF) {
            1 -> 4
            4 -> 16
            3 -> input.read().takeIf { it > 0 } ?: return null
            else -> return null
        }
        val rest = ByteArray(addressLength + 2)
        if (!readFully(input, rest)) return null
        return if ((head[3].toInt() and 0xFF) == 3) {
            head + byteArrayOf(addressLength.toByte()) + rest
        } else {
            head + rest
        }
    }

    private fun pumpBothWays(
        client: Socket,
        clientInput: InputStream,
        clientOutput: OutputStream,
        tor: LocalSocket,
    ) {
        val upstream = Thread {
            runCatching {
                copy(clientInput, tor.outputStream)
                runCatching { tor.shutdownOutput() }
            }
        }.apply { isDaemon = true; start() }
        runCatching {
            copy(tor.inputStream, clientOutput)
            runCatching { client.shutdownOutput() }
        }
        runCatching { upstream.join(JOIN_TIMEOUT_MS) }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return
            output.write(buffer, 0, read)
            output.flush()
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private companion object {
        const val TAG = "TorProxy"
        const val MAX_STREAMS = 128
        const val HANDSHAKE_TIMEOUT_MS = 20_000
        const val JOIN_TIMEOUT_MS = 5_000L
    }
}
