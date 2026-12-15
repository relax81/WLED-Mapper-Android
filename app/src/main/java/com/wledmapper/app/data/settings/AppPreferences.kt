package com.wledmapper.app.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.wledmapper.app.domain.mapping.LedPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Einstellungen der Erkennung, die zwischen App-Starts erhalten bleiben. */
data class StoredSettings(
    val host: String,
    val threshold: Int,
    val preCaptureDelayMs: Int,
    val framesPerLed: Int,
    val autoSkipDim: Boolean,
    val exposureIndex: Int,
    val manualExposure: Boolean,
    val exposureUs: Long,
    val gridWidth: Int,
    val gridHeight: Int,
    val flipX: Boolean,
    val flipY: Boolean,
    val rebootAfterUpload: Boolean,
)

/** Zwischengespeicherter Scan, damit ein langer Scan einen App-Neustart übersteht. */
@Serializable
data class StoredScan(
    val host: String,
    val ledCount: Int,
    val nextIndex: Int,
    val points: List<LedPoint?>,
    /** Seitenverhältnis (Breite / Höhe) des Kamerabilds beim Scan; 1 bei älteren Scans. */
    val aspectRatio: Float = 1f,
)

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("wled_mapper", Context.MODE_PRIVATE)
    private val scanFile = File(context.applicationContext.filesDir, "last_scan.json")
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): StoredSettings = StoredSettings(
        host = prefs.getString(KEY_HOST, "") ?: "",
        threshold = prefs.getInt(KEY_THRESHOLD, 200),
        preCaptureDelayMs = prefs.getInt(KEY_DELAY, 120),
        framesPerLed = prefs.getInt(KEY_FRAMES, 3),
        autoSkipDim = prefs.getBoolean(KEY_AUTOSKIP, true),
        exposureIndex = prefs.getInt(KEY_EXPOSURE, 0),
        manualExposure = prefs.getBoolean(KEY_MANUAL_EXPOSURE, true),
        exposureUs = prefs.getLong(KEY_EXPOSURE_US, 2000L),
        gridWidth = prefs.getInt(KEY_GRID_W, 16),
        gridHeight = prefs.getInt(KEY_GRID_H, 32),
        flipX = prefs.getBoolean(KEY_FLIP_X, false),
        flipY = prefs.getBoolean(KEY_FLIP_Y, false),
        rebootAfterUpload = prefs.getBoolean(KEY_REBOOT, true),
    )

    fun save(settings: StoredSettings) {
        prefs.edit {
            putString(KEY_HOST, settings.host)
            putInt(KEY_THRESHOLD, settings.threshold)
            putInt(KEY_DELAY, settings.preCaptureDelayMs)
            putInt(KEY_FRAMES, settings.framesPerLed)
            putBoolean(KEY_AUTOSKIP, settings.autoSkipDim)
            putInt(KEY_EXPOSURE, settings.exposureIndex)
            putBoolean(KEY_MANUAL_EXPOSURE, settings.manualExposure)
            putLong(KEY_EXPOSURE_US, settings.exposureUs)
            putInt(KEY_GRID_W, settings.gridWidth)
            putInt(KEY_GRID_H, settings.gridHeight)
            putBoolean(KEY_FLIP_X, settings.flipX)
            putBoolean(KEY_FLIP_Y, settings.flipY)
            putBoolean(KEY_REBOOT, settings.rebootAfterUpload)
        }
    }

    suspend fun saveScan(scan: StoredScan) = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(scanFile.parentFile, scanFile.name + ".tmp")
            tmp.writeText(json.encodeToString(StoredScan.serializer(), scan))
            tmp.renameTo(scanFile)
        }
    }

    suspend fun loadScan(): StoredScan? = withContext(Dispatchers.IO) {
        if (!scanFile.exists()) return@withContext null
        runCatching { json.decodeFromString(StoredScan.serializer(), scanFile.readText()) }.getOrNull()
    }

    private companion object {
        const val KEY_HOST = "host"
        const val KEY_THRESHOLD = "threshold"
        const val KEY_DELAY = "pre_capture_delay"
        const val KEY_FRAMES = "frames_per_led"
        const val KEY_AUTOSKIP = "auto_skip_dim"
        const val KEY_EXPOSURE = "exposure_index"
        const val KEY_MANUAL_EXPOSURE = "manual_exposure"
        const val KEY_EXPOSURE_US = "exposure_us"
        const val KEY_GRID_W = "grid_width"
        const val KEY_GRID_H = "grid_height"
        const val KEY_FLIP_X = "flip_x"
        const val KEY_FLIP_Y = "flip_y"
        const val KEY_REBOOT = "reboot_after_upload"
    }
}
