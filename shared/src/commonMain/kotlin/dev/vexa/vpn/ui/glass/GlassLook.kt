package dev.vexa.vpn.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.GlassPrefs
import dev.vexa.vpn.domain.model.GlassTint
import dev.vexa.vpn.domain.model.GlassWallpaper
import dev.vexa.vpn.domain.model.ThemeMode
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.glass_detect_location_title
import dev.vexa.vpn.shared.resources.glass_accent
import dev.vexa.vpn.shared.resources.glass_appearance
import dev.vexa.vpn.shared.resources.glass_automatic
import dev.vexa.vpn.shared.resources.glass_bg_dusk
import dev.vexa.vpn.shared.resources.glass_bg_graphite
import dev.vexa.vpn.shared.resources.glass_bg_lagoon
import dev.vexa.vpn.shared.resources.glass_bg_live
import dev.vexa.vpn.shared.resources.glass_bg_plain
import dev.vexa.vpn.shared.resources.glass_design_name
import dev.vexa.vpn.shared.resources.glass_home_card
import dev.vexa.vpn.shared.resources.glass_home_header
import dev.vexa.vpn.shared.resources.glass_home_speed
import dev.vexa.vpn.shared.resources.glass_home_timer
import dev.vexa.vpn.shared.resources.glass_shrink
import dev.vexa.vpn.shared.resources.glass_tint_blue
import dev.vexa.vpn.shared.resources.glass_tint_brown
import dev.vexa.vpn.shared.resources.glass_tint_cyan
import dev.vexa.vpn.shared.resources.glass_tint_graphite
import dev.vexa.vpn.shared.resources.glass_tint_green
import dev.vexa.vpn.shared.resources.glass_tint_indigo
import dev.vexa.vpn.shared.resources.glass_tint_mint
import dev.vexa.vpn.shared.resources.glass_tint_orange
import dev.vexa.vpn.shared.resources.glass_tint_pink
import dev.vexa.vpn.shared.resources.glass_tint_purple
import dev.vexa.vpn.shared.resources.glass_tint_red
import dev.vexa.vpn.shared.resources.glass_tint_teal
import dev.vexa.vpn.shared.resources.settings_theme_dark
import dev.vexa.vpn.shared.resources.settings_theme_light
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

fun glassWallpaperName(kind: GlassWallpaper): StringResource = when (kind) {
    GlassWallpaper.Live -> Res.string.glass_bg_live
    GlassWallpaper.Lagoon -> Res.string.glass_bg_lagoon
    GlassWallpaper.Dusk -> Res.string.glass_bg_dusk
    GlassWallpaper.Graphite -> Res.string.glass_bg_graphite
    GlassWallpaper.Plain -> Res.string.glass_bg_plain
}

internal fun tintName(tint: GlassTint): StringResource = when (tint) {
    GlassTint.Blue -> Res.string.glass_tint_blue
    GlassTint.Indigo -> Res.string.glass_tint_indigo
    GlassTint.Purple -> Res.string.glass_tint_purple
    GlassTint.Pink -> Res.string.glass_tint_pink
    GlassTint.Red -> Res.string.glass_tint_red
    GlassTint.Orange -> Res.string.glass_tint_orange
    GlassTint.Green -> Res.string.glass_tint_green
    GlassTint.Mint -> Res.string.glass_tint_mint
    GlassTint.Teal -> Res.string.glass_tint_teal
    GlassTint.Cyan -> Res.string.glass_tint_cyan
    GlassTint.Brown -> Res.string.glass_tint_brown
    GlassTint.Graphite -> Res.string.glass_tint_graphite
}

@Composable
fun GlassAppearanceSection(settings: AppSettings, onUpdate: ((AppSettings) -> AppSettings) -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.themeMode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    GlassSectionHeader(stringResource(Res.string.glass_appearance))
    GlassGroup {
        Row(
            Modifier.fillMaxWidth().selectableGroup().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(52.dp, Alignment.CenterHorizontally),
        ) {
            LookChoice(stringResource(Res.string.settings_theme_light), selected = !dark, darkPreview = false) {
                onUpdate { it.copy(themeMode = ThemeMode.Light) }
            }
            LookChoice(stringResource(Res.string.settings_theme_dark), selected = dark, darkPreview = true) {
                onUpdate { it.copy(themeMode = ThemeMode.Dark) }
            }
        }
        GlassSwitchRow(
            title = stringResource(Res.string.glass_automatic),
            checked = settings.themeMode == ThemeMode.System,
            onCheckedChange = { on ->
                onUpdate { it.copy(themeMode = if (on) ThemeMode.System else if (dark) ThemeMode.Dark else ThemeMode.Light) }
            },
        )
    }
}

