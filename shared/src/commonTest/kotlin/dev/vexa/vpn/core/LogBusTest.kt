package dev.vexa.vpn.core

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogBusTest {

    @BeforeTest
    fun setUp() {
        LogBus.clear()
    }

    @AfterTest
    fun tearDown() {
        LogBus.clear()
    }

    @Test
    fun unwatchedLinesAreBufferedUntilRead() {
        LogBus.append("I/App: first")
        LogBus.append("I/App: second")
        // Nobody is watching: lines sit in the buffer instead of
        // republishing the whole list per line.
        assertTrue(LogBus.entries.value.isEmpty())
        val recent = LogBus.recent(10)
        assertEquals(2, recent.size)
        assertTrue(recent[0].endsWith("I/App: first"))
        assertTrue(recent[1].endsWith("I/App: second"))
        // Reading flushed the buffer into the published list.
        assertEquals(2, LogBus.entries.value.size)
    }

    @Test
    fun attachFlushesAndWatchedLinesPublishImmediately() {
        LogBus.append("I/App: buffered")
        LogBus.attach()
        try {
            assertEquals(1, LogBus.entries.value.size)
            LogBus.append("I/App: live")
            assertEquals(2, LogBus.entries.value.size)
            assertEquals("live", LogBus.entries.value.last().text)
        } finally {
            LogBus.detach()
        }
    }

    @Test
    fun storedLinesAreScrubbedOnSave() {
        LogBus.append("I/App: connect vless://uuid@host.example.com:443 password=hunter2 ip 203.0.113.7")
        val stored = LogBus.recent(10).single()
        assertTrue("hunter2" !in stored)
        assertTrue("203.0.113.7" !in stored)
        assertTrue("host.example.com" !in stored)
    }

    @Test
    fun clearDropsBufferedLinesToo() {
        LogBus.append("I/App: gone")
        LogBus.clear()
        assertTrue(LogBus.recent(10).isEmpty())
        assertTrue(LogBus.entries.value.isEmpty())
    }

    @Test
    fun outOfOrderBatchMergesByTime() {
        LogBus.add(
            listOf(
                LogEntry(time = 300, source = LogSource.App, level = 'I', text = "third"),
                LogEntry(time = 100, source = LogSource.App, level = 'I', text = "first"),
            ),
        )
        LogBus.add(listOf(LogEntry(time = 200, source = LogSource.App, level = 'I', text = "second")))
        assertEquals(
            listOf("first", "second", "third"),
            LogBus.recent(10).map { it.substringAfterLast(": ") },
        )
    }

    @Test
    fun capacityTrimsOldestEntries() {
        LogBus.add(
            (0 until 4_000).map { i ->
                LogEntry(time = i.toLong(), source = LogSource.App, level = 'I', text = "line $i")
            },
        )
        val entries = LogBus.entries.value
        assertEquals(3_000, entries.size)
        assertEquals("line 1000", entries.first().text)
        assertEquals("line 3999", entries.last().text)
    }

    @Test
    fun legacyLineParsingAndSourceMapping() {
        LogBus.append("E/XrayController: boom")
        LogBus.append("W/sing-box: careful")
        LogBus.append("plain line without a tag")
        val entries = LogBus.recent(10)
        assertEquals(3, entries.size)
        assertTrue(entries[0].endsWith("E/Xray: boom"))
        assertTrue(entries[1].endsWith("W/SingBox: careful"))
        assertTrue(entries[2].endsWith("I/App: plain line without a tag"))
    }

    @Test
    fun cleanStripsAnsiEscapes() {
        assertEquals("red", LogBus.clean("\u001B[31mred\u001B[0m"))
    }

    @Test
    fun levelInDetectsMarkers() {
        assertEquals('E', LogBus.levelIn("[ERROR] failed"))
        assertEquals('W', LogBus.levelIn("a WARN here"))
        assertEquals('D', LogBus.levelIn("[DEBUG] trace"))
        assertEquals('I', LogBus.levelIn("ordinary line"))
        assertEquals('W', LogBus.levelIn("ordinary line", fallback = 'W'))
    }
}
