package com.wledmapper.app.domain.mapping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedMapConverterTest {

    @Test
    fun `serpentine 4x4 maps every led to a unique cell`() {
        val points = (0 until 16).map { i ->
            val row = i / 4
            val colInRow = i % 4
            val col = if (row % 2 == 0) colInRow else 3 - colInRow
            LedPoint(i, 0.1f + col * 0.2f, 0.2f + row * 0.15f)
        }
        val result = LedMapConverter.convert(points, GridConfig(4, 4))
        assertEquals(16, result.placedCount)
        assertTrue(result.movedLeds.isEmpty())
        assertEquals(listOf(0, 1, 2, 3, 7, 6, 5, 4, 8, 9, 10, 11, 15, 14, 13, 12), result.map.toList())
    }

    @Test
    fun `collision moves second led to nearest free neighbour`() {
        val points = listOf(
            LedPoint(0, 0f, 0f),
            LedPoint(1, 0.5f, 0.5f),
            LedPoint(2, 0.52f, 0.5f),
            LedPoint(3, 1f, 1f),
        )
        val result = LedMapConverter.convert(points, GridConfig(3, 3))
        assertEquals(4, result.placedCount)
        assertEquals(listOf(2), result.movedLeds)
        assertEquals(1, result.map[4])
        assertEquals(2, result.map[5]) // rechts daneben, da exakte Position leicht rechts liegt
        assertEquals(-1, result.map[1])
    }

    @Test
    fun `unmapped and flipped`() {
        val points = listOf(LedPoint(0, 0f, 0f), null, LedPoint(2, 1f, 0f))
        val result = LedMapConverter.convert(points, GridConfig(2, 1, flipX = true))
        assertEquals(listOf(1), result.unmappedLeds)
        assertEquals(listOf(2, 0), result.map.toList())
    }

    @Test
    fun `json output has wled ledmap format`() {
        val result = LedMapConverter.convert(listOf(LedPoint(0, 0f, 0f), LedPoint(1, 1f, 1f)), GridConfig(2, 2))
        assertEquals(
            """{"n":"wled-mapper","width":2,"height":2,"map":[0,-1,-1,1]}""",
            LedMapConverter.toJson(result),
        )
    }

    @Test
    fun `full grid drops overflow leds`() {
        val points = (0 until 5).map { LedPoint(it, 0.5f, 0.5f) }
        val result = LedMapConverter.convert(points, GridConfig(2, 2))
        assertEquals(4, result.placedCount)
        assertEquals(listOf(4), result.droppedLeds)
    }

    @Test
    fun `grid size is suggested from led pitch`() {
        // Serpentine 10 x 5 mit 0,1 Abstand → Vorschlag 10 x 5
        val points = (0 until 50).map { i ->
            val row = i / 10
            val c = i % 10
            val col = if (row % 2 == 0) c else 9 - c
            LedPoint(i, col * 0.1f, row * 0.1f)
        }
        assertEquals(10 to 5, LedMapConverter.suggestGridSize(points))
    }

    @Test
    fun `grid size suggestion respects portrait aspect ratio`() {
        // 16 x 32 mit gleichem physischem Abstand in x und y, aufgenommen im Hochkant-Bild.
        val aspect = 0.54f
        val pitchX = 0.05f
        val pitchY = pitchX * aspect
        val rowWise = (0 until 16 * 32).map { i ->
            val row = i / 16
            val c = i % 16
            val col = if (row % 2 == 0) c else 15 - c
            LedPoint(i, 0.1f + col * pitchX, 0.05f + row * pitchY)
        }
        val columnWise = (0 until 16 * 32).map { i ->
            val col = i / 32
            val r = i % 32
            val row = if (col % 2 == 0) r else 31 - r
            LedPoint(i, 0.1f + col * pitchX, 0.05f + row * pitchY)
        }
        assertEquals(16 to 32, LedMapConverter.suggestGridSize(rowWise, aspect))
        assertEquals(16 to 32, LedMapConverter.suggestGridSize(columnWise, aspect))
    }

    @Test
    fun `dense cluster enlarges grid instead of pushing leds far away`() {
        // Ungleichmäßige Figur: lockere Linien links unten, ein sehr dichter Bereich rechts oben.
        val looseLines = (0 until 60).map { i ->
            val line = i / 15
            LedPoint(i, 0.05f + line * 0.12f, 0.95f - (i % 15) * 0.03f)
        }
        val denseCluster = (0 until 40).map { i ->
            LedPoint(60 + i, 0.55f + (i % 8) * 0.03f, 0.05f + (i / 8) * 0.025f)
        }
        val points = looseLines + denseCluster
        val (w, h) = LedMapConverter.suggestGridSize(points)!!
        val result = LedMapConverter.convert(points, GridConfig(w, h))
        assertTrue("max displacement ${result.maxDisplacement} at $w x $h", result.maxDisplacement <= LedMapConverter.FAR_DISPLACEMENT)
        assertTrue(result.droppedLeds.isEmpty())
    }

    @Test
    fun `grid size suggestion stays within the cells wled can load`() {
        // Umriss eines Quadrats: kleiner LED-Abstand auf großer Fläche → ohne Grenze 76 x 76 = 5776 Zellen
        val outline = (0 until 300).map { i ->
            val t = (i % 75) / 75f
            when (i / 75) {
                0 -> LedPoint(i, t, 0f)
                1 -> LedPoint(i, 1f, t)
                2 -> LedPoint(i, 1f - t, 1f)
                else -> LedPoint(i, 0f, 1f - t)
            }
        }
        for (maxCells in listOf(600, 2000)) {
            val (w, h) = LedMapConverter.suggestGridSize(outline, maxCells = maxCells)!!
            assertTrue("$w x $h", w * h in 300..maxCells)
            assertTrue(LedMapConverter.convert(outline, GridConfig(w, h)).droppedLeds.isEmpty())
        }
    }
}
