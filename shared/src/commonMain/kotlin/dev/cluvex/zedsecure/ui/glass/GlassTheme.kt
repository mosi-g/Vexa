package dev.cluvex.zedsecure.ui.glass

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.cluvex.zedsecure.domain.model.AppDesign
import dev.cluvex.zedsecure.domain.model.GlassMaterial
import dev.cluvex.zedsecure.domain.model.GlassPrefs
import dev.cluvex.zedsecure.domain.model.GlassTint
import dev.cluvex.zedsecure.domain.model.GlassWallpaper
import dev.cluvex.zedsecure.ui.theme.LocalAppDesign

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
    // Vexa Liquid Glass neon accents, sampled from the app icon:
    // emerald-teal glass on the left arm of the V, violet on the right.
    val neonTeal: Color = Color(0xFF00E5C7),
    val neonViolet: Color = Color(0xFF9D5CFF),
    val neonGreen: Color = Color(0xFF2BFF6A),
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
     * Vexa Liquid Glass is always the dark neon glass look from the mockup and
     * the app icon: near-black navy page, teal-green aurora on the start side,
     * violet on the end side, translucent dark glass cards with a glowing
     * teal-to-violet gradient rim. The requested light/dark choice is kept in
     * settings but the Glass design itself renders dark, like the icon.
     */
    fun of(requestedDark: Boolean, prefs: GlassPrefs): GlassColors {
        val dark = true
        val tinted = prefs.material == GlassMaterial.Tinted
        val reduced = prefs.reduceTransparency
        val solidCell = Color(0xFF0A1128)
        val module = when {
            reduced -> solidCell
            tinted -> Color(0xDB0D1738)
            else -> Color(0xA60B1430)
        }
        val chromeSolid = Color(0xFF0D1738)
        val chrome = when {
            reduced -> chromeSolid
            tinted -> Color(0xDB0E183A)
            else -> Color(0x8C0A1230)
        }
        // Blue was the old default accent; in the neon theme it becomes the
        // icon's emerald-teal. Other accent choices keep their hue.
        val tint = if (prefs.tint == GlassTint.Blue) Color(0xFF00E5C7) else IosColors.tint(prefs.tint, dark)
        return GlassColors(
            dark = dark,
            tint = tint,
            label = Color.White,
            label2 = Color(0xC7D8E2F2),
            label3 = Color(0x8A9FB4CC),
            separator = Color(0x2B8B7CFF),
            fill = Color(0x402A3A5E),
            fill2 = Color(0x2E22345A),
            page = Color(0xFF030712),
            cell = if (prefs.glassLists) module else solidCell,
            solidCell = solidCell,
            chrome = chrome,
            chromeSolid = chromeSolid,
            module = module,
            rimHi = Color(0xE600FFD9),
            rimMid = Color(0x5900E5C7),
            rimLo = Color(0xE68B3DFF),
            highlight = Color(0x59BFFFF2),
            platter = Color(0x3300E5C7),
            thumb = Color(0xFF1B2A52),
            dim = Color(0x8C01030A),
            sheet = Color(0xF50A122C),
            menu = Color(0xF50C1533),
            green = Color(0xFF2BFF6A),
            red = Color(0xFFFF4D6D),
            orange = Color(0xFFFFB02E),
            shadow = Color(0x99020A18),
            translucent = prefs.glassLists && !reduced,
            reduced = reduced,
            wallpaper = prefs.wallpaper,
        )
    }

    fun wallpaperTop(kind: GlassWallpaper, dark: Boolean): Color = when (kind) {
        GlassWallpaper.Live -> Color(0xFF04141F)
        GlassWallpaper.Lagoon -> Color(0xFF031A24)
        GlassWallpaper.Dusk -> Color(0xFF140826)
        GlassWallpaper.Graphite -> Color(0xFF070B18)
        GlassWallpaper.Plain -> Color(0xFF030712)
    }
}

private val NeonTeal = Color(0xFF00E5C7)
private val NeonViolet = Color(0xFF8B3DFF)

