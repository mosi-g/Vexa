package dev.vexa.vpn.ui.glass

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.vexa.vpn.domain.model.AppDesign
import dev.vexa.vpn.domain.model.GlassPrefs
import dev.vexa.vpn.domain.model.GlassTint
import dev.vexa.vpn.domain.model.GlassWallpaper
import dev.vexa.vpn.ui.theme.LocalAppDesign

@Immutable
data class GlassColors(
    val dark: Boolean,
    val tint: Color,
    val label: Color,
    val label2: Color,
    val label3: Color,
    val separator: Color,
    val fill: Color,
    val fill2: Color,
    val page: Color,
    val cell: Color,
    val solidCell: Color,
    val chrome: Color,
    val chromeSolid: Color,
    val module: Color,
    val rimHi: Color,
    val rimMid: Color,
    val rimLo: Color,
    val highlight: Color,
    val platter: Color,
    val thumb: Color,
    val dim: Color,
    val sheet: Color,
    val menu: Color,
    val green: Color,
    val red: Color,
    val orange: Color,
    val shadow: Color,
    val translucent: Boolean,
    val reduced: Boolean,
    val wallpaper: GlassWallpaper,
    // Legacy accent slots kept for call-site compatibility; all three
    // now carry flat muted colours (no neon, no gradient pair).
    val neonTeal: Color = Color(0xFF2F6F62),
    val neonViolet: Color = Color(0xFF2F6F62),
    val neonGreen: Color = Color(0xFF2E7D52),
) {
    fun pingColor(ms: Int?): Color = when {
        ms == null -> label3
        ms <= 0 -> red
        ms < 200 -> neonGreen
        ms < 400 -> orange
        else -> red
    }
}

object IosColors {
    fun red(dark: Boolean) = if (dark) Color(0xFFFF4245) else Color(0xFFFF383C)
    fun orange(dark: Boolean) = if (dark) Color(0xFFFF9230) else Color(0xFFFF8D28)
    fun yellow(dark: Boolean) = if (dark) Color(0xFFFFD600) else Color(0xFFFFCC00)
    fun green(dark: Boolean) = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
    fun mint(dark: Boolean) = if (dark) Color(0xFF00DAC3) else Color(0xFF00C8B3)
    fun teal(dark: Boolean) = if (dark) Color(0xFF00D2E0) else Color(0xFF00C3D0)
    fun cyan(dark: Boolean) = if (dark) Color(0xFF3CD3FE) else Color(0xFF00C0E8)
    fun blue(dark: Boolean) = if (dark) Color(0xFF0091FF) else Color(0xFF0088FF)
    fun indigo(dark: Boolean) = if (dark) Color(0xFF6D7CFF) else Color(0xFF6155F5)
    fun purple(dark: Boolean) = if (dark) Color(0xFFDB34F2) else Color(0xFFCB30E0)
    fun pink(dark: Boolean) = if (dark) Color(0xFFFF375F) else Color(0xFFFF2D55)
    fun brown(dark: Boolean) = if (dark) Color(0xFFB78A66) else Color(0xFFAC7F5E)
    fun gray(dark: Boolean) = if (dark) Color(0xFF98989D) else Color(0xFF8E8E93)

    fun tint(tint: GlassTint, dark: Boolean): Color = when (tint) {
        GlassTint.Blue -> blue(dark)
        GlassTint.Indigo -> indigo(dark)
        GlassTint.Purple -> purple(dark)
        GlassTint.Pink -> pink(dark)
        GlassTint.Red -> red(dark)
        GlassTint.Orange -> orange(dark)
        GlassTint.Green -> green(dark)
        GlassTint.Mint -> mint(dark)
        GlassTint.Teal -> teal(dark)
        GlassTint.Cyan -> cyan(dark)
        GlassTint.Brown -> brown(dark)
        GlassTint.Graphite -> gray(dark)
    }
}

