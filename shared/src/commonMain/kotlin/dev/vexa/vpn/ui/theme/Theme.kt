package dev.vexa.vpn.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.animateColorScheme
import dev.vexa.vpn.domain.model.AppDesign
import dev.vexa.vpn.domain.model.ColorContrast
import dev.vexa.vpn.domain.model.ColorStyle
import dev.vexa.vpn.domain.model.GlassPrefs
import dev.vexa.vpn.ui.glass.GlassLook
import dev.vexa.vpn.ui.glass.GlassPalette
import dev.vexa.vpn.ui.glass.LocalGlassLook
import dev.vexa.vpn.ui.glass.glassColorScheme

/**
 * Liquid Glass is the only design, so the theme always builds the
 * Glass colour scheme / look. [LocalAppDesign] still reports
 * [AppDesign.Glass] for callers that branch on it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VexaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    glass: GlassPrefs = GlassPrefs(),
    animateColors: Boolean = true,
    languageTag: String = "en",
    fontScale: Float = 1f,
    font: dev.vexa.vpn.domain.model.UiFont = dev.vexa.vpn.domain.model.UiFont.Auto,
    uiScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    dev.vexa.vpn.ui.format.isolateForRightToLeft(languageTag == "fa")
    val glassColors = remember(glass, darkTheme) { GlassPalette.of(darkTheme, glass) }
    val scheme = remember(glassColors) { glassColorScheme(glassColors) }
    val glassLook = remember(glassColors, glass, languageTag) { GlassLook(glassColors, glass, latin = languageTag != "fa") }
    val colorScheme = if (animateColors) {
        animateColorScheme(scheme, animationSpec = { spring(stiffness = Spring.StiffnessMediumLow) })
    } else {
        scheme
    }

    val density = LocalDensity.current
    val scale = dev.vexa.vpn.domain.model.UiScale.clamp(uiScale)
    val scaled = remember(density, fontScale, scale) {
        if (fontScale == 1f && scale == 1f) density else Density(density.density * scale, density.fontScale * fontScale)
    }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = VexaShapes,
        typography = typographyFor(languageTag, font),
    ) {
        CompositionLocalProvider(
            // Unstyled Text() gets the same paragraph direction as
            // the typography (see Type.kt): RTL base for Persian UI
            // even when the system layout direction is LTR.
            LocalTextStyle provides TextStyle(
                textDirection = if (languageTag == "fa") {
                    TextDirection.Rtl
                } else {
                    TextDirection.ContentOrLtr
                },
            ),
            LocalDensity provides scaled,
            LocalAppDesign provides AppDesign.Glass,
            LocalGlassLook provides glassLook,
            content = content,
        )
    }
}

@Composable
fun rememberVexaColorScheme(
    dark: Boolean,
    accent: Int,
    style: ColorStyle,
    contrast: ColorContrast,
): ColorScheme = remember(dark, accent, style, contrast) { vexaColorScheme(dark, accent, style, contrast) }

fun vexaColorScheme(dark: Boolean, accent: Int, style: ColorStyle, contrast: ColorContrast): ColorScheme {
    val seed = accentSeed(accent)
    return if (style == ColorStyle.Vexa) {
        dynamicColorScheme(
            seedColor = seed,
            isDark = dark,
            primary = seed,
            secondary = BrandTeal,
            tertiary = BrandRose,
            style = PaletteStyle.TonalSpot,
            contrastLevel = contrast.level,
            specVersion = ColorSpec.SpecVersion.SPEC_2025,
        )
    } else {
        dynamicColorScheme(
            seedColor = seed,
            isDark = dark,
            style = style.palette,
            contrastLevel = contrast.level,
            specVersion = ColorSpec.SpecVersion.SPEC_2025,
        )
    }
}

fun accentSeed(index: Int): Color = AccentPresets.getOrNull(index)?.light ?: BrandIris

val ColorStyle.palette: PaletteStyle
    get() = when (this) {
        ColorStyle.Vexa, ColorStyle.TonalSpot -> PaletteStyle.TonalSpot
        ColorStyle.Vibrant -> PaletteStyle.Vibrant
        ColorStyle.Expressive -> PaletteStyle.Expressive
        ColorStyle.Rainbow -> PaletteStyle.Rainbow
        ColorStyle.FruitSalad -> PaletteStyle.FruitSalad
        ColorStyle.Fidelity -> PaletteStyle.Fidelity
        ColorStyle.Neutral -> PaletteStyle.Neutral
        ColorStyle.Monochrome -> PaletteStyle.Monochrome
    }

val LocalAppDesign = staticCompositionLocalOf { AppDesign.Glass }

@Composable
expect fun dynamicColorSchemeOrNull(darkTheme: Boolean): ColorScheme?
