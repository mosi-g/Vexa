package dev.vexa.vpn.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor

/**
 * Minimal UI: formerly multi-colour gradients. Every brush is now a flat
 * solid muted accent; the API is kept so call sites stay unchanged.
 */
object VexaGradients {
    private val accent = Color(0xFF2F6F62)
    private val accentDark = Color(0xFF7FB4A8)

    val connected: Brush get() = SolidColor(accent)

    @Suppress("UNUSED_PARAMETER")
    fun forSession(sessionId: Int): Brush = SolidColor(accent)

    @Suppress("UNUSED_PARAMETER")
    fun connectedStops(sessionId: Int): List<Color> = listOf(accent, accent)

    val connectingStops: List<Color> = listOf(accentDark, accentDark)

    val idle: Brush get() = SolidColor(accent)

    val connecting: Brush get() = SolidColor(accentDark)
}