/**
 * Aurora wallpaper: very dark navy with teal-green and violet glows and
 * flowing wave lines, plus faint diagonal facet seams echoing the glass V
 * of the app icon. Always dark (see [GlassPalette.of]).
 */
fun DrawScope.drawGlassWallpaper(kind: GlassWallpaper, dark: Boolean) {
    when (kind) {
        GlassWallpaper.Plain -> drawRect(Color(0xFF030712))
        GlassWallpaper.Graphite -> {
            drawRect(
                Brush.verticalGradient(
                    0f to Color(0xFF070B18),
                    0.55f to Color(0xFF04060F),
                    1f to Color(0xFF0A0618),
                ),
            )
            ellipseGlow(0.05f, 0.02f, 0.85f, 0.40f, Color(0x3300E5C7))
            ellipseGlow(0.98f, 0.95f, 0.85f, 0.42f, Color(0x338B3DFF))
            auroraWave(0.82f, 0.05f, NeonTeal.copy(alpha = 0.20f), NeonViolet.copy(alpha = 0.20f))
            facetSeams(alpha = 0.05f)
        }
        GlassWallpaper.Dusk -> {
            drawRect(
                Brush.verticalGradient(
                    0f to Color(0xFF140826),
                    0.52f to Color(0xFF070714),
                    1f to Color(0xFF12041F),
                ),
            )
            ellipseGlow(0.92f, 0.02f, 0.90f, 0.44f, Color(0x668B3DFF))
            ellipseGlow(0.04f, 0.62f, 0.82f, 0.42f, Color(0x4000E5C7))
            ellipseGlow(0.85f, 1.0f, 0.85f, 0.40f, Color(0x59B03DFF))
            auroraWave(0.80f, 0.06f, NeonViolet.copy(alpha = 0.55f), NeonTeal.copy(alpha = 0.35f))
            auroraWave(0.90f, 0.045f, NeonTeal.copy(alpha = 0.30f), NeonViolet.copy(alpha = 0.55f))
            facetSeams(alpha = 0.08f)
        }
        GlassWallpaper.Live, GlassWallpaper.Lagoon -> {
            drawRect(
                Brush.verticalGradient(
                    0f to Color(0xFF04141F),
                    0.45f to Color(0xFF050A1E),
                    1f to Color(0xFF120826),
                ),
            )
            // Teal aurora top-start, violet top-end (the two arms of the V).
            ellipseGlow(0.02f, 0.0f, 0.95f, 0.46f, Color(0x6600E5C7))
            ellipseGlow(1.0f, 0.04f, 0.90f, 0.46f, Color(0x668B3DFF))
            ellipseGlow(0.0f, 0.72f, 0.80f, 0.42f, Color(0x4000C9A7))
            ellipseGlow(1.0f, 0.98f, 0.95f, 0.48f, Color(0x738B3DFF))
            // Flowing aurora waves low on the page, like the mockup.
            auroraWave(0.78f, 0.055f, NeonTeal.copy(alpha = 0.75f), NeonViolet.copy(alpha = 0.75f))
            auroraWave(0.88f, 0.04f, NeonTeal.copy(alpha = 0.38f), NeonViolet.copy(alpha = 0.65f))
            auroraWave(0.16f, 0.03f, NeonTeal.copy(alpha = 0.22f), NeonViolet.copy(alpha = 0.28f))
            facetSeams(alpha = 0.09f)
        }
    }
}

