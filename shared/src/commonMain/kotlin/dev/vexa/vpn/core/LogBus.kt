package dev.vexa.vpn.core

import dev.vexa.vpn.platform.Guard
import dev.vexa.vpn.platform.currentTimeMillis
import dev.vexa.vpn.platform.localOffsetMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class LogSource { Xray, SingBox, Tor, Psiphon, Lantern, DnsTunnel, MasterDns, Ssh, OpenConnect, Ikev2, Aether, Tun, App }

data class LogEntry(val time: Long, val source: LogSource, val level: Char, val text: String)

object LogBus {
    private const val CAPACITY = 3_000

    private const val MAX_OWN_TAGS = 128

    private const val SLACK = 256

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    var source: ((active: Boolean) -> Unit)? = null

    private var watchers = 0

    // Entries added while nobody is watching the log sheet. Publishing
    // every line used to copy the whole (up to 3,000-entry) list per
    // line even with the sheet closed; now unwatched lines only append
    // here and are merged into [entries] on attach/snapshot/recent, or
    // when the buffer itself grows past the capacity slack (which also
    // bounds memory). While watched, publishing is immediate, exactly
    // as before. The only [entries] collector is the log sheet, which
    // attaches before collecting.
    private val pending = ArrayList<LogEntry>()

    private val guard = Guard()

    private val _ownTags = MutableStateFlow<Set<String>>(emptySet())
    val ownTags: StateFlow<Set<String>> = _ownTags.asStateFlow()

    private val ansi = Regex("\u001B\\[[0-9;]*[A-Za-z]")

    private val legacy = Regex("(?s)^([VDIWEF])/([^:\\s]+):?\\s?(.*)$")

    fun noteOwnTag(tag: String) {
        // Bounded: tags come from log call sites (a fixed set in
        // practice), but this set lives for the whole process and
        // must not grow without limit if a dynamic tag slips in.
        if (tag !in _ownTags.value) {
            _ownTags.update { it.cappedPlus(tag, MAX_OWN_TAGS) }
        }
    }

    fun sourceOfTag(tag: String): LogSource = when (tag) {
        "XrayController", "FrontCore", "CoreProbe", "CoreCrash", "GoLog", "xray", "Auto-select" -> LogSource.Xray
        "sing-box", "SingBoxEngine" -> LogSource.SingBox
        "Tor", "TorController" -> LogSource.Tor
        "Psiphon" -> LogSource.Psiphon
        "Lantern", "LanternController" -> LogSource.Lantern
        // "zeddns" is the legacy log-source alias from the base app.
        "DnsTunnel", "zeddns", "DesktopDns" -> LogSource.DnsTunnel
        "MasterDns", "MasterDnsController" -> LogSource.MasterDns
        "Ssh", "SSH" -> LogSource.Ssh
        "OpenConnect" -> LogSource.OpenConnect
        "Ikev2Controller", "Ikev2EventReceiver", "IKEv2" -> LogSource.Ikev2
        "Aether", "AetherController", "aether" -> LogSource.Aether
        "HevTunCore", "ZepTunCore", "tun" -> LogSource.Tun
        else -> LogSource.App
    }

    fun log(source: LogSource, level: Char, text: String, time: Long = currentTimeMillis()) {
        add(listOf(LogEntry(time, source, level, clean(text))))
    }

    fun append(line: String) {
        val m = legacy.find(line.trim())
        if (m == null) {
            log(LogSource.App, 'I', line)
            return
        }
        val (level, tag, rest) = m.destructured
        log(sourceOfTag(tag.trimEnd(':')), level.first(), rest.ifBlank { line })
    }

    fun add(newEntries: List<LogEntry>) {
        if (newEntries.isEmpty()) return
        // Scrub on save, not only on export: stored entries never
        // hold credentials, share links, IPs or hostnames, so the
        // in-app log, snapshots and error reports all start from
        // already-redacted text (same rules as ErrorReport).
        val scrubbed = newEntries.map { it.copy(text = ErrorReport.redact(clean(it.text))) }
        @Suppress("NAME_SHADOWING") val newEntries = scrubbed
        guard.locked {
            if (watchers > 0) {
                flushLocked()
                publishLocked(newEntries.sortedBy { it.time })
            } else {
                pending += newEntries
                if (pending.size > CAPACITY + SLACK) flushLocked()
            }
        }
    }

    /** Merge [pending] into the published list. Caller holds [guard]. */
    private fun flushLocked() {
        if (pending.isEmpty()) return
        val incoming = pending.sortedBy { it.time }
        pending.clear()
        publishLocked(incoming)
    }

    /** Caller holds [guard]; [incoming] is sorted by time. */
    private fun publishLocked(incoming: List<LogEntry>) {
        val prev = _entries.value
        val merged = if (prev.isEmpty() || incoming.first().time >= prev.last().time) {
            prev + incoming
        } else {
            merge(prev, incoming)
        }
        // toList(), not subList(): a subList view would keep the whole
        // pre-trim backing list alive.
        _entries.value =
            if (merged.size > CAPACITY + SLACK) merged.subList(merged.size - CAPACITY, merged.size).toList() else merged
    }

    private fun merge(a: List<LogEntry>, b: List<LogEntry>): List<LogEntry> {
        val out = ArrayList<LogEntry>(a.size + b.size)
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            when {
                j >= b.size -> out += a[i++]
                i >= a.size -> out += b[j++]
                b[j].time < a[i].time -> out += b[j++]
                else -> out += a[i++]
            }
        }
        return out
    }

    fun clean(text: String): String = ansi.replace(text, "").trimEnd()

    fun levelIn(text: String, fallback: Char = 'I'): Char {
        val t = text.uppercase()
        return when {
            "[ERROR]" in t || "[ERR]" in t || "ERROR[" in t || " ERROR " in t || "FATAL" in t || "PANIC" in t -> 'E'
            "[WARNING]" in t || "[WARN]" in t || "WARN[" in t || " WARN " in t -> 'W'
            "[DEBUG]" in t || "DEBUG[" in t || " DEBUG " in t -> 'D'
            else -> fallback
        }
    }

    fun attach() {
        val first = guard.locked {
            watchers++
            if (watchers == 1) flushLocked()
            watchers == 1
        }
        if (first) source?.invoke(true)
    }

    fun detach() {
        val last = guard.locked {
            if (watchers > 0) watchers--
            watchers == 0
        }
        if (last) source?.invoke(false)
    }

    fun clear() {
        guard.locked {
            pending.clear()
            _entries.value = emptyList()
        }
    }

    fun render(entry: LogEntry): String = "${clock(entry.time)} ${entry.level}/${entry.source.name}: ${entry.text}"

    fun clock(time: Long): String {
        val local = time + localOffsetMillis(time)
        val day = ((local % 86_400_000L) + 86_400_000L) % 86_400_000L
        val h = day / 3_600_000L
        val m = day / 60_000L % 60
        val s = day / 1_000L % 60
        val ms = day % 1_000L
        return "${pad(h)}:${pad(m)}:${pad(s)}.${ms.toString().padStart(3, '0')}"
    }

    private fun pad(v: Long): String = v.toString().padStart(2, '0')

    fun snapshot(): String = published().joinToString("\n") { render(it) }

    fun recent(count: Int): List<String> = published().takeLast(count).map { render(it) }

    /** The published list, flushing any unwatched buffer first. */
    private fun published(): List<LogEntry> = guard.locked {
        flushLocked()
        _entries.value
    }
}
