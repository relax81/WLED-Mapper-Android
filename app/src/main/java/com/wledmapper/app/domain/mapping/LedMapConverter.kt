package com.wledmapper.app.domain.mapping

import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Konvertiert die gemessenen LED-Positionen in ein 2D-Raster und erzeugt die `ledmap.json`.
 *
 * Ablauf:
 * 1. Normalisierung aller gültigen Punkte auf deren Bounding-Box (optional X/Y gespiegelt).
 * 2. Zuordnung jeder LED zur nächstgelegenen Zelle (col, row).
 * 3. Kollisionsauflösung: Ist die Zelle belegt, wird per BFS (8er-Nachbarschaft, Ring für Ring)
 *    die nächstgelegene freie Zelle gesucht. Innerhalb eines Rings gewinnt die Zelle mit dem
 *    geringsten euklidischen Abstand zur exakten (kontinuierlichen) Position.
 * 4. Leere Zellen erhalten -1.
 */
object LedMapConverter {

    private val json = Json { encodeDefaults = true }

    fun convert(points: List<LedPoint?>, config: GridConfig): LedMapResult {
        val width = config.width.coerceAtLeast(1)
        val height = config.height.coerceAtLeast(1)
        val cellCount = width * height
        val map = IntArray(cellCount) { -1 }
        val occupied = BooleanArray(cellCount)
        val cellOfLed = LinkedHashMap<Int, Int>()
        val moved = ArrayList<Int>()
        val dropped = ArrayList<Int>()
        val farMoved = ArrayList<Int>()
        var maxDisplacement = 0f

        val valid = points.filterNotNull().sortedBy { it.index }
        val unmapped = points.indices.filter { points[it] == null }

        if (valid.isEmpty()) {
            return LedMapResult(width, height, map, cellOfLed, moved, unmapped, dropped)
        }

        val minX = valid.minOf { it.x }
        val maxX = valid.maxOf { it.x }
        val minY = valid.minOf { it.y }
        val maxY = valid.maxOf { it.y }
        val spanX = maxX - minX
        val spanY = maxY - minY

        for (point in valid) {
            var nx = if (spanX > EPSILON) (point.x - minX) / spanX else 0.5f
            var ny = if (spanY > EPSILON) (point.y - minY) / spanY else 0.5f
            if (config.flipX) nx = 1f - nx
            if (config.flipY) ny = 1f - ny

            // Kontinuierliche Rasterposition und nächstgelegene Zelle.
            val fx = nx * (width - 1)
            val fy = ny * (height - 1)
            val col = fx.roundToInt().coerceIn(0, width - 1)
            val row = fy.roundToInt().coerceIn(0, height - 1)

            val cell = findNearestFree(occupied, width, height, col, row, fx, fy)
            if (cell < 0) {
                dropped += point.index
                continue
            }
            if (cell != row * width + col) {
                moved += point.index
                // Abstand zwischen exakter Position und tatsächlicher Zelle (in Zellen)
                val displacement = kotlin.math.hypot((cell % width) - fx, (cell / width) - fy)
                if (displacement > maxDisplacement) maxDisplacement = displacement
                if (displacement > FAR_DISPLACEMENT) farMoved += point.index
            }
            occupied[cell] = true
            map[cell] = point.index
            cellOfLed[point.index] = cell
        }

        return LedMapResult(width, height, map, cellOfLed, moved, unmapped, dropped, farMoved, maxDisplacement)
    }