/** A glowing sine-like wave across the page, teal on the start side fading to violet. */
private fun DrawScope.auroraWave(baseY: Float, amp: Float, start: Color, end: Color) {
    val path = androidx.compose.ui.graphics.Path()
    val steps = 48
    for (i in 0..steps) {
        val t = i / steps.toFloat()
        val x = size.width * t
        val y = size.height * (baseY + amp * kotlin.math.sin(t * 4.4f - 0.7f) - amp * 0.55f * t)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    val brush = Brush.horizontalGradient(0f to start, 1f to end)
    // Wide faint pass = glow, thin bright pass = the lit crest.
    drawPath(path, brush, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 14f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
    drawPath(
        path,
        Brush.horizontalGradient(0f to start.copy(alpha = start.alpha * 0.35f), 1f to end.copy(alpha = end.alpha * 0.35f)),
        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 30f, cap = androidx.compose.ui.graphics.StrokeCap.Round),
    )
    drawPath(path, brush, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
}

/**
 * Faint diagonal facet seams like the cut-glass lines across the icon's V:
 * a teal seam rising from the lower start side, a violet one on the end side.
 */
private fun DrawScope.facetSeams(alpha: Float) {
    val teal = NeonTeal.copy(alpha = alpha)
    val violet = NeonViolet.copy(alpha = alpha)
    drawLine(
        Brush.linearGradient(listOf(Color.Transparent, teal, Color.Transparent)),
        start = Offset(-size.width * 0.05f, size.height * 0.58f),
        end = Offset(size.width * 0.52f, size.height * 0.06f),
        strokeWidth = 1.6f,
    )
    drawLine(
        Brush.linearGradient(listOf(Color.Transparent, violet, Color.Transparent)),
        start = Offset(size.width * 0.48f, size.height * 0.98f),
        end = Offset(size.width * 1.05f, size.height * 0.42f),
        strokeWidth = 1.6f,
    )
}

private fun DrawScope.ellipseGlow(cx: Float, cy: Float, rx: Float, ry: Float, color: Color) {
    val radiusX = size.width * rx
    val radiusY = size.height * ry
    if (radiusX <= 0f || radiusY <= 0f) return
    val center = Offset(size.width * cx, size.height * cy)
    scale(scaleX = radiusX / radiusY, scaleY = 1f, pivot = center) {
        drawCircle(
            Brush.radialGradient(
                0f to color,
                0.72f to color.copy(alpha = 0f),
                center = center,
                radius = radiusY,
            ),
            radius = radiusY,
            center = center,
        )
    }
}

fun glassColorScheme(c: GlassColors): ColorScheme {
    val white = Color.White
    val navy = Color(0xFF0A1128)
    return darkColorScheme(
        primary = c.tint,
        onPrimary = Color(0xFF02181A),
        primaryContainer = lerp(navy, c.neonTeal, 0.30f),
        onPrimaryContainer = lerp(c.neonTeal, white, 0.55f),
        inversePrimary = lerp(c.tint, Color.Black, 0.2f),
        secondary = c.neonViolet,
        onSecondary = white,
        secondaryContainer = lerp(navy, c.neonViolet, 0.32f),
        onSecondaryContainer = lerp(c.neonViolet, white, 0.55f),
        tertiary = c.neonGreen,
        onTertiary = Color.Black,
        tertiaryContainer = lerp(navy, c.neonGreen, 0.28f),
        onTertiaryContainer = lerp(c.neonGreen, white, 0.5f),
        background = c.page,
        onBackground = white,
        surface = navy,
        onSurface = white,
        surfaceVariant = Color(0xFF16224A),
        onSurfaceVariant = Color(0xFFB9C8E4),
        surfaceTint = c.tint,
        inverseSurface = Color(0xFFE8F2FF),
        inverseOnSurface = Color(0xFF0A1128),
        error = c.red,
        onError = white,
        errorContainer = lerp(navy, c.red, 0.3f),
        onErrorContainer = lerp(c.red, white, 0.5f),
        outline = Color(0xFF5A6FA8),
        outlineVariant = Color(0xFF2A3A66),
        scrim = Color.Black,
        surfaceBright = Color(0xFF1B2A52),
        surfaceDim = c.page,
        surfaceContainerLowest = Color(0xFF050A1E),
        surfaceContainerLow = Color(0xFF0A122C),
        surfaceContainer = navy,
        surfaceContainerHigh = Color(0xFF101B3E),
        surfaceContainerHighest = Color(0xFF16224A),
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

@Composable
@ReadOnlyComposable
fun glassSurface(default: Color): Color = when {
    Glass.active -> Glass.colors.cell
    dev.cluvex.zedsecure.ui.noir.Noir.active -> dev.cluvex.zedsecure.ui.noir.Noir.colors.raised
    else -> default
}
