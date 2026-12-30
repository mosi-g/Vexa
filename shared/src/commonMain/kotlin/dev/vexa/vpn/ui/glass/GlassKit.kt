package dev.vexa.vpn.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import dev.vexa.vpn.shared.resources.Res
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

object GlassShapes {
    val cell = RoundedCornerShape(26.dp)
    val module = RoundedCornerShape(24.dp)
    val capsule = RoundedCornerShape(percent = 50)
    val badge = RoundedCornerShape(8.dp)

    fun row(index: Int, count: Int, radius: Dp = 26.dp): Shape = when {
        count <= 1 -> RoundedCornerShape(radius)
        index == 0 -> RoundedCornerShape(topStart = radius, topEnd = radius)
        index == count - 1 -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
        else -> RoundedCornerShape(0.dp)
    }
}

/** Flat rim colour (minimal UI: no gradient rim). */
fun glassRimBrush(c: GlassColors): Brush = androidx.compose.ui.graphics.SolidColor(c.separator)

/** Flat fill (minimal UI: no sheen gradient). */
@Suppress("UNUSED_PARAMETER")
fun glassFillBrush(base: Color, c: GlassColors): Brush = androidx.compose.ui.graphics.SolidColor(base)

/**
 * Formerly cut-glass facet/gloss decoration. Minimal UI: no-op, kept so
 * call sites stay unchanged.
 */
@Suppress("UNUSED_PARAMETER")
fun Modifier.glassFacets(shape: Shape, c: GlassColors, intensity: Float = 1f): Modifier = this

/** Flat status dot. */
@Composable
fun GlassStatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size).clip(CircleShape).background(color))
    }
}

fun Modifier.glassRim(shape: Shape, c: GlassColors, width: Dp = 1.dp): Modifier =
    border(width, glassRimBrush(c), shape)

@Suppress("UNUSED_PARAMETER")
fun Modifier.glassHighlight(shape: Shape, color: Color, thickness: Dp = 1.dp): Modifier = this

fun Modifier.glassCell(c: GlassColors, shape: Shape = GlassShapes.cell): Modifier =
    clip(shape).background(c.cell).border(1.dp, c.separator, shape)

fun Modifier.glassModule(c: GlassColors, shape: Shape = GlassShapes.module): Modifier =
    clip(shape).background(c.module).border(1.dp, c.separator, shape)

@Suppress("UNUSED_PARAMETER")
fun Modifier.glassChrome(
    c: GlassColors,
    shape: Shape,
    backdrop: Backdrop? = null,
    surface: Color = c.chrome,
    blurRadius: Dp = 12.dp,
    refraction: Boolean = true,
    elevated: Boolean = true,
    tilt: State<Float>? = null,
): Modifier =
    // Minimal UI: flat solid chrome, no backdrop blur / lens / glow shadow.
    clip(shape).background(if (surface.alpha < 1f) c.chromeSolid else surface).border(1.dp, c.separator, shape)

fun glassHighlightOf(tilt: State<Float>?): Highlight =
    if (tilt == null) Highlight.Default else Highlight(style = HighlightStyle.Default(angle = tilt.value))

private class GlassPressIndication(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = GlassPressNode(interactionSource, color)

    override fun equals(other: Any?): Boolean = other is GlassPressIndication && other.color == color

    override fun hashCode(): Int = color.hashCode()
}

private class GlassPressNode(
    private val source: InteractionSource,
    private val color: Color,
) : Modifier.Node(), DrawModifierNode {
    private var pressed = false

    override fun onAttach() {
        coroutineScope.launch {
            var count = 0
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> count++
                    is PressInteraction.Release -> count--
                    is PressInteraction.Cancel -> count--
                }
                val now = count > 0
                if (now != pressed) {
                    pressed = now
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        if (pressed) drawRect(color)
        drawContent()
    }
}

@Composable
fun glassRowIndication(): Indication {
    val c = Glass.colors
    return remember(c.fill2) { GlassPressIndication(c.fill2) }
}

@Composable
fun Modifier.glassPress(source: InteractionSource, scale: Float = 1.07f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (pressed) scale else 1f,
        spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium),
        label = "glass-press",
    )
    return graphicsLayer {
        scaleX = s
        scaleY = s
    }
}