    /** BFS über das Raster: nächstgelegene freie Zelle oder -1, falls das Raster voll ist. */
    internal fun findNearestFree(
        occupied: BooleanArray,
        width: Int,
        height: Int,
        startCol: Int,
        startRow: Int,
        exactX: Float,
        exactY: Float,
    ): Int {
        val start = startRow * width + startCol
        if (!occupied[start]) return start

        val visited = BooleanArray(occupied.size)
        val queue = ArrayDeque<Int>()
        visited[start] = true
        queue.addLast(start)

        while (queue.isNotEmpty()) {
            var best = -1
            var bestDistance = Float.MAX_VALUE
            repeat(queue.size) {
                val cell = queue.removeFirst()
                val col = cell % width
                val row = cell / width
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nc = col + dx
                        val nr = row + dy
                        if (nc !in 0 until width || nr !in 0 until height) continue
                        val neighbor = nr * width + nc
                        if (visited[neighbor]) continue
                        visited[neighbor] = true
                        if (!occupied[neighbor]) {
                            val ddx = nc - exactX
                            val ddy = nr - exactY
                            val distance = ddx * ddx + ddy * ddy
                            if (distance < bestDistance) {
                                bestDistance = distance
                                best = neighbor
                            }
                        }
                        queue.addLast(neighbor)
                    }
                }
            }
            if (best >= 0) return best
        }
        return -1
    }

    fun toLedMapFile(result: LedMapResult, name: String = "wled-mapper"): LedMapFile =
        LedMapFile(n = name, width = result.width, height = result.height, map = result.map.toList())

    fun toJson(result: LedMapResult, name: String = "wled-mapper"): String =
        json.encodeToString(LedMapFile.serializer(), toLedMapFile(result, name))

    /**
     * Schlägt eine Rastergröße (width, height) aus den gemessenen Punkten vor.
     *
     * Der LED-Abstand wird als Median der Distanzen zwischen aufeinanderfolgenden LEDs (i, i+1)
     * geschätzt – benachbarte Indizes liegen auf dem Strip physisch nebeneinander. Daraus ergibt sich
     * eine Rasterzelle pro LED-Abstand. Reicht die Zellenzahl nicht für alle LEDs, wird das Raster
     * im gleichen Seitenverhältnis vergrößert.
     *
     * x und y sind jeweils auf Bildbreite bzw. -höhe normalisiert. [aspectRatio] (Breite / Höhe des Bilds)
     * bringt beide auf denselben Maßstab, sonst wären Abstände im Hochkant-Bild verzerrt.
     *
     * Der Vorschlag bleibt bei höchstens [maxCells] Zellen (mehr kann WLED nicht laden), sofern alle LEDs
     * hineinpassen.
     */
    fun suggestGridSize(
        points: List<LedPoint?>,
        aspectRatio: Float = 1f,
        maxCells: Int = DEFAULT_MAX_CELLS,
    ): Pair<Int, Int>? {
        val ledCount = points.count { it != null }
        val base = limitCells(baseGridSize(points, aspectRatio) ?: return null, ledCount, maxCells)
        // Dichte Bereiche (viele LEDs auf engem Raum) laufen in einem zu groben
        // Raster über: Die BFS-Kollisionsauflösung schiebt LEDs dann mehrere Zellen weit weg. Deshalb
        // wird das Raster schrittweise vergrößert, bis keine LED weiter als eine Nachbarzelle wandert.
        var best: Pair<Int, Int> = base
        var bestDisplacement = Float.MAX_VALUE
        for (scale in GRID_SCALES) {
            val w = kotlin.math.ceil(base.first * scale).toInt().coerceIn(1, MAX_GRID_SIZE)
            val h = kotlin.math.ceil(base.second * scale).toInt().coerceIn(1, MAX_GRID_SIZE)
            val limit = minOf(ledCount * MAX_CELLS_PER_LED, maxCells)
            if (w * h > max(limit, base.first * base.second)) break
            val result = convert(points, GridConfig(w, h))
            if (result.droppedLeds.isNotEmpty()) continue
            if (result.maxDisplacement <= FAR_DISPLACEMENT) return w to h
            if (result.maxDisplacement < bestDisplacement - 0.01f) {
                bestDisplacement = result.maxDisplacement
                best = w to h
            }
        }
        return best
    }

    /** Verkleinert das Raster im gleichen Seitenverhältnis auf [maxCells], falls die LEDs dann noch passen. */
    private fun limitCells(size: Pair<Int, Int>, ledCount: Int, maxCells: Int): Pair<Int, Int> {
        val (w, h) = size
        if (w * h <= maxCells) return size
        val scale = kotlin.math.sqrt(maxCells.toFloat() / (w * h))
        val limitedW = (w * scale).toInt().coerceAtLeast(1)
        val limitedH = minOf((h * scale).toInt().coerceAtLeast(1), maxCells / limitedW)
        return if (limitedW * limitedH >= ledCount) limitedW to limitedH else size
    }

    /** Rastergröße aus dem mittleren LED-Abstand (ohne Rücksicht auf dichte Bereiche). */
    internal fun baseGridSize(points: List<LedPoint?>, aspectRatio: Float = 1f): Pair<Int, Int>? {
        val valid = points.filterNotNull().sortedBy { it.index }
        if (valid.size < 2) return null
        val spanX = (valid.maxOf { it.x } - valid.minOf { it.x }) * aspectRatio
        val spanY = valid.maxOf { it.y } - valid.minOf { it.y }

        val neighborDistances = ArrayList<Float>()
        for (i in 1 until valid.size) {
            val a = valid[i - 1]
            val b = valid[i]
            if (b.index != a.index + 1) continue
            val d = kotlin.math.hypot((b.x - a.x) * aspectRatio, b.y - a.y)
            if (d > EPSILON) neighborDistances += d
        }
        val pitch = if (neighborDistances.size >= 2) {
            neighborDistances.sorted()[neighborDistances.size / 2]
        } else {
            // Fallback: Fläche gleichmäßig auf alle LEDs verteilen.
            kotlin.math.sqrt((max(spanX, EPSILON) * max(spanY, EPSILON)) / valid.size)
        }
        if (pitch <= EPSILON) return null

        var width = (spanX / pitch).roundToInt() + 1
        var height = (spanY / pitch).roundToInt() + 1
        val needed = valid.size
        if (width * height < needed) {
            val scale = kotlin.math.sqrt(needed.toFloat() / (width * height))
            width = kotlin.math.ceil(width * scale).toInt()
            height = kotlin.math.ceil(height * scale).toInt()
        }
        return width.coerceIn(1, MAX_GRID_SIZE) to height.coerceIn(1, MAX_GRID_SIZE)
    }

    const val MAX_GRID_SIZE = 128

    /** Größte ledmap, die ein ESP32 mit WLED 0.15 vollständig lädt (siehe WledRepository.maxLedMapCells). */
    const val DEFAULT_MAX_CELLS = 2000

    /** Ab dieser Verschiebung (in Zellen) gilt eine LED als "weit verschoben" (> diagonale Nachbarzelle). */
    const val FAR_DISPLACEMENT = 1.5f
    private val GRID_SCALES = floatArrayOf(1f, 1.15f, 1.3f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)
    private const val MAX_CELLS_PER_LED = 12
    private const val EPSILON = 1e-4f
}