@Composable
private fun PreviewChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable () -> Unit,
) {
    val c = Glass.colors
    Column(
        modifier.selectable(selected, remember { MutableInteractionSource() }, null, true, Role.RadioButton, onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        preview()
        Text(label, style = GlassType.footnote().copy(fontWeight = FontWeight.Medium), color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        GlassRadio(selected)
    }
}

private fun Modifier.choiceRing(selected: Boolean, c: GlassColors, shape: Shape): Modifier =
    border(if (selected) 2.dp else 0.5.dp, if (selected) c.tint else c.separator, shape)

@Composable
private fun LookChoice(label: String, selected: Boolean, darkPreview: Boolean, onClick: () -> Unit) {
    val c = Glass.colors
    val shape = RoundedCornerShape(14.dp)
    PreviewChoice(label, selected, onClick) {
        Box(
            Modifier
                .size(width = 66.dp, height = 124.dp)
                .choiceRing(selected, c, shape)
                .padding(if (selected) 2.dp else 0.5.dp)
                .clip(shape)
                .background(if (darkPreview) Color(0xFF101214) else Color(0xFFF4F5F6)),
        ) {
            val bar = if (darkPreview) Color(0xFF7FB4A8) else Color(0xFF2F6F62)
            val card = if (darkPreview) Color(0xFF1A1D20) else Color.White
            val glass = if (darkPreview) Color(0xFF24282C) else Color(0xFFE8EAEB)
            Bit(0.12f, 0.12f, 0.46f, 0.05f, bar, 3.dp)
            Bit(0.09f, 0.26f, 0.82f, 0.24f, card, 8.dp)
            Bit(0.09f, 0.55f, 0.82f, 0.16f, card, 8.dp)
            Bit(0.09f, 0.86f, 0.64f, 0.09f, glass, 10.dp)
            Bit(0.75f, 0.86f, 0.16f, 0.09f, glass, 10.dp)
        }
    }
}

@Composable
private fun BoxScope.Bit(x: Float, y: Float, w: Float, h: Float, color: Color, radius: Dp) {
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawRoundRect(
                    color,
                    topLeft = androidx.compose.ui.geometry.Offset(size.width * x, size.height * y),
                    size = androidx.compose.ui.geometry.Size(size.width * w, size.height * h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius.toPx()),
                )
            },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassLookSection(settings: AppSettings, onUpdate: ((AppSettings) -> AppSettings) -> Unit) {
    val prefs = settings.glass
    val c = Glass.colors
    fun edit(change: (GlassPrefs) -> GlassPrefs) = onUpdate { it.copy(glass = change(it.glass)) }

    GlassSectionHeader(stringResource(Res.string.glass_design_name))
    GlassGroup {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp)) {
            Text(stringResource(Res.string.glass_accent), style = GlassType.body(), color = c.label)
            Spacer(Modifier.height(12.dp))
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(13.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                GlassTint.entries.forEach { tint ->
                    val color = IosColors.tint(tint, c.dark)
                    val on = prefs.tint == tint
                    val name = stringResource(tintName(tint))
                    Box(
                        Modifier
                            .size(34.dp)
                            .then(if (on) Modifier.border(2.5.dp, color, CircleShape) else Modifier)
                            .padding(5.dp)
                            .clip(CircleShape)
                            .background(color)
                            .semantics { contentDescription = name }
                            .selectable(on, remember { MutableInteractionSource() }, null, true, Role.RadioButton) {
                                edit { it.copy(tint = tint) }
                            },
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(24.dp))
    GlassGroup {
        GlassSwitchRow(
            title = stringResource(Res.string.glass_detect_location_title),
            checked = settings.detectServerLocation,
            onCheckedChange = { v -> onUpdate { it.copy(detectServerLocation = v) } },
        )
        GlassSwitchRow(
            title = stringResource(Res.string.glass_shrink),
            checked = prefs.shrinkTabBar,
            onCheckedChange = { v -> edit { it.copy(shrinkTabBar = v) } },
        )
    }

    GlassSectionHeader(stringResource(Res.string.glass_home_header))
    GlassGroup {
        GlassSwitchRow(
            title = stringResource(Res.string.glass_home_speed),
            checked = prefs.homeSpeed,
            onCheckedChange = { v -> edit { it.copy(homeSpeed = v) } },
        )
        GlassSwitchRow(
            title = stringResource(Res.string.glass_home_timer),
            checked = prefs.homeTimer,
            onCheckedChange = { v -> edit { it.copy(homeTimer = v) } },
        )
        GlassSwitchRow(
            title = stringResource(Res.string.glass_home_card),
            checked = prefs.homeCard,
            onCheckedChange = { v -> edit { it.copy(homeCard = v) } },
        )
    }
}

@Composable
fun GlassDesignPreview() {
    val dark = Glass.colors.dark
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawGlassWallpaper(GlassWallpaper.Live, dark) },
    ) {
        val ink = if (dark) Color.White.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.75f)
        val bit = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.6f)
        Bit(0.12f, 0.09f, 0.5f, 0.05f, ink, 3.dp)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            GlassZMark(
                if (dark) Color.White.copy(alpha = 0.8f) else Color(0xFFB9C4D8),
                Modifier.padding(bottom = 18.dp).size(width = 34.dp, height = 30.dp),
            )
        }
        Bit(0.08f, 0.64f, 0.84f, 0.1f, bit, 10.dp)
        Bit(0.08f, 0.86f, 0.6f, 0.09f, bit, 12.dp)
        Bit(0.74f, 0.86f, 0.18f, 0.09f, bit, 12.dp)
    }
}
