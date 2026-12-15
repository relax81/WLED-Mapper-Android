package com.wledmapper.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wledmapper.app.camera.CoordinateTransform
import com.wledmapper.app.camera.FrameResult
import com.wledmapper.app.domain.mapping.LedPoint
import com.wledmapper.app.domain.mapping.PointSource
import com.wledmapper.app.ui.theme.LedCurrent
import com.wledmapper.app.ui.theme.LedGlow
import com.wledmapper.app.ui.theme.LedManual

/**
 * Overlay über dem Kamera-Preview: Schwellenwert-Maske, aktuell erkannter Punkt, alle bisher
 * erfassten LEDs (mit Index und Verbindungslinien) sowie Touch-to-Place.
 *
 * Alle Koordinaten sind auf den sichtbaren Preview-Ausschnitt normalisiert (siehe CameraPreview),
 * daher genügt eine Multiplikation mit der Canvas-Größe.
 */
@Composable
fun DetectionOverlay(
    frame: FrameResult?,
    showMask: Boolean,
    modifier: Modifier = Modifier,
    points: List<LedPoint?> = emptyList(),
    highlightIndex: Int? = null,
    onTap: ((Float, Float) -> Unit)? = null,
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember {
        TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
    val tapHandler = rememberUpdatedState(onTap)
    val validPoints = remember(points) { points.filterNotNull() }
    val drawLabels = validPoints.size <= MAX_LABELS

    val tapModifier = if (onTap != null) {
        Modifier.pointerInput(Unit) {
            detectTapGestures { offset ->
                val p = CoordinateTransform.viewToNormalized(
                    offset.x,
                    offset.y,
                    size.width.toFloat(),
                    size.height.toFloat(),
                )
                tapHandler.value?.invoke(p.x, p.y)
            }
        }
    } else {
        Modifier
    }

    Canvas(modifier = modifier.then(tapModifier)) {
        // 1. Live-Maske aller Pixel über dem Schwellenwert
        val mask = frame?.mask
        if (showMask && mask != null) {
            drawImage(
                image = mask.asImageBitmap(),
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(mask.width, mask.height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                filterQuality = FilterQuality.None,
            )
        }

        // 2. Verbindungslinien zwischen aufeinanderfolgenden erfassten LEDs
        if (validPoints.size >= 2) {
            val path = Path()
            validPoints.forEachIndexed { i, p ->
                val o = p.toOffset(this)
                if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            }
            drawPath(path, color = LedGlow.copy(alpha = 0.45f), style = Stroke(width = 1.5.dp.toPx()))
        }

        // 3. Erfasste LEDs als leuchtende Marker
        val radius = 5.dp.toPx()
        for (p in validPoints) {
            val center = p.toOffset(this)
            val color = if (p.source == PointSource.MANUAL) LedManual else LedGlow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = 0.8f), Color.Transparent),
                    center = center,
                    radius = radius * 2.4f,
                ),
                radius = radius * 2.4f,
                center = center,
            )
            drawCircle(color = color, radius = radius * 0.55f, center = center)
            if (drawLabels) {
                drawText(
                    textMeasurer = textMeasurer,
                    text = p.index.toString(),
                    topLeft = Offset(center.x + radius, center.y - radius * 2f),
                    style = labelStyle,
                )
            }
        }

        // 4. Aktuelle Live-Erkennung (Fadenkreuz)
        if (frame != null && frame.detected) {
            val c = Offset(frame.x * size.width, frame.y * size.height)
            val r = 14.dp.toPx()
            drawCircle(color = LedCurrent, radius = r, center = c, style = Stroke(width = 2.dp.toPx()))
            drawLine(LedCurrent, Offset(c.x - r * 1.6f, c.y), Offset(c.x - r * 0.6f, c.y), strokeWidth = 2.dp.toPx())
            drawLine(LedCurrent, Offset(c.x + r * 0.6f, c.y), Offset(c.x + r * 1.6f, c.y), strokeWidth = 2.dp.toPx())
            drawLine(LedCurrent, Offset(c.x, c.y - r * 1.6f), Offset(c.x, c.y - r * 0.6f), strokeWidth = 2.dp.toPx())
            drawLine(LedCurrent, Offset(c.x, c.y + r * 0.6f), Offset(c.x, c.y + r * 1.6f), strokeWidth = 2.dp.toPx())
            if (highlightIndex != null) {
                drawText(
                    textMeasurer = textMeasurer,
                    text = "#$highlightIndex",
                    topLeft = Offset(c.x + r * 1.2f, c.y + r * 0.8f),
                    style = labelStyle.copy(color = LedCurrent, fontSize = 13.sp),
                )
            }
        }
    }
}

private fun LedPoint.toOffset(scope: DrawScope): Offset =
    Offset(x * scope.size.width, y * scope.size.height)

private const val MAX_LABELS = 400
