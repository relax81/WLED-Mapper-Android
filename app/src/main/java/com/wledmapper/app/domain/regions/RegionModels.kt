package com.wledmapper.app.domain.regions

import com.wledmapper.app.domain.mapping.LedPoint
import kotlinx.serialization.Serializable

/** Order of the LEDs inside a region. Effects that move along a segment follow this order. */
@Serializable
enum class RegionOrder { BOTTOM_UP, LEFT_RIGHT, CENTER_OUT, LINE, STRIP }

/** Position normalized to the photo (0..1 on both axes). */
@Serializable
data class PathPoint(val x: Float, val y: Float)

@Serializable
data class Region(
    val id: Int,
    val name: String,
    /** 0xRRGGBB */
    val color: Int,
    val order: RegionOrder = RegionOrder.BOTTOM_UP,
    val reversed: Boolean = false,
    /** Line drawn by the user, only used for [RegionOrder.LINE]. */
    val line: List<PathPoint> = emptyList(),
)

/** Where a project was stored on a controller, so that sending it again replaces the same files. */
@Serializable
data class RegionTarget(
    val mac: String,
    val ledMapSlot: Int,
    val presetId: Int,
    /** Name at the time of sending. Slot and preset are only reused if they still carry it. */
    val name: String,
)

@Serializable
data class RegionProject(
    val id: String,
    val name: String,
    val ledCount: Int,
    /** Index = physical LED, null = no position captured. */
    val points: List<LedPoint?>,
    /** Width / height of the photo the points refer to. */
    val aspectRatio: Float,
    val regions: List<Region> = emptyList(),
    /** Region id per physical LED or [UNASSIGNED]. */
    val assignment: List<Int> = List(ledCount) { UNASSIGNED },
    val targets: List<RegionTarget> = emptyList(),
    val modifiedAt: Long = 0L,
) {
    fun region(id: Int?): Region? = regions.firstOrNull { it.id == id }

    fun ledsOf(regionId: Int): List<Int> = assignment.indices.filter { assignment[it] == regionId }

    val unassignedCount: Int get() = assignment.count { it == UNASSIGNED }

    fun assign(leds: Collection<Int>, regionId: Int): RegionProject {
        if (leds.none { it in assignment.indices && assignment[it] != regionId }) return this
        val updated = assignment.toMutableList()
        for (led in leds) if (led in updated.indices) updated[led] = regionId
        return copy(assignment = updated)
    }

    fun updateRegion(id: Int, change: (Region) -> Region): RegionProject =
        copy(regions = regions.map { if (it.id == id) change(it) else it })

    fun removeRegion(id: Int): RegionProject = copy(
        regions = regions.filterNot { it.id == id },
        assignment = assignment.map { if (it == id) UNASSIGNED else it },
    )

    companion object {
        const val UNASSIGNED = -1
    }
}

/** One WLED segment; [stop] is exclusive. */
data class RegionSegment(val name: String, val color: Int, val start: Int, val stop: Int)

/** Result of sorting the strip by region. */
data class RegionLayout(
    /** Logical index → physical LED. A permutation of all LEDs. */
    val map: List<Int>,
    val segments: List<RegionSegment>,
    /** LEDs without a region; they occupy the end of [map] from this index on. */
    val unassignedStart: Int,
)