object GlassPalette {
    /**
     * Minimal variant: flat neutral surfaces, no wallpaper art, no neon
     * gradients. Honors the requested light/dark choice; one muted accent.
     */
    fun of(requestedDark: Boolean, prefs: GlassPrefs): GlassColors {
        val dark = requestedDark
        // Flat muted accent: the user's tint choice, desaturated toward
        // gray so the theme stays neutral (pickers remain functional).
        val rawTint = IosColors.tint(prefs.tint, dark)
        val gray = if (dark) Color(0xFF9AA3A8) else Color(0xFF5A646A)
        val accent = androidx.compose.ui.graphics.lerp(rawTint, gray, 0.45f)
        val page = if (dark) Color(0xFF101214) else Color(0xFFF4F5F6)
        val cell = if (dark) Color(0xFF1A1D20) else Color.White
        val label = if (dark) Color(0xFFF2F3F4) else Color(0xFF14181A)
        val label2 = if (dark) Color(0xFFB9BFC4) else Color(0xFF4A5257)
        val label3 = if (dark) Color(0xFF8A9298) else Color(0xFF767F85)
        val sep = if (dark) Color(0xFF2A2E32) else Color(0xFFE1E4E6)
        return GlassColors(
            dark = dark,
            tint = accent,
            label = label,
            label2 = label2,
            label3 = label3,
            separator = sep,
            fill = sep,
            fill2 = sep,
            page = page,
            cell = cell,
            solidCell = cell,
            chrome = cell,
            chromeSolid = cell,
            module = cell,
            rimHi = sep,
            rimMid = sep,
            rimLo = sep,
            highlight = Color.Transparent,
            platter = sep,
            thumb = if (dark) Color(0xFF2E3338) else Color(0xFFE8EAEB),
            dim = Color(0x66000000),
            sheet = cell,
            menu = cell,
            green = if (dark) Color(0xFF6FCF97) else Color(0xFF2E7D52),
            red = if (dark) Color(0xFFE57373) else Color(0xFFC62828),
            orange = if (dark) Color(0xFFFFB74D) else Color(0xFFE65100),
            shadow = Color(0x33000000),
            translucent = false,
            reduced = true,
            wallpaper = GlassWallpaper.Plain,
            neonTeal = accent,
            neonViolet = accent,
            neonGreen = if (dark) Color(0xFF6FCF97) else Color(0xFF2E7D52),
        )
    }

    fun wallpaperTop(kind: GlassWallpaper, dark: Boolean): Color =
        if (dark) Color(0xFF101214) else Color(0xFFF4F5F6)
}


/** Flat page background. No wallpaper art / aurora / glow (minimal UI). */
fun DrawScope.drawGlassWallpaper(kind: GlassWallpaper, dark: Boolean) {
    drawRect(if (dark) Color(0xFF101214) else Color(0xFFF4F5F6))
}

fun glassColorScheme(c: GlassColors): ColorScheme {
    val base = if (c.dark) darkColorScheme() else androidx.compose.material3.lightColorScheme()
    return base.copy(
        primary = c.tint,
        onPrimary = if (c.dark) Color(0xFF0B1512) else Color.White,
        secondary = c.label2,
        tertiary = c.green,
        background = c.page,
        onBackground = c.label,
        surface = c.cell,
        onSurface = c.label,
        surfaceVariant = c.thumb,
        onSurfaceVariant = c.label2,
        error = c.red,
        outline = c.separator,
        outlineVariant = c.separator,
        surfaceContainerLowest = c.page,
        surfaceContainerLow = c.cell,
        surfaceContainer = c.cell,
        surfaceContainerHigh = c.cell,
        surfaceContainerHighest = c.cell,
    )
}

@Immutable
class GlassLook(val colors: GlassColors, val prefs: GlassPrefs, val latin: Boolean)

val LocalGlassLook = staticCompositionLocalOf { GlassLook(GlassPalette.of(false, GlassPrefs()), GlassPrefs(), latin = true) }

object Glass {
    val colors: GlassColors
        @Composable @ReadOnlyComposable get() = LocalGlassLook.current.colors

    val prefs: GlassPrefs
        @Composable @ReadOnlyComposable get() = LocalGlassLook.current.prefs

    val latin: Boolean
        @Composable @ReadOnlyComposable get() = LocalGlassLook.current.latin

    val active: Boolean
        @Composable @ReadOnlyComposable get() = LocalAppDesign.current == AppDesign.Glass
}

object GlassType {
    @Composable
    @ReadOnlyComposable
    private fun tracking(latinValue: TextUnit): TextUnit = if (Glass.latin) latinValue else 0.sp

    @Composable
    @ReadOnlyComposable
    fun largeTitle(): TextStyle = MaterialTheme.typography.displaySmall.copy(
        fontSize = 34.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = tracking((-0.6).sp),
    )

    @Composable
    @ReadOnlyComposable
    fun title2(): TextStyle = MaterialTheme.typography.titleLarge.copy(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = tracking((-0.3).sp),
    )

    @Composable
    @ReadOnlyComposable
    fun headline(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = tracking((-0.25).sp),
    )

    @Composable
    @ReadOnlyComposable
    fun body(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = tracking((-0.25).sp),
    )

    @Composable
    @ReadOnlyComposable
    fun subhead(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = tracking((-0.15).sp),
    )

    @Composable
    @ReadOnlyComposable
    fun footnote(): TextStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = tracking((-0.05).sp),
    )

    @Composable
    @ReadOnlyComposable
    fun caption(): TextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )

    @Composable
    @ReadOnlyComposable
    fun tabLabel(): TextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 10.sp,
        lineHeight = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.1.sp,
    )
}

/** Glass cell surface; [default] kept for call-site compatibility. */
@Composable
@ReadOnlyComposable
fun glassSurface(default: Color): Color = Glass.colors.cell
