package com.wledmapper.app.domain.mapping

import android.graphics.Color

/**
 * Farbverlauf von unten (rot) nach oben (violett) über die Rasterzeilen.
 * Dient der optischen Kontrolle der vertikalen Sortierung – in der App und auf dem echten Strip.
 */
object TestGradient {

    /** Farbe (0xRRGGBB) für eine Zeile; row 0 ist oben, row height-1 unten. */
    fun colorForRow(row: Int, height: Int): Int {
        val fromBottom = if (height <= 1) 0f else (height - 1 - row).toFloat() / (height - 1)
        val hue = fromBottom * 280f
        return Color.HSVToColor(floatArrayOf(hue, 1f, 1f)) and 0xFFFFFF
    }
}
