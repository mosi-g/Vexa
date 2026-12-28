package dev.cluvex.zedsecure.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ErrorReportDomainTest {
    @Test
    fun hidesServerDetails() {
        val out = ErrorReport.redact(
            """
            dial tcp my-server.example.com:443: timeout
            sni=cdn.myhost.ir path=/secretpath
            Authorization: Basic dXNlcjpwYXNz
            java.net.SocketTimeoutException in libxray.so
            """.trimIndent(),
        )
        listOf("my-server", "myhost", "secretpath", "dXNlcjpwYXNz")
            .forEach { assertFalse(out.contains(it), "leaked: $it") }
        assertTrue(out.contains("java.net.SocketTimeoutException"))
        assertTrue(out.contains("libxray.so"))
    }
}
