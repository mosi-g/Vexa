package dev.vexa.vpn.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val ZX = 98.5f
private const val ZY = 111f
private const val ZW = 315f
private const val ZH = 290f

private val VexaPath: Path by lazy { PathParser().parsePathString(GlassIcons.VexaMark).toPath() }

private val VexaLength: Float by lazy {
    val measure = PathMeasure()
    measure.setPath(VexaPath, false)
    measure.length
}

val GlassZShape = GenericShape { size, _ ->
    val sx = size.width / ZW
    val sy = size.height / ZH
    val src = VexaPath
    addPath(src, Offset(-ZX, -ZY))
    transform(scaleMatrix(sx, sy))
}

private fun scaleMatrix(sx: Float, sy: Float): androidx.compose.ui.graphics.Matrix =
    androidx.compose.ui.graphics.Matrix().apply { scale(sx, sy, 1f) }

enum class GlassZPhase { Off, Busy, On }

@Immutable
private data class ZLook(
    val a: Color,
    val b: Color,
    val hi: Float,
    val lo: Float,
    val shade: Float,
    val spec: Float,
    val rim: Color,
    val shadow: Color,
    val caust: Float,
    val shine: Float,
    val glowA: Color,
    val glowB: Color,
    val glowC: Color,
    val glow: Float,
)

/**
 * Minimal UI: flat solid Z. On = muted green, Busy = accent, Off = neutral
 * gray; every gloss/glow/caustic term is zero.
 */
private fun zLook(phase: GlassZPhase, dark: Boolean, tint: Color): ZLook {
    val body = when (phase) {
        GlassZPhase.On -> if (dark) Color(0xFF6FCF97) else Color(0xFF2E7D52)
        GlassZPhase.Busy -> tint
        GlassZPhase.Off -> if (dark) Color(0xFF3A4046) else Color(0xFFC9CED2)
    }
    return ZLook(
        a = body, b = body, hi = 0f, lo = 0f, shade = 0f, spec = 0f,
        rim = if (dark) Color.White.copy(alpha = 0.25f) else Color.Black.copy(alpha = 0.2f),
        shadow = Color.Transparent, caust = 0f, shine = 0f,
        glowA = Color.Transparent, glowB = Color.Transparent, glowC = Color.Transparent, glow = 0f,
    )
}

private val ShineEasing = CubicBezierEasing(0.45f, 0f, 0.2f, 1f)

private val CaustStops = arrayOf(0f to Color.Transparent, 1f to Color.Transparent)

@Composable
fun GlassZControl(
    phase: GlassZPhase,
    onClick: () -> Unit,
    label: String,
    animate: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = 176.dp,
) {
    val c = Glass.colors
    val look = zLook(phase, c.dark, c.tint)
    val spec = tween<Color>(450)
    val bodyA by animateColorAsState(look.a, spec, label = "z-a")
    val bodyB by animateColorAsState(look.b, spec, label = "z-b")
    val rim by animateColorAsState(look.rim, spec, label = "z-rim")
    val fspec = tween<Float>(450)
    val hi by animateFloatAsState(look.hi, fspec, label = "z-hi")
    val lo by animateFloatAsState(look.lo, fspec, label = "z-lo")
    val shade by animateFloatAsState(look.shade, fspec, label = "z-shade")
    val specular by animateFloatAsState(look.spec, fspec, label = "z-spec")
    val caust by animateFloatAsState(look.caust, fspec, label = "z-caust")
    val shine by animateFloatAsState(look.shine, fspec, label = "z-shine")
    val busy = phase == GlassZPhase.Busy
    val busyAlpha by animateFloatAsState(if (busy) 1f else 0f, tween(300), label = "z-busy")

    val budget = dev.vexa.vpn.ui.theme.LocalMotionBudget.current
    val ambient = animate && (busy || budget == dev.vexa.vpn.ui.theme.MotionBudget.Full)
    val motion = rememberZMotion(ambient, busy)

    val height = width * (162f / 176f)
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(width + 44.dp, height + 48.dp)
            .glassPress(source, 1.06f)
            .semantics { contentDescription = label }
            .clickable(source, null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier.size(width, height),
        ) {
            inZ(Offset.Zero, size) {
                drawPath(
                    VexaPath,
                    Brush.linearGradient(listOf(bodyA, bodyB), start = Offset(ZX, ZY), end = Offset(ZX + ZW, ZY + ZH)),
                )
                clipPath(VexaPath) {
                    val cx = -531.5f + motion.caust.value
                    drawRect(
                        Brush.horizontalGradient(*CaustStops, startX = cx, endX = cx + 1260f),
                        topLeft = Offset(ZX, ZY),
                        size = Size(ZW, ZH),
                        alpha = caust,
                    )
                    val sx = motion.shine.value
                    if (sx > -379f && sx < 379f) {
                        drawRect(
                            Brush.linearGradient(
                                0f to Color.Transparent,
                                0.4f to Color.Transparent,
                                0.5f to Color.White.copy(alpha = shine),
                                0.6f to Color.Transparent,
                                1f to Color.Transparent,
                                start = Offset(ZX + sx, ZY),
                                end = Offset(ZX + ZW + sx, ZY + 0.4f * ZH),
                            ),
                            topLeft = Offset(ZX, ZY),
                            size = Size(ZW, ZH),
                        )
                    }
                    if (busyAlpha > 0.001f) {
                        val sy = ZY + motion.scan.value
                        drawRect(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.5f to Color.White.copy(alpha = 0.7f),
                                1f to Color.Transparent,
                                startY = sy,
                                endY = sy + 64f,
                            ),
                            topLeft = Offset(ZX, sy),
                            size = Size(ZW, 64f),
                            alpha = busyAlpha,
                        )
                    }
                    drawRect(
                        Brush.radialGradient(
                            0f to Color.White.copy(alpha = specular),
                            1f to Color.White.copy(alpha = 0f),
                            center = Offset(ZX + 0.28f * ZW, ZY + 0.08f * ZH),
                            radius = 0.6f * (ZW + ZH) / 2f,
                        ),
                        topLeft = Offset(ZX, ZY),
                        size = Size(ZW, ZH),
                    )
                    drawPath(
                        VexaPath,
                        Brush.linearGradient(
                            0.45f to Color.Black.copy(alpha = 0f),
                            1f to Color.Black.copy(alpha = shade),
                            start = Offset(ZX, ZY),
                            end = Offset(ZX + ZW, ZY + ZH),
                        ),
                        style = Stroke(width = 18f, join = StrokeJoin.Round),
                    )
                    drawPath(
                        VexaPath,
                        Brush.linearGradient(
                            0f to Color.White.copy(alpha = hi),
                            0.42f to Color.White.copy(alpha = 0f),
                            0.72f to Color.White.copy(alpha = 0f),
                            1f to Color.White.copy(alpha = lo),
                            start = Offset(ZX, ZY),
                            end = Offset(ZX + ZW, ZY + ZH),
                        ),
                        style = Stroke(width = 12f, join = StrokeJoin.Round),
                    )
                }
                val unit = ZW / size.width
                drawPath(VexaPath, rim, style = Stroke(width = 1.3.dp.toPx() * unit, join = StrokeJoin.Round))
                if (busyAlpha > 0.001f) {
                    val length = VexaLength
                    drawPath(
                        VexaPath,
                        Brush.linearGradient(listOf(Color.White, c.tint), start = Offset(ZX, ZY), end = Offset(ZX + ZW, ZY + ZH)),
                        alpha = busyAlpha,
                        style = Stroke(
                            width = 6f,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = PathEffect.dashPathEffect(
                                floatArrayOf(length * 0.19f, length * 0.81f),
                                length * (1f - motion.trace.value),
                            ),
                        ),
                    )
                }
            }
        }
    }
}