/**
 * Country flag in a rounded tile (SVG from composeResources, code
 * letters as fallback). Formerly borrowed from the removed Bento
 * design; rendering is unchanged, defaults now come from Glass.
 */
@Composable
fun GlassFlag(
    countryCode: String?,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    corner: Dp = 13.dp,
    fallback: String? = null,
    container: Color = Glass.colors.fill2,
    content: Color = Glass.colors.label,
) {
    val code = countryCode?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
    var bytes by remember(code) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(code) {
        bytes = code?.let { runCatching { Res.readBytes("files/flags/${it.lowercase()}.svg") }.getOrNull() }
    }
    val shape = RoundedCornerShape(corner)
    val context = LocalPlatformContext.current
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(container)
            .border(1.dp, content.copy(alpha = 0.12f), shape),
        contentAlignment = Alignment.Center,
    ) {
        val data = bytes
        if (data != null) {
            AsyncImage(
                model = remember(data) { ImageRequest.Builder(context).data(data).build() },
                contentDescription = code,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Text(
                (fallback ?: code ?: "··").take(3),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = (size.value * 0.32f).sp, fontWeight = FontWeight.Bold),
                color = content,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun GlassCircleButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 21.dp,
    tint: Color = Glass.colors.label,
    enabled: Boolean = true,
    backdrop: Backdrop? = null,
    tilt: State<Float>? = null,
) {
    val c = Glass.colors
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .glassPress(source)
            .size(size)
            .glassChrome(c, CircleShape, backdrop, tilt = tilt)
            .semantics { contentDescription = label }
            .clickable(source, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

class GlassToolItem(val icon: ImageVector, val label: String, val onClick: () -> Unit, val enabled: Boolean = true)

@Composable
fun GlassToolGroup(items: List<GlassToolItem>, modifier: Modifier = Modifier, backdrop: Backdrop? = null) {
    val c = Glass.colors
    Row(
        modifier
            .height(44.dp)
            .glassChrome(c, GlassShapes.capsule, backdrop)
            .padding(horizontal = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            GlassToolIcon(item.icon, item.label, item.onClick, enabled = item.enabled)
        }
    }
}

@Composable
fun GlassToolIcon(
    icon: ImageVector?,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Glass.colors.label,
    content: (@Composable () -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .glassPress(source)
            .size(44.dp)
            .semantics { contentDescription = label }
            .clickable(source, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        contentAlignment = Alignment.Center,
    ) {
        when {
            content != null -> content()
            icon != null -> Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
fun GlassCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconModifier: Modifier = Modifier,
    color: Color = Glass.colors.tint,
    enabled: Boolean = true,
) {
    val c = Glass.colors
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .glassPress(source)
            .height(34.dp)
            .glassChrome(c, GlassShapes.capsule, elevated = false)
            .clickable(source, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .padding(start = if (icon != null) 10.dp else 14.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = iconModifier.size(15.dp))
        }
        Text(
            text,
            style = GlassType.footnote().copy(fontWeight = FontWeight.SemiBold, lineHeight = 16.sp),
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val c = Glass.colors
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val track by animateColorAsState(if (checked) c.green else c.fill, label = "glass-switch-track")
    val x by animateDpAsState(
        if (checked) 24.dp else 2.dp,
        spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow),
        label = "glass-switch-knob",
    )
    val squash by animateFloatAsState(if (pressed && enabled) 1f else 0f, spring(stiffness = Spring.StiffnessMedium), label = "glass-switch-press")
    Box(
        modifier
            .size(width = 63.dp, height = 28.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(GlassShapes.capsule)
            .background(if (checked) c.tint else track)
            .glassRim(GlassShapes.capsule, c, 1.dp)
            .then(
                if (onCheckedChange != null) {
                    Modifier.toggleable(checked, source, null, enabled, Role.Switch, onCheckedChange)
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            Modifier
                .offset(x = x, y = 2.dp)
                .size(width = 37.dp, height = 24.dp)
                .graphicsLayer {
                    scaleX = 1f + 0.22f * squash
                    scaleY = 1f + 0.12f * squash
                }
                .shadow(3.dp, GlassShapes.capsule, clip = false, ambientColor = Color.Black.copy(alpha = 0.2f), spotColor = Color.Black.copy(alpha = 0.2f))
                .clip(GlassShapes.capsule)
                .background(lerp(Color.White, Color.White.copy(alpha = 0.55f), squash))
                .then(if (squash > 0.01f) Modifier.glassHighlight(GlassShapes.capsule, Color.White, 1.dp) else Modifier),
        )
    }
}

@Composable
fun GlassSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val c = Glass.colors
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(34.dp)
            .glassModule(c, GlassShapes.capsule)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .padding(2.dp),
    ) {
        val slot = maxWidth / options.size
        val x by animateDpAsState(
            slot * selected.coerceIn(0, options.lastIndex),
            spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
            label = "glass-segment",
        )
        Box(
            Modifier
                .offset(x = x)
                .width(slot)
                .fillMaxHeight()
                .shadow(3.dp, GlassShapes.capsule, clip = false, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f))
                .clip(GlassShapes.capsule)
                .background(c.thumb)
                .glassHighlight(GlassShapes.capsule, c.highlight)
                .glassRim(GlassShapes.capsule, c, 1.dp),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
            options.forEachIndexed { index, label ->
                val on = index == selected
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(GlassShapes.capsule)
                        .selectable(on, remember { MutableInteractionSource() }, null, enabled, Role.Tab) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = GlassType.subhead().copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium),
                        color = c.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun GlassLargeTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = GlassType.largeTitle(),
        color = Glass.colors.label,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = 20.dp),
    )
}

@Composable
fun GlassSectionHeader(title: String, modifier: Modifier = Modifier, trailing: String? = null) {
    val c = Glass.colors
    Row(
        modifier.fillMaxWidth().padding(start = 36.dp, end = 36.dp, top = 24.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            title.uppercase(),
            style = GlassType.footnote().copy(letterSpacing = 0.05.sp, fontWeight = FontWeight.SemiBold),
            color = c.neonTeal.copy(alpha = 0.92f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(trailing, style = GlassType.footnote(), color = c.label2, maxLines = 1)
        }
    }
}

@Composable
fun GlassFooter(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = GlassType.footnote(),
        color = Glass.colors.label2,
        modifier = modifier.fillMaxWidth().padding(start = 36.dp, end = 36.dp, top = 8.dp),
    )
}

@Composable
fun GlassPageBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, backLabel: String = "", actions: @Composable RowScope.() -> Unit = {}) {
    val c = Glass.colors
    Box(modifier.fillMaxWidth().height(44.dp).padding(horizontal = 16.dp)) {
        Text(
            title,
            style = GlassType.headline(),
            color = c.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 56.dp),
        )
        if (onBack != null) {
            GlassCircleButton(
                icon = GlassIcons.ChevronLeft,
                label = backLabel,
                onClick = onBack,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

private fun mix(a: Color, b: Color, t: Float): Color = lerp(a, b, t)

@Composable
fun GlassBadge(
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    drawable: DrawableResource? = null,
    size: Dp = 30.dp,
) {
    val shape = RoundedCornerShape(size * 0.27f)
    val brush = remember(color) { androidx.compose.ui.graphics.SolidColor(color) }
    Box(
        modifier
            .size(size)
            .shadow(1.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.3f), spotColor = Color.Black.copy(alpha = 0.3f))
            .clip(shape)
            .background(brush)
            .glassHighlight(shape, Color.White.copy(alpha = 0.5f), 0.5.dp)
            .glassRim(shape, Glass.colors, 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            icon != null -> Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.6f))
            drawable != null -> Icon(painterResource(drawable), contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.6f))
        }
    }
}

private class GlassLines {
    var ys by mutableStateOf(emptyList<Float>())
}

@Composable
fun GlassGroup(
    modifier: Modifier = Modifier,
    inset: Dp = 16.dp,
    horizontalPadding: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val c = Glass.colors
    val lines = remember { GlassLines() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Layout(
        content = content,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .glassCell(c)
            .drawWithContent {
                drawContent()
                val start = inset.toPx()
                val stroke = maxOf(1f, 0.5.dp.toPx())
                val x0 = if (rtl) 0f else start
                val width = size.width - start
                val sepBrush = androidx.compose.ui.graphics.SolidColor(c.separator)
                lines.ys.forEach { y ->
                    drawRect(sepBrush, topLeft = Offset(x0, y - stroke), size = Size(width, stroke))
                }
            },
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val placeables = measurables.map { it.measure(Constraints(minWidth = w, maxWidth = w)) }
        val ys = ArrayList<Float>()
        var acc = 0
        val visible = placeables.count { it.height > 0 }
        var seen = 0
        placeables.forEach { p ->
            if (p.height > 0) {
                acc += p.height
                seen++
                if (seen < visible) ys += acc.toFloat()
            }
        }
        if (lines.ys != ys) lines.ys = ys
        layout(w, acc) {
            var y = 0
            placeables.forEach { p ->
                p.place(0, y)
                y += p.height
            }
        }
    }
}

/**
 * Small coloured capsule under a [GlassRow] title, in the same style
 * as the green Free badge. [contentDescription] carries the meaning
 * the colour alone conveys (e.g. a core's install status) for
 * screen readers.
 */
data class GlassRowChip(
    val label: String,
    val background: Color,
    val contentColor: Color,
    val contentDescription: String? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = false,
    enabled: Boolean = true,
    titleColor: Color = Glass.colors.label,
    onClick: (() -> Unit)? = null,
    chips: List<GlassRowChip> = emptyList(),
) {
    val c = Glass.colors
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(source, glassRowIndication(), enabled = enabled, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = if (subtitle != null || chips.isNotEmpty()) 10.dp else 8.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leading != null) leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = GlassType.body(), color = titleColor)
            if (!subtitle.isNullOrEmpty()) {
                Spacer(Modifier.height(1.dp))
                Text(subtitle, style = GlassType.footnote(), color = c.label2)
            }
            if (chips.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    chips.forEach { chip ->
                        val description = chip.contentDescription
                        Text(
                            chip.label,
                            style = GlassType.caption().copy(fontWeight = FontWeight.SemiBold),
                            color = chip.contentColor,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(GlassShapes.capsule)
                                .background(chip.background)
                                .then(
                                    if (description != null) {
                                        Modifier.semantics { contentDescription = description }
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
        if (!value.isNullOrEmpty()) {
            Text(
                value,
                style = GlassType.body(),
                color = c.label2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
        }
        if (trailing != null) trailing()
        if (chevron) {
            Icon(GlassIcons.ChevronRight, contentDescription = null, tint = c.neonViolet.copy(alpha = 0.85f), modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
fun GlassSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = Glass.colors
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(checked, source, glassRowIndication(), enabled, Role.Switch, onCheckedChange)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = if (subtitle != null) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leading != null) leading()
        Column(Modifier.weight(1f).graphicsLayer { alpha = if (enabled) 1f else 0.4f }) {
            Text(title, style = GlassType.body(), color = c.label)
            if (!subtitle.isNullOrEmpty()) {
                Spacer(Modifier.height(1.dp))
                Text(subtitle, style = GlassType.footnote(), color = c.label2)
            }
        }
        GlassSwitch(checked = checked, onCheckedChange = null, enabled = enabled, interactionSource = source)
    }
}

@Composable
fun GlassRadio(selected: Boolean, modifier: Modifier = Modifier) {
    val c = Glass.colors
    Box(
        modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (selected) c.tint else Color.Transparent)
            .then(if (selected) Modifier.glassRim(CircleShape, c, 1.dp) else Modifier.border(1.5.dp, c.label3, CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(GlassIcons.CheckBold, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
    }
}
