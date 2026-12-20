package com.wledmapper.app.domain.regions

import com.wledmapper.app.domain.mapping.LedPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionMapperTest {

    /** Strip goes up at x = 0.4 (LEDs 0..4) and down again at x = 0.6 (LEDs 5..9). */
    private val upAndDown = List(10) { i ->
        if (i < 5) LedPoint(i, 0.4f, 0.9f - i * 0.2f) else LedPoint(i, 0.6f, 0.15f + (i - 5) * 0.2f)
    }

    private fun project(
        regions: List<Region>,
        assignment: List<Int>,
        points: List<LedPoint?> = upAndDown,
        aspectRatio: Float = 1f,
    ) = RegionProject("p", "Tree", points.size, points, aspectRatio, regions, assignment)

    @Test
    fun `scattered regions become contiguous segments`() {
        val trunk = Region(1, "Trunk", 0x884400, RegionOrder.STRIP)
        val top = Region(2, "Top", 0xFFFF00, RegionOrder.STRIP)
        // Trunk: both lower ends of the strip, top: both upper parts, LED 2 and 7 without region
        val layout = RegionMapper.layout(project(listOf(trunk, top), listOf(1, 1, -1, 2, 2, 2, 2, -1, 1, 1)))

        assertEquals(listOf(0, 1, 8, 9, 3, 4, 5, 6, 2, 7), layout.map)
        assertEquals(
            listOf(RegionSegment("Trunk", 0x884400, 0, 4), RegionSegment("Top", 0xFFFF00, 4, 8)),
            layout.segments,
        )
        assertEquals(8, layout.unassignedStart)
    }

    @Test
    fun `map is always a permutation of all leds`() {
        val regions = RegionOrder.entries.mapIndexed { i, order -> Region(i, "R$i", 0, order) }
        val layout = RegionMapper.layout(project(regions, List(10) { it % 7 - 1 }))
        assertEquals((0 until 10).toList(), layout.map.sorted())
    }

    @Test
    fun `empty regions get no segment`() {
        val layout = RegionMapper.layout(project(listOf(Region(1, "A", 0), Region(2, "B", 0)), List(10) { 2 }))
        assertEquals(listOf("B"), layout.segments.map { it.name })
    }

    @Test
    fun `bottom up ignores the strip routing and can be reversed`() {
        val region = Region(1, "All", 0, RegionOrder.BOTTOM_UP)
        val project = project(listOf(region), List(10) { 1 })
        val expected = listOf(9, 0, 8, 1, 7, 2, 6, 3, 5, 4)
        assertEquals(expected, RegionMapper.orderedLeds(project, region))
        assertEquals(expected.reversed(), RegionMapper.orderedLeds(project, region.copy(reversed = true)))
    }

    @Test
    fun `center out respects the aspect ratio`() {
        // In a wide photo LED 1 is farther from the center than LED 2, although its normalized distance is smaller.
        val points = listOf(
            LedPoint(0, 0.5f, 0.5f), LedPoint(1, 0.7f, 0.5f), LedPoint(2, 0.5f, 0.8f),
            LedPoint(3, 0.3f, 0.5f), LedPoint(4, 0.5f, 0.2f),
        )
        val region = Region(1, "All", 0, RegionOrder.CENTER_OUT)
        val wide = project(listOf(region), List(5) { 1 }, points, aspectRatio = 2f)
        assertEquals(setOf(2, 4), RegionMapper.orderedLeds(wide, region).subList(1, 3).toSet())
        val square = wide.copy(aspectRatio = 1f)
        assertEquals(setOf(1, 3), RegionMapper.orderedLeds(square, region).subList(1, 3).toSet())
    }

    @Test
    fun `line order follows the drawn line`() {
        // U shape: down the left side, across, up the right side
        val line = listOf(PathPoint(0.4f, 0.1f), PathPoint(0.4f, 0.95f), PathPoint(0.6f, 0.95f), PathPoint(0.6f, 0.1f))
        val region = Region(1, "All", 0, RegionOrder.LINE, line = line)
        assertEquals(
            listOf(4, 3, 2, 1, 0, 9, 8, 7, 6, 5),
            RegionMapper.orderedLeds(project(listOf(region), List(10) { 1 }), region),
        )
    }

    @Test
    fun `leds without position are placed between their neighbors`() {
        val points = listOf(null, LedPoint(1, 0.2f, 0.2f), null, LedPoint(3, 0.4f, 0.6f), null)
        val filled = RegionMapper.fillGaps(points)
        assertEquals(0.2f, filled[0]!!.x, 1e-5f)
        assertEquals(0.3f, filled[2]!!.x, 1e-5f)
        assertEquals(0.4f, filled[2]!!.y, 1e-5f)
        assertEquals(0.6f, filled[4]!!.y, 1e-5f)
        assertEquals(listOf(null, null), RegionMapper.fillGaps(listOf(null, null)))
    }

    @Test
    fun `lasso uses the polygon and not its bounding box`() {
        val triangle = listOf(PathPoint(0f, 0f), PathPoint(1f, 0f), PathPoint(0f, 1f))
        assertTrue(RegionMapper.isInside(triangle, 0.2f, 0.2f))
        assertFalse(RegionMapper.isInside(triangle, 0.8f, 0.8f))
        assertFalse(RegionMapper.isInside(triangle.take(2), 0.2f, 0f))
    }

    @Test
    fun `ledmap json has no matrix size`() {
        val layout = RegionMapper.layout(project(listOf(Region(1, "A", 0, RegionOrder.STRIP)), List(10) { if (it > 7) 1 else -1 }))
        assertEquals("""{"n":"Tree","map":[8,9,0,1,2,3,4,5,6,7]}""", RegionMapper.toLedMapJson(layout, "Tree"))
    }

    @Test
    fun `names are cut to 32 bytes without splitting characters`() {
        assertEquals("Tree", RegionMapper.wledName("  Tree "))
        assertEquals("ä".repeat(16), RegionMapper.wledName("ä".repeat(20)))
        assertEquals("a" + "🎄".repeat(7), RegionMapper.wledName("a" + "🎄".repeat(9)))
    }

    @Test
    fun `removing a region frees its leds`() {
        val project = project(listOf(Region(1, "A", 0), Region(2, "B", 0)), List(10) { if (it < 4) 1 else 2 }).removeRegion(1)
        assertEquals(4, project.unassignedCount)
        assertEquals(listOf(2), project.regions.map { it.id })
    }
}