private inline fun DrawScope.inZ(origin: Offset, target: Size, block: DrawScope.() -> Unit) {
    val sx = target.width / ZW
    val sy = target.height / ZH
    withTransform({
        translate(origin.x, origin.y)
        scale(sx, sy, Offset.Zero)
        translate(-ZX, -ZY)
    }, block)
}

private class ZMotion(
    val caust: State<Float>,
    val shine: State<Float>,
    val scan: State<Float>,
    val trace: State<Float>,
    val breathe: State<Float>,
)

@Composable
private fun rememberZMotion(animate: Boolean, busy: Boolean): ZMotion {
    if (!animate) {
        return remember {
            ZMotion(
                caust = mutableFloatStateOf(157f),
                shine = mutableFloatStateOf(-400f),
                scan = mutableFloatStateOf(113f),
                trace = mutableFloatStateOf(0f),
                breathe = mutableFloatStateOf(0.75f),
            )
        }
    }
    val transition = rememberInfiniteTransition(label = "glass-z")
    val caust = transition.animateFloat(
        0f,
        315f,
        infiniteRepeatable(tween(7000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "z-caustics",
    )
    val slow = transition.animateFloat(0f, 1f, infiniteRepeatable(tween(4400, easing = LinearEasing)), label = "z-shine-slow")
    val fast = transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1700, easing = LinearEasing)), label = "z-shine-fast")
    val scan = transition.animateFloat(
        -20f,
        250f,
        infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "z-scan",
    )
    val trace = transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "z-trace")
    val breathe = transition.animateFloat(
        0.45f,
        0.9f,
        infiniteRepeatable(tween(3200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "z-breathe",
    )
    val shine = remember(busy) {
        androidx.compose.runtime.derivedStateOf {
            val t = (if (busy) fast else slow).value
            if (t < 0.55f) -380f + 760f * ShineEasing.transform(t / 0.55f) else 380f
        }
    }
    return remember(caust, shine, scan, trace, breathe) { ZMotion(caust, shine, scan, trace, breathe) }
}

@Composable
fun GlassZMark(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = minOf(size.width / ZW, size.height / ZH)
        val dx = (size.width - ZW * s) / 2f
        val dy = (size.height - ZH * s) / 2f
        withTransform({
            translate(dx, dy)
            scale(s, s, Offset.Zero)
            translate(-ZX, -ZY)
        }) {
            drawPath(VexaPath, color)
        }
    }
}

/** Vexa's V mark, flat single accent colour (minimal UI: no glow/gradient). */
@Composable
fun GlassVMark(modifier: Modifier = Modifier) {
    val color = Glass.colors.tint
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val leftTop = Offset(w * 0.08f, h * 0.10f)
        val bottom = Offset(w * 0.50f, h * 0.92f)
        val rightTop = Offset(w * 0.92f, h * 0.10f)
        val stroke = (w * 0.20f).coerceAtLeast(2f)
        drawLine(color, leftTop, bottom, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, bottom, rightTop, strokeWidth = stroke, cap = StrokeCap.Round)
    }
}
