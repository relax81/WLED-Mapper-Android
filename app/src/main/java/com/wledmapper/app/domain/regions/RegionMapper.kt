package com.wledmapper.app.domain.regions

import com.wledmapper.app.domain.mapping.LedPoint
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.hypot

/**
 * Sorts the LEDs of a strip by region. The resulting 1D ledmap makes every region a contiguous range
 * of LED numbers, no matter how the strip is routed, so each region needs exactly one WLED segment.
 */
object RegionMapper {

    fun layout(project: RegionProject): RegionLayout {
        val map = ArrayList<Int>(project.ledCount)
        val segments = ArrayList<RegionSegment>()
        for (region in project.regions) {
            val ordered = orderedLeds(project, region)
            if (ordered.isEmpty()) continue
            segments += RegionSegment(region.name, region.color, map.size, map.size + ordered.size)
            map += ordered
        }
        val unassignedStart = map.size
        val known = project.regions.mapTo(HashSet()) { it.id }
        for (led in 0 until project.ledCount) {
            if (project.assignment.getOrNull(led) !in known) map += led
        }
        return RegionLayout(map, segments, unassignedStart)
    }

    /** LEDs of [region] in the order an effect runs through them. */
    fun orderedLeds(project: RegionProject, region: Region): List<Int> {
        val leds = project.ledsOf(region.id)
        if (leds.size < 2) return leds
        val aspect = project.aspectRatio
        val positions = fillGaps(project.points)
        fun x(led: Int) = (positions[led]?.x ?: 0f) * aspect
        fun y(led: Int) = positions[led]?.y ?: 0f

        // sortedBy is stable, so LEDs with equal keys keep the strip order.
        val sorted = when (region.order) {
            RegionOrder.BOTTOM_UP -> leds.sortedBy { -y(it) }
            RegionOrder.LEFT_RIGHT -> leds.sortedBy { x(it) }
            RegionOrder.CENTER_OUT -> {
                val cx = leds.map { x(it) }.average().toFloat()
                val cy = leds.map { y(it) }.average().toFloat()
                leds.sortedBy { hypot(x(it) - cx, y(it) - cy) }
            }
            RegionOrder.LINE -> {
                val line = region.line.map { PathPoint(it.x * aspect, it.y) }
                if (line.size < 2) leds else leds.sortedBy { positionOnLine(line, x(it), y(it)) }
            }
            RegionOrder.STRIP -> leds
        }
        return if (region.reversed) sorted.reversed() else sorted
    }

    /** Distance along [line] of the point on it that is closest to (x, y). */
    internal fun positionOnLine(line: List<PathPoint>, x: Float, y: Float): Float {
        var bestDistance = Float.MAX_VALUE
        var bestPosition = 0f
        var travelled = 0f
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val length = hypot(dx, dy)
            if (length == 0f) continue
            val exact = ((x - a.x) * dx + (y - a.y) * dy) / (length * length)
            val t = exact.coerceIn(0f, 1f)
            val distance = hypot(a.x + t * dx - x, a.y + t * dy - y)
            if (distance < bestDistance) {
                bestDistance = distance
                // LEDs beyond the ends of the line are still sorted by how far beyond they are.
                val beyondEnd = (travelled == 0f && exact < 0f) || (i == line.size - 2 && exact > 1f)
                bestPosition = travelled + (if (beyondEnd) exact else t) * length
            }
            travelled += length
        }
        return bestPosition
    }

    /** LEDs without a captured position are placed between their neighbors on the strip. */
    internal fun fillGaps(points: List<LedPoint?>): List<PathPoint?> {
        val result = points.map { p -> p?.let { PathPoint(it.x, it.y) } }.toMutableList()
        val known = points.indices.filter { points[it] != null }
        if (known.isEmpty()) return result
        for (i in points.indices) {
            if (points[i] != null) continue
            val next = known.binarySearch(i).inv()
            val before = known.getOrNull(next - 1)
            val after = known.getOrNull(next)
            val a = points[before ?: after!!]!!
            val b = points[after ?: before!!]!!
            val t = if (before != null && after != null) (i - before).toFloat() / (after - before) else 0f
            result[i] = PathPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        }
        return result
    }

    /** Is (x, y) inside the closed polygon? Even-odd rule. */
    fun isInside(polygon: List<PathPoint>, x: Float, y: Float): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    /** Content of the ledmapN.json. Without width and height, because it is a 1D map. */
    fun toLedMapJson(layout: RegionLayout, name: String): String = buildJsonObject {
        put("n", name)
        putJsonArray("map") { layout.map.forEach { add(it) } }
    }.toString()

    /** WLED stores names in fixed buffers of [NAME_BYTES] bytes; cut without splitting a character. */
    fun wledName(name: String): String {
        val trimmed = name.trim()
        var bytes = 0
        var end = 0
        while (end < trimmed.length) {
            val codePoint = trimmed.codePointAt(end)
            val chars = Character.charCount(codePoint)
            bytes += trimmed.substring(end, end + chars).toByteArray(Charsets.UTF_8).size
            if (bytes > NAME_BYTES) break
            end += chars
        }
        return trimmed.substring(0, end).trimEnd()
    }

    private const val NAME_BYTES = 32
}
