package dev.vexa.vpn.crypto

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why sealing/opening at-rest data failed; shown to the user verbatim-ish. */
enum class SealFailureKind { Seal, Open, Migration, Write }

/**
 * One user-visible seal failure. [detail] is a storage key or file
 * label only — never a secret value.
 */
data class SealFailure(val kind: SealFailureKind, val detail: String, val atMs: Long)

/**
 * Central, explicit surfacing for Keystore seal failures.
 *
 * Sealing is fail-closed: there is no plaintext or obfuscation
 * fallback anywhere. Every failure is reported here so the UI can
 * show it (MainActivity dialog) instead of the value silently
 * landing on disk in a weaker form, and callers additionally log it.
 * Only the latest failure is kept; [count] tracks how many happened
 * this process so a sweep that fails on many keys is not mistaken
 * for a single bad key.
 */
object SealAlerts {
    private val _latest = MutableStateFlow<SealFailure?>(null)
    val latest: StateFlow<SealFailure?> = _latest.asStateFlow()

    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count.asStateFlow()

    fun report(kind: SealFailureKind, detail: String) {
        _count.value += 1
        _latest.value = SealFailure(kind, detail, dev.vexa.vpn.platform.currentTimeMillis())
    }

    fun dismiss() {
        _latest.value = null
    }
}

/** Thrown when a value cannot be sealed/opened. Never caught into a weaker form. */
class SealException(message: String, cause: Throwable? = null) : Exception(message, cause)
