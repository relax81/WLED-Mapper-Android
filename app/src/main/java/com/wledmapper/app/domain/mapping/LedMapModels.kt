package com.wledmapper.app.domain.mapping

import kotlinx.serialization.Serializable

enum class PointSource { DETECTED, MANUAL }

/** Erfasste Position einer physischen LED, normalisiert auf den sichtbaren Kamera-Ausschnitt. */
@Serializable
data class LedPoint(
    val index: Int,
    val x: Float,
    val y: Float,
    val source: PointSource = PointSource.DETECTED,
)

data class GridConfig(
    val width: Int = 16,
    val height: Int = 32,
    val flipX: Boolean = false,
    val flipY: Boolean = false,
)

/** Ergebnis der Konvertierung in ein `width x height`-Raster. */
class LedMapResult(
    val width: Int,
    val height: Int,
    /** Zeilenweise (row * width + col): physischer LED-Index oder -1. */
    val map: IntArray,
    /** LED-Index → Zellindex (row * width + col). */
    val cellOfLed: Map<Int, Int>,
    /** LEDs, die wegen einer Kollision auf eine Nachbarzelle verschoben wurden. */
    val movedLeds: List<Int>,
    /** LEDs ohne erfasste Position (beim Scan übersprungen). */
    val unmappedLeds: List<Int>,
    /** LEDs, für die im Raster kein Platz mehr war (mehr LEDs als Zellen). */
    val droppedLeds: List<Int>,
    /** LEDs, die mehr als eine (diagonale) Nachbarzelle von ihrer echten Position entfernt liegen. */
    val farMovedLeds: List<Int> = emptyList(),
    /** Größte Verschiebung einer LED in Zellen. */
    val maxDisplacement: Float = 0f,
) {
    val placedCount: Int get() = cellOfLed.size
    fun rowOf(ledIndex: Int): Int? = cellOfLed[ledIndex]?.let { it / width }
    fun colOf(ledIndex: Int): Int? = cellOfLed[ledIndex]?.let { it % width }
}

/** Dateiformat von WLEDs `ledmap.json`. */
@Serializable
data class LedMapFile(
    val n: String = "wled-mapper",
    val width: Int,
    val height: Int,
    val map: List<Int>,
)
