package com.wledmapper.app.data.wled

import com.wledmapper.app.R
import com.wledmapper.app.domain.regions.RegionLayout
import com.wledmapper.app.domain.regions.RegionMapper
import com.wledmapper.app.domain.regions.RegionTarget
import com.wledmapper.app.text.uiText
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Transfers regions to WLED: a 1D ledmap in a slot of its own (ledmap1.json … ledmap8.json), one segment
 * per region and a preset that selects the ledmap.
 *
 * Checked against the sources of WLED 0.15.0: `psave` accepts the field `ledmap` and writes it into the
 * preset (presets.cpp, savePreset/doSaveState). Applying the preset loads that file (json.cpp,
 * deserializeState → loadLedmap). `ledmap` in `/json/state` reports the map that is currently loaded.
 */
class WledRegions(private val repository: WledRepository) {

    /**
     * @param previous slot and preset of an earlier transfer to this controller. They are only reused if
     * they still carry the name from back then; anything else on the controller is never overwritten.
     */
    suspend fun send(
        host: String,
        mac: String,
        ledCount: Int,
        maxSegments: Int,
        layout: RegionLayout,
        projectName: String,
        previous: RegionTarget?,
        loadAtBoot: Boolean,
        onUploaded: suspend (RegionTarget) -> Unit,
    ): RegionTarget {
        if (layout.segments.size > maxSegments) {
            throw WledException(uiText(R.string.error_regions_too_many, layout.segments.size, maxSegments))
        }
        val name = RegionMapper.wledName(projectName)
        val slot = findLedMapSlot(host, previous)
        val presetId = findPreset(host, previous)

        val addressing = repository.ensurePhysicalAddressing(host)
        if (addressing.matrix != null) throw WledException(uiText(R.string.error_regions_matrix_active))
        // Everything black while the mapping still is 1:1, so no LED keeps an old color.
        repository.prepareForScan(host, ledCount, maxSegments)

        repository.uploadLedMap(host, RegionMapper.toLedMapJson(layout, name), "ledmap$slot.json")
        val target = RegionTarget(mac, slot, presetId, name)
        // Remember the slot already now, so a retry after a later error does not occupy another one.
        onUploaded(target)
        repository.postStateWithRetry(host, stateBody(layout, ledCount, maxSegments, slot))
        awaitLedMap(host, slot)

        repository.postStateWithRetry(
            host,
            buildJsonObject {
                put("psave", presetId)
                put("n", name)
                put("ib", true)
                put("sb", true)
                put("ledmap", slot)
                if (loadAtBoot) put("bootps", presetId)
            },
        )
        awaitPreset(host, presetId, name, slot)
        return target
    }

    private suspend fun findLedMapSlot(host: String, previous: RegionTarget?): Int {
        if (previous != null) {
            val file = repository.fetchFile(host, "ledmap${previous.ledMapSlot}.json")
            if (file == null || repository.parseObject(file)?.text("n") == previous.name) return previous.ledMapSlot
        }
        return LEDMAP_SLOTS.firstOrNull { repository.fetchFile(host, "ledmap$it.json") == null }
            ?: throw WledException(uiText(R.string.error_regions_no_slot))
    }

    private suspend fun findPreset(host: String, previous: RegionTarget?): Int {
        val presets = fetchPresets(host)
        if (previous != null) {
            val stored = presets[previous.presetId.toString()] as? JsonObject
            if (stored == null || stored.text("n") == previous.name) return previous.presetId
        }
        return PRESET_IDS.firstOrNull { it.toString() !in presets }
            ?: throw WledException(uiText(R.string.error_regions_no_preset))
    }

    /** Throws if the file is unreadable, because free preset numbers cannot be determined then. */
    private suspend fun fetchPresets(host: String): JsonObject {
        val text = repository.fetchFile(host, "presets.json") ?: return JsonObject(emptyMap())
        return repository.parseObject(text) ?: throw WledException(uiText(R.string.error_regions_presets_unreadable))
    }

    /** WLED loads the ledmap in its main loop, shortly after the request. */
    private suspend fun awaitLedMap(host: String, slot: Int) {
        repeat(CHECK_ATTEMPTS) {
            delay(CHECK_DELAY_MS)
            val state = repository.fetchFile(host, "json/state")?.let(repository::parseObject)
            // Versions that do not report the ledmap cannot be checked.
            val loaded = state?.int("ledmap") ?: return
            if (loaded == slot) return
        }
        throw WledException(uiText(R.string.error_regions_ledmap_not_loaded, slot))
    }

    /** Presets are written asynchronously as well. */
    private suspend fun awaitPreset(host: String, presetId: Int, name: String, slot: Int) {
        repeat(CHECK_ATTEMPTS) {
            delay(CHECK_DELAY_MS)
            val presets = repository.fetchFile(host, "presets.json")?.let(repository::parseObject)
            val preset = presets?.get(presetId.toString()) as? JsonObject
            if (preset?.text("n") == name && preset.int("ledmap") == slot) return
        }
        throw WledException(uiText(R.string.error_regions_preset_not_saved, presetId))
    }

    companion object {
        /** 0 is the 2D map, 9 is used by [WledRepository] to switch the mapping off. */
        private val LEDMAP_SLOTS = 1..8
        private val PRESET_IDS = 1..250
        private const val CHECK_ATTEMPTS = 8
        private const val CHECK_DELAY_MS = 400L
        private const val BRIGHTNESS = 128
        private const val DEFAULT_TRANSITION = 7

        internal fun stateBody(layout: RegionLayout, ledCount: Int, maxSegments: Int, slot: Int): JsonObject =
            buildJsonObject {
                put("on", true)
                put("bri", BRIGHTNESS)
                put("transition", DEFAULT_TRANSITION)
                put("mainseg", 0)
                put("ledmap", slot)
                putJsonArray("seg") {
                    var id = 0
                    for (segment in layout.segments) {
                        addSegment(id++, segment.start, segment.stop, RegionMapper.wledName(segment.name), segment.color)
                    }
                    // Keep LEDs without a region black instead of leaving them undefined.
                    if (layout.unassignedStart < ledCount && id < maxSegments) {
                        addSegment(id++, layout.unassignedStart, ledCount, "-", 0)
                    }
                    for (unused in id until maxSegments) {
                        addJsonObject {
                            put("id", unused)
                            put("stop", 0)
                        }
                    }
                }
            }

        private fun JsonArrayBuilder.addSegment(id: Int, start: Int, stop: Int, name: String, color: Int) {
            addJsonObject {
                put("id", id)
                put("start", start)
                put("stop", stop)
                put("n", name)
                put("grp", 1)
                put("spc", 0)
                put("of", 0)
                put("on", true)
                put("frz", false)
                put("bri", 255)
                put("fx", 0)
                put("pal", 0)
                put("rev", false)
                put("mi", false)
                putJsonArray("col") {
                    add(
                        buildJsonArray {
                            add(color shr 16 and 0xFF)
                            add(color shr 8 and 0xFF)
                            add(color and 0xFF)
                        }
                    )
                }
            }
        }

        private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull
    }
}
