package com.wledmapper.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wledmapper.app.domain.mapping.LedPoint
import com.wledmapper.app.domain.regions.PathPoint
import com.wledmapper.app.domain.regions.RegionMapper
import com.wledmapper.app.domain.regions.RegionProject
import com.wledmapper.app.ui.RegionTool
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Zoom and position of the photo. [offset] is the shift in pixels after scaling around the origin. */
data class ViewTransform(val scale: Float = 1f, val offset: Offset = Offset.Zero)

/** What the gestures on the photo do. LED lists contain physical indices. */
interface RegionCanvasActions {
    fun beginStroke()
    fun paint(leds: List<Int>)
    fun endStroke()
    fun cancelStroke()
    fun tapLeds(leds: List<Int>)
    fun drawLine(line: List<PathPoint>)
}

/**
 * Photo with LEDs and regions. One finger (or a pen) uses the current [tool], two fingers zoom and move.
 */
@Composable
fun RegionCanvas(
    project: RegionProject,
    photo: ImageBitmap?,
    selectedRegionId: Int?,
    tool: RegionTool,
    brushDp: Float,
    transform: ViewTransform,
    onTransform: (ViewTransform) -> Unit,
    actions: RegionCanvasActions,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val order = remember(project, selectedRegionId) {
        project.region(selectedRegionId)?.let { RegionMapper.orderedLeds(project, it) }.orEmpty()
    }
    val currentProject by rememberUpdatedState(project)
    val currentTransform by rememberUpdatedState(transform)
    val currentActions by rememberUpdatedState(actions)
    val currentOnTransform by rememberUpdatedState(onTransform)
    val currentBrush by rememberUpdatedState(brushDp)
    val trace = remember { mutableStateListOf<Offset>() }
    var brushPosition by remember { mutableStateOf<Offset?>(null) }

    // While painting, the finger hides the brush. So show its size on the photo when it is changed.
    var shownBrush by remember { mutableFloatStateOf(brushDp) }
    val previewBrush = brushDp != shownBrush
    LaunchedEffect(brushDp) {
        if (brushDp != shownBrush) {
            delay(BRUSH_PREVIEW_MS)
            shownBrush = brushDp
        }
    }

    Canvas(
        modifier = modifier
            .clipToBounds()
            .pointerInput(tool, project.id) {
                val canvas = Size(size.width.toFloat(), size.height.toFloat())
                fun image() = imageRect(canvas, currentProject.aspectRatio, currentTransform)
                fun ledsWithin(a: Offset, b: Offset, radius: Float): List<Int> {
                    val rect = image()
                    return currentProject.points.filterNotNull()
                        .filter { distanceToSegment(it.on(rect), a, b) <= radius }
                        .map { it.index }
                }

                awaitEachGesture {
                    val down = awaitFirstDown()
                    // With a pen only the pen counts, so the palm may rest on the screen.
                    val pen = down.type == PointerType.Stylus
                    var view = currentTransform
                    var drawing = true
                    var last = down.position
                    val painting = tool == RegionTool.BRUSH || tool == RegionTool.ERASER
                    val tracing = tool == RegionTool.LASSO || tool == RegionTool.LINE
                    trace.clear()
                    if (tracing) trace += last
                    if (painting) {
                        currentActions.beginStroke()
                        currentActions.paint(ledsWithin(last, last, currentBrush.dp.toPx()))
                        brushPosition = last
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed && (!pen || it.type == PointerType.Stylus) }
                            if (pressed.size >= 2) {
                                if (drawing) {
                                    drawing = false
                                    trace.clear()
                                    brushPosition = null
                                    if (painting) currentActions.cancelStroke()
                                }
                                val centroid = event.calculateCentroid(useCurrent = false)
                                if (centroid.isSpecified) {
                                    view = view.zoomed(centroid, event.calculatePan(), event.calculateZoom(), canvas)
                                    currentOnTransform(view)
                                }
                            } else if (pressed.isEmpty()) {
                                if (drawing) {
                                    drawing = false
                                    if (painting) currentActions.endStroke()
                                    val rect = image()
                                    val shape = trace.map { it.normalizedTo(rect) }
                                    when (tool) {
                                        RegionTool.LASSO -> {
                                            currentActions.beginStroke()
                                            currentActions.paint(
                                                currentProject.points.filterNotNull()
                                                    .filter { RegionMapper.isInside(shape, it.x, it.y) }
                                                    .map { it.index },
                                            )
                                            currentActions.endStroke()
                                        }
                                        RegionTool.LINE -> currentActions.drawLine(shape)
                                        RegionTool.TAP, RegionTool.STRIP -> {
                                            val hits = ledsWithin(last, last, TAP_RADIUS_DP.dp.toPx())
                                                .sortedBy { (currentProject.points[it]!!.on(rect) - last).getDistance() }
                                            if (hits.isNotEmpty()) currentActions.tapLeds(hits)
                                        }
                                        else -> Unit
                                    }
                                }
                                break
                            } else if (drawing) {
                                val position = pressed.first().position
                                if (painting) {
                                    currentActions.paint(ledsWithin(last, position, currentBrush.dp.toPx()))
                                    brushPosition = position
                                }
                                if (tracing && (position - trace.last()).getDistance() > TRACE_STEP_DP.dp.toPx()) {
                                    trace += position
                                }
                                last = position
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } finally {
                        // Also reached if the gesture is aborted, e.g. by leaving the screen.
                        if (drawing && painting) currentActions.endStroke()
                        trace.clear()
                        brushPosition = null
                    }
                }
            },
    ) {
        val rect = imageRect(size, project.aspectRatio, transform)
        drawPhoto(photo, rect)
        drawRegions(project, selectedRegionId, rect)
        drawOrder(project, order, rect)
        drawLeds(project, selectedRegionId, rect, textMeasurer, labels = transform.scale >= LABEL_MIN_SCALE)

        if (trace.size >= 2) {
            val path = Path().apply {
                trace.forEachIndexed { i, o -> if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
                if (tool == RegionTool.LASSO) close()
            }
            if (tool == RegionTool.LASSO) drawPath(path, Color.White.copy(alpha = 0.15f))
            drawPath(path, Color.White, style = Stroke(2.dp.toPx()))
        }
        (brushPosition ?: center.takeIf { previewBrush })?.let {
            drawCircle(Color.White.copy(alpha = 0.2f), brushDp.dp.toPx(), it)
            drawCircle(Color.White, brushDp.dp.toPx(), it, style = Stroke(1.5.dp.toPx()))
        }
    }
}

/** Enlarged view of LEDs that are too close together to be hit with a finger. */
@Composable
fun LedMagnifier(
    project: RegionProject,
    photo: ImageBitmap?,
    selectedRegionId: Int?,
    leds: List<Int>,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val currentProject by rememberUpdatedState(project)
    fun view(size: Size) = magnifierTransform(leds.mapNotNull { currentProject.points[it] }, size, currentProject.aspectRatio)

    Canvas(
        modifier = modifier
            .clipToBounds()
            .pointerInput(leds) {
                awaitEachGesture {
                    val position = awaitFirstDown().position
                    val canvas = Size(size.width.toFloat(), size.height.toFloat())
                    val rect = imageRect(canvas, currentProject.aspectRatio, view(canvas))
                    val nearest = currentProject.points.filterNotNull()
                        .minByOrNull { (it.on(rect) - position).getDistance() } ?: return@awaitEachGesture
                    if ((nearest.on(rect) - position).getDistance() <= MAGNIFIER_RADIUS_DP.dp.toPx()) onToggle(nearest.index)
                }
            },
    ) {
        val rect = imageRect(size, project.aspectRatio, view(size))
        drawPhoto(photo, rect)
        drawLeds(project, selectedRegionId, rect, textMeasurer, labels = true, radiusDp = 9f)
    }
}

// ------------------------------------------------------------------------------------- Geometry

/** Position of the whole photo on the canvas: fitted and centered, then zoomed. */
private fun imageRect(canvas: Size, aspectRatio: Float, view: ViewTransform): Rect {
    val width = minOf(canvas.width, canvas.height * aspectRatio)
    val height = width / aspectRatio
    val origin = Offset((canvas.width - width) / 2f, (canvas.height - height) / 2f)
    return Rect(origin * view.scale + view.offset, Size(width * view.scale, height * view.scale))
}

private fun ViewTransform.zoomed(centroid: Offset, pan: Offset, zoom: Float, canvas: Size): ViewTransform {
    val newScale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
    val moved = (offset - centroid) * (newScale / scale) + centroid + pan
    // The canvas always stays inside the zoomed area, so the photo cannot get lost.
    return ViewTransform(
        newScale,
        Offset(
            moved.x.coerceIn(canvas.width * (1f - newScale), 0f),
            moved.y.coerceIn(canvas.height * (1f - newScale), 0f),
        ),
    )
}

/** Zooms so far that the two closest of the given LEDs are comfortably apart. */
private fun magnifierTransform(points: List<LedPoint>, canvas: Size, aspectRatio: Float): ViewTransform {
    if (points.isEmpty() || canvas.width <= 0f || canvas.height <= 0f) return ViewTransform()
    val rect = imageRect(canvas, aspectRatio, ViewTransform())
    val positions = points.map { it.on(rect) }
    val spanX = positions.maxOf { it.x } - positions.minOf { it.x }
    val spanY = positions.maxOf { it.y } - positions.minOf { it.y }
    val scale = minOf(canvas.width * 0.7f / maxOf(spanX, 1f), canvas.height * 0.7f / maxOf(spanY, 1f))
        .coerceIn(2f, MAX_MAGNIFIER_ZOOM)
    val center = Offset(
        (positions.maxOf { it.x } + positions.minOf { it.x }) / 2f,
        (positions.maxOf { it.y } + positions.minOf { it.y }) / 2f,
    )
    return ViewTransform(scale, Offset(canvas.width / 2f, canvas.height / 2f) - center * scale)
}

private fun LedPoint.on(rect: Rect) = Offset(rect.left + x * rect.width, rect.top + y * rect.height)

private fun PathPoint.on(rect: Rect) = Offset(rect.left + x * rect.width, rect.top + y * rect.height)

private fun Offset.normalizedTo(rect: Rect) = PathPoint((x - rect.left) / rect.width, (y - rect.top) / rect.height)

private fun distanceToSegment(p: Offset, a: Offset, b: Offset): Float {
    val d = b - a
    val lengthSquared = d.getDistanceSquared()
    if (lengthSquared == 0f) return (p - a).getDistance()
    val t = (((p.x - a.x) * d.x + (p.y - a.y) * d.y) / lengthSquared).coerceIn(0f, 1f)
    return (a + d * t - p).getDistance()
}

// ------------------------------------------------------------------------------------- Drawing

private fun DrawScope.drawPhoto(photo: ImageBitmap?, rect: Rect) {
    drawRect(Color(0xFF15191E), rect.topLeft, rect.size)
    if (photo == null) return
    drawImage(
        image = photo,
        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
        dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
    )
    // Darkened, so that points and areas stand out.
    drawRect(Color.Black.copy(alpha = 0.45f), rect.topLeft, rect.size)
}

/** Translucent areas: a disc around every LED of a region, about as large as the LED spacing. */
private fun DrawScope.drawRegions(project: RegionProject, selectedRegionId: Int?, rect: Rect) {
    val radius = (areaRadius(project) * rect.height).coerceIn(8.dp.toPx(), 60.dp.toPx())
    for (region in project.regions) {
        val path = Path()
        for (led in project.ledsOf(region.id)) {
            val center = project.points[led]?.on(rect) ?: continue
            // One path per region: overlapping discs do not add up to a darker color.
            path.addOval(Rect(center, radius))
        }
        drawPath(path, displayColor(region.color).copy(alpha = if (region.id == selectedRegionId) 0.4f else 0.22f))
    }
}

/** Median distance between neighbors on the strip, relative to the height of the photo. */
private fun areaRadius(project: RegionProject): Float {
    val distances = project.points.zipWithNext { a, b ->
        if (a == null || b == null) null
        else Offset((a.x - b.x) * project.aspectRatio, a.y - b.y).getDistance()
    }.filterNotNull().sorted()
    return if (distances.isEmpty()) 0.03f else distances[distances.size / 2] * 0.8f
}

private fun DrawScope.drawOrder(project: RegionProject, order: List<Int>, rect: Rect) {
    val positions = order.mapNotNull { project.points[it]?.on(rect) }
    if (positions.size < 2) return
    val path = Path().apply {
        positions.forEachIndexed { i, o -> if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
    }
    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
    drawPath(path, Color.White.copy(alpha = 0.7f), style = Stroke(1.5.dp.toPx(), pathEffect = dash))
    drawCircle(Color.White, 10.dp.toPx(), positions.first(), style = Stroke(2.dp.toPx()))
}

private fun DrawScope.drawLeds(
    project: RegionProject,
    selectedRegionId: Int?,
    rect: Rect,
    textMeasurer: TextMeasurer,
    labels: Boolean,
    radiusDp: Float = 4.5f,
) {
    val radius = radiusDp.dp.toPx()
    val labelStyle = TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    val colors = project.regions.associate { it.id to displayColor(it.color) }
    for (point in project.points) {
        if (point == null) continue
        val center = point.on(rect)
        if (center.x < -radius || center.y < -radius || center.x > size.width + radius || center.y > size.height + radius) {
            continue
        }
        val regionId = project.assignment[point.index]
        drawCircle(Color.Black, radius + 1.5.dp.toPx(), center)
        drawCircle(colors[regionId] ?: Color(0xFF9E9E9E), radius, center)
        if (regionId == selectedRegionId && regionId != RegionProject.UNASSIGNED) {
            drawCircle(Color.White, radius + 1.5.dp.toPx(), center, style = Stroke(1.dp.toPx()))
        }
        if (labels) {
            val text = textMeasurer.measure(point.index.toString(), labelStyle)
            drawText(text, topLeft = Offset(center.x + radius + 2.dp.toPx(), center.y - text.size.height / 2f))
        }
    }
}

/** 0xRRGGBB as an opaque color. */
internal fun displayColor(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

private const val TAP_RADIUS_DP = 18f
private const val MAGNIFIER_RADIUS_DP = 36f
private const val BRUSH_PREVIEW_MS = 1500L
private const val TRACE_STEP_DP = 3f
private const val MAX_ZOOM = 12f
private const val MAX_MAGNIFIER_ZOOM = 60f
private const val LABEL_MIN_SCALE = 2.5f
