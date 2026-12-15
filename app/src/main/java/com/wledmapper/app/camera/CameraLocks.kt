package com.wledmapper.app.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Belichtungsbereich der aktuell gebundenen Kamera (Exposure Compensation). */
data class ExposureRange(
    val supported: Boolean,
    val minIndex: Int,
    val maxIndex: Int,
    val stepEv: Float,
)

/** Manuelle Belichtung (Camera2 MANUAL_SENSOR), falls die Kamera sie unterstützt. */
data class ManualExposureRange(
    val minExposureUs: Long,
    val maxExposureUs: Long,
    val iso: Int,
)

/**
 * Wie die Kamera belichten soll.
 * - [manualExposureUs] != null: Automatik aus, feste Belichtungszeit (sehr kurz → nur LEDs sind hell)
 * - sonst: Automatik mit Belichtungskorrektur, optional gesperrt (CONTROL_AE_LOCK)
 */
data class ExposureRequest(
    val manualExposureUs: Long?,
    val iso: Int,
    val locked: Boolean,
)

/**
 * Camera2-Interop: Sperrt Belichtung (AE) und Weißabgleich (AWB), damit die Kamera nicht nachregelt,
 * sobald eine LED aufleuchtet – sonst würde das Bild dunkler und die Erkennung instabil.
 * Unterstützt die Kamera manuelle Belichtung, wird die Automatik ganz abgeschaltet.
 */
object CameraLocks {

    /** Wirft eine Exception, wenn die Kamera die Einstellung nicht übernommen hat. */
    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun apply(camera: Camera, request: ExposureRequest) {
        val builder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, request.locked)
        val manualUs = request.manualExposureUs
        if (manualUs != null) {
            builder
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manualUs * 1000L)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, request.iso)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
        } else {
            builder
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, request.locked)
        }
        val future = Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(builder.build())
        suspendCancellableCoroutine { continuation ->
            future.addListener(
                {
                    try {
                        future.get()
                        continuation.resume(Unit)
                    } catch (e: ExecutionException) {
                        continuation.resumeWithException(e.cause ?: e)
                    } catch (e: CancellationException) {
                        // Nicht als Coroutine-Abbruch weiterreichen, sonst würde der Scan still enden.
                        continuation.resumeWithException(IllegalStateException("Kamera-Anfrage abgebrochen", e))
                    }
                },
                Runnable::run,
            )
            continuation.invokeOnCancellation { future.cancel(false) }
        }
    }

    /** Liefert den Bereich für manuelle Belichtung oder null, wenn die Kamera das nicht kann. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun manualExposureRange(camera: Camera): ManualExposureRange? {
        val info = Camera2CameraInfo.from(camera.cameraInfo)
        val capabilities = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?: return null
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in capabilities) return null
        val exposure = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?: return null
        val iso = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            ?: return null
        val minUs = (exposure.lower / 1000L).coerceAtLeast(MIN_EXPOSURE_US)
        val maxUs = (exposure.upper / 1000L).coerceAtMost(MAX_EXPOSURE_US)
        if (maxUs <= minUs) return null
        return ManualExposureRange(
            minExposureUs = minUs,
            maxExposureUs = maxUs,
            iso = PREFERRED_ISO.coerceIn(iso.lower, iso.upper),
        )
    }

    fun exposureRange(camera: Camera): ExposureRange {
        val state = camera.cameraInfo.exposureState
        val range = state.exposureCompensationRange
        return ExposureRange(
            supported = state.isExposureCompensationSupported,
            minIndex = range.lower,
            maxIndex = range.upper,
            stepEv = state.exposureCompensationStep.toFloat(),
        )
    }

    fun setExposureIndex(camera: Camera, index: Int) {
        val state = camera.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val range = state.exposureCompensationRange
        camera.cameraControl.setExposureCompensationIndex(index.coerceIn(range.lower, range.upper))
    }

    private const val MIN_EXPOSURE_US = 50L

    /** Längere Zeiten als 1/30 s würden die Bildrate und damit den Scan bremsen. */
    private const val MAX_EXPOSURE_US = 33_000L
    private const val PREFERRED_ISO = 100
}
