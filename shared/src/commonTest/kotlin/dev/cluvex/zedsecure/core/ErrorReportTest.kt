package dev.cluvex.zedsecure.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ErrorReportTest {
    @Test
    fun redactsSecretsIpsAndLinks() {
        val raw = """
            dial vless://11111111-2222-3333-4444-555555555555@203.0.113.7:443?security=reality#srv
            https://user:passw0rd@sub.example.com/path?token=abc123
            password=hunter2 api_key: sk-live-1234567890
            Authorization: Bearer abcdef123456
            exit ip 198.51.100.23 via 127.0.0.1 mail me@example.com
        """.trimIndent()
        val out = ErrorReport.redact(raw)
        listOf(
            "11111111-2222", "203.0.113.7", "passw0rd", "sub.example.com",
            "hunter2", "sk-live", "abcdef123456", "198.51.100.23", "me@example.com",
        ).forEach { assertFalse(out.contains(it), "leaked: $it in $out") }
        assertTrue(out.contains("127.0.0.1"))
    }

    @Test
    fun buildSummarisesAndRedacts() {
        val labels = ErrorReport.Labels(
            title = "Report", version = "Version",
            summary = "%1\$d errors, %2\$d warnings",
            recentErrors = "Recent", noErrors = "None",
            logTail = "Log", redactionNote = "Redacted.",
        )
        val out = ErrorReport.build(
            listOf(
                "10:00:00.000 I/App: started",
                "10:00:01.000 W/App: slow",
                "10:00:02.000 E/App: failed password=hunter2 at 203.0.113.7",
            ),
            appVersion = "9.0",
            labels = labels,
        )
        assertTrue(out.contains("1 errors, 1 warnings"))
        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("203.0.113.7"))
    }
}
