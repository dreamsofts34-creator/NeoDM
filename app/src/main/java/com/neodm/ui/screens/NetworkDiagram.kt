package com.neodm.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import com.neodm.ui.components.mono
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.NeoFonts

private fun parse(d: String): Path = PathParser().parsePathString(d).toPath()

@Composable
private fun loop(durationMs: Int, animate: Boolean): State<Float> {
    if (!animate) return remember { mutableStateOf(0f) }
    return rememberInfiniteTransition(label = "net").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMs, easing = LinearEasing), RepeatMode.Restart),
        label = "net",
    )
}

/**
 * Wi-Fi + Mobile -> NeoNet animated diagram (viewBox 340 x 132).
 *
 * Bug 2 Phase A (spec 016 §7): per-lane activity inputs. Only the
 * lane in use is lit and animated; the other lane is dimmed and
 * still. [animate] is the panel-level gate (Lite mode off + a
 * download transferring); the moving dots run only on the active
 * lane. An idle panel never animates.
 */
@Composable
fun NetworkDiagram(
    wifiActive: Boolean,
    mobileActive: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val ink = Neo.colors.onPanel
    val pri = Neo.colors.pri
    val measurer = rememberTextMeasurer()
    val flow by loop(1800, animate)
    val dash by loop(1000, animate)
    val pulse by loop(2000, animate)

    val wifiLine = remember { parse("M92 32C150 32 172 57 228 61") }
    val cellLine = remember { parse("M104 100C160 100 176 74 228 70") }
    val wifiIcon = remember { parse("M2 9a15 15 0 0 1 20 0M5 13a10 10 0 0 1 14 0M8.5 16.5a5 5 0 0 1 7 0") }
    val cellIcon = remember { parse("M5 20v-3M10 20v-7M15 20v-11M20 20V5") }

    Canvas(modifier.fillMaxWidth().aspectRatio(340f / 132f)) {
        val s = size.width / 340f
        val wifiCell = if (wifiActive) 1f else .22f
        val cell = if (mobileActive) 1f else .22f
        // Keep text in drawing units: px -> sp
        val labelStyle = mono(12f, ink, FontWeight.SemiBold)
        val brandStyle = TextStyle(fontFamily = NeoFonts.Sans, fontWeight = FontWeight.Bold, color = Color.White)

        scale(s, s, pivot = Offset.Zero) {
            val dashes = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), -20f * dash)
            drawPath(wifiLine, ink.copy(alpha = .4f * wifiCell), style = Stroke(1.6f, pathEffect = dashes))
            drawPath(cellLine, pri.copy(alpha = .8f * cell), style = Stroke(1.6f, pathEffect = dashes))

            if (animate) {
                if (wifiActive) dots(wifiLine, flow, 0f, ink)
                if (mobileActive) dots(cellLine, flow, 1f / 6f, pri)
            }

            node(6f, 16f, 86f, ink, wifiCell)
            translate(15f, 20f) {
                scale(.9f, .9f, pivot = Offset.Zero) {
                    drawPath(wifiIcon, ink.copy(alpha = wifiCell), style = Stroke(1.8f, cap = StrokeCap.Round))
                }
            }
            node(6f, 84f, 98f, ink, cell)
            translate(15f, 88f) {
                scale(.9f, .9f, pivot = Offset.Zero) {
                    drawPath(cellIcon, pri.copy(alpha = cell), style = Stroke(2f, cap = StrokeCap.Round))
                }
            }

            // NeoNet pulse + box
            if (animate) {
                val k = 1f - kotlin.math.abs(pulse * 2f - 1f)
                drawRoundRect(
                    pri.copy(alpha = .8f * (1f - k)), Offset(226f, 38f), Size(104f, 54f),
                    CornerRadius(17f), style = Stroke(1f + 6f * k),
                )
            }
            drawRoundRect(pri, Offset(228f, 40f), Size(100f, 50f), CornerRadius(15f))
        }

        label(measurer, "Wi‑Fi", labelStyle.copy(color = ink.copy(alpha = wifiCell)), 12f * s, 42f * s, 32f * s)
        label(measurer, "Mobile", labelStyle.copy(color = ink.copy(alpha = cell)), 12f * s, 42f * s, 100f * s)
        val brand = measurer.measure("NeoNet", brandStyle.copy(fontSize = (16f * s).toSp(), letterSpacing = (-.4f * s).toSp()))
        drawText(brand, topLeft = Offset(278f * s - brand.size.width / 2f, 65f * s - brand.size.height / 2f))
    }
}

private fun DrawScope.label(
    measurer: TextMeasurer, text: String, style: TextStyle, sizePx: Float, x: Float, centerY: Float,
) {
    val layout = measurer.measure(text, style.copy(fontSize = sizePx.toSp()))
    drawText(layout, topLeft = Offset(x, centerY - layout.size.height / 2f))
}

private fun DrawScope.node(x: Float, y: Float, w: Float, ink: Color, alpha: Float) {
    drawRoundRect(ink.copy(alpha = .07f * alpha), Offset(x, y), Size(w, 32f), CornerRadius(10f))
    drawRoundRect(ink.copy(alpha = .4f * alpha), Offset(x, y), Size(w, 32f), CornerRadius(10f), style = Stroke(1.3f))
}

private fun DrawScope.dots(path: Path, progress: Float, offset: Float, color: Color) {
    val measure = PathMeasure().apply { setPath(path, false) }
    repeat(3) { i ->
        val t = (progress + i / 3f + offset) % 1f
        drawCircle(color, 3.2f, measure.getPosition(measure.length * t))
    }
}
