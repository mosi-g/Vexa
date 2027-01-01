package dev.vexa.vpn.core

import dev.vexa.vpn.domain.config.LocalProxyAuth
import dev.vexa.vpn.domain.config.Socks5ServerAuth as Logic
import java.io.InputStream
import java.io.OutputStream

/**
 * Stream plumbing for [Logic]: reads the SOCKS5 greeting, demands
 * username/password, and verifies it against [expected]. Returns
 * true only on an exact match; every other outcome (no-auth-only
 * client, wrong pair, truncated stream) is a refusal the caller
 * closes on. There is no no-auth path.
 */
object Socks5ServerAuth {

    fun authenticate(
        input: InputStream,
        output: OutputStream,
        expected: LocalProxyAuth.Credentials,
    ): Boolean {
        val version = input.read()
        if (version != 5) return false
        val methodCount = input.read()
        if (methodCount < 0) return false
        val methods = ByteArray(methodCount)
        if (!readFully(input, methods)) return false
        val method = Logic.selectMethod(methods)
        output.write(byteArrayOf(5, method.toByte()))
        output.flush()
        if (method != Logic.METHOD_USER_PASS) return false
        // RFC 1929 sub-negotiation: VER(1) ULEN UNAME PLEN PASSWD.
        if (input.read() != 1) return false
        val user = readLengthPrefixed(input) ?: return false
        val pass = readLengthPrefixed(input) ?: return false
        val ok = Logic.verify(user, pass, expected)
        output.write(byteArrayOf(1, if (ok) 0 else 1))
        output.flush()
        return ok
    }

    private fun readLengthPrefixed(input: InputStream): String? {
        val length = input.read()
        if (length < 0) return null
        val bytes = ByteArray(length)
        if (!readFully(input, bytes)) return null
        return String(bytes, Charsets.UTF_8)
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
}
