package com.wledmapper.app.camera

import android.graphics.Bitmap
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

/**
 * Ergebnis der Auswertung eines Kamera-Frames.
 *
 * [x] und [y] sind normalisiert (0.0–1.0) im **sichtbaren** Bereich des PreviewView, also bereits
 * um die Sensor-Rotation gedreht und auf das Crop-Rect des gemeinsamen ViewPorts bezogen.
 * Dadurch lassen sie sich direkt mit `x * viewWidth`, `y * viewHeight` auf das Overlay zeichnen.
 */
data class FrameResult(
    val timestampNanos: Long,
    val detected: Boolean,
    val x: Float,
    val y: Float,
    val pixelCount: Int,
    val maxLuma: Int,
    /**
     * Robustes Maximum: hellster Wert, den mindestens `minPixelCount` Samples erreichen. Ignoriert nur
     * so viele Ausreißer, wie auch die LED-Erkennung ignoriert. Grundlage der Auto-Kalibrierung.
     */
    val robustMaxLuma: Int,
    val threshold: Int,
    /** Seitenverhältnis (Breite / Höhe) des sichtbaren Ausschnitts in aufrechter Ausrichtung. */
    val aspectRatio: Float,
    /** Masken-Bitmap (aufrecht, gleiche Ausrichtung wie das Preview) oder null, wenn deaktiviert. */
    val mask: Bitmap?,
)

/**
 * Wertet ausschließlich die Luma-Ebene (`planes[0]`) eines YUV_420_888-Frames aus:
 * - Schwerpunkt aller Pixel über [brightnessThreshold] → Position der leuchtenden LED
 * - maximale Helligkeit im Bild → Grundlage für die Auto-Kalibrierung
 * - grobe Maske der Pixel über dem Schwellenwert für die Live-Vorschau
 *
 * Läuft auf einem Executor von `Dispatchers.Default` (siehe CameraPreview).
 */
class LedDetectorAnalyzer : ImageAnalysis.Analyzer {

    @Volatile
    var brightnessThreshold: Int = 200

    @Volatile
    var maskEnabled: Boolean = true

    /** Mindestanzahl an (gesampelten) Pixeln über dem Schwellenwert für eine gültige Erkennung. */
    @Volatile
    var minPixelCount: Int = 2

    private val _frames = MutableSharedFlow<FrameResult>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Strom aller ausgewerteten Frames (für den Scan-Loop und die Kalibrierung). */
    val frames: SharedFlow<FrameResult> = _frames.asSharedFlow()

    private val _latest = MutableStateFlow<FrameResult?>(null)

    /** Zuletzt ausgewerteter Frame (für die Live-Overlays). */
    val latest: StateFlow<FrameResult?> = _latest.asStateFlow()

    private var lumaBuffer = ByteArray(0)
    private var maskCells = ByteArray(0)
    private val histogram = IntArray(256)

    override fun analyze(image: ImageProxy) {
        try {
            val result = process(image)
            _latest.value = result
            _frames.tryEmit(result)
        } finally {
            image.close()
        }
    }

    fun clearLatest() {
        _latest.value = null
    }

    private fun process(image: ImageProxy): FrameResult {
        val timestamp = System.nanoTime()
        val threshold = brightnessThreshold.coerceIn(0, 255)

        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        buffer.rewind()
        val size = buffer.remaining()
        if (lumaBuffer.size < size) lumaBuffer = ByteArray(size)
        buffer.get(lumaBuffer, 0, size)
        buffer.rewind()

        // Nur der Bereich, der auch im PreviewView sichtbar ist (gemeinsamer ViewPort).
        val crop = image.cropRect
        val left = crop.left.coerceIn(0, image.width - 1)
        val top = crop.top.coerceIn(0, image.height - 1)
        val right = crop.right.coerceIn(left + 1, image.width)
        val bottom = crop.bottom.coerceIn(top + 1, image.height)
        val cropW = right - left
        val cropH = bottom - top

        // Subsampling: ca. 480 Samples pro Zeile reichen für eine subpixelgenaue Schwerpunktberechnung.
        val step = max(1, cropW / TARGET_SAMPLES_PER_ROW)

        val makeMask = maskEnabled
        val maskW = MASK_COLUMNS
        val maskH = max(1, MASK_COLUMNS * cropH / cropW)
        if (makeMask) {
            if (maskCells.size != maskW * maskH) maskCells = ByteArray(maskW * maskH) else maskCells.fill(0)
        }

        var sumWeight = 0.0
        var sumX = 0.0
        var sumY = 0.0
        var count = 0
        var maxLuma = 0
        val hist = histogram
        hist.fill(0)
        val data = lumaBuffer

        var y = top
        while (y < bottom) {
            val rowOffset = y * rowStride
            var x = left
            while (x < right) {
                val index = rowOffset + x * pixelStride
                if (index >= size) break
                val luma = data[index].toInt() and 0xFF
                if (luma > maxLuma) maxLuma = luma
                hist[luma]++
                if (luma > threshold) {
                    // Gewichtung nach Überschreitung → robuster gegen Ränder/Überstrahlung.
                    val weight = (luma - threshold).toDouble() + 1.0
                    sumWeight += weight
                    sumX += x * weight
                    sumY += y * weight
                    count++
                    if (makeMask) {
                        val mx = (x - left) * maskW / cropW
                        val my = (y - top) * maskH / cropH
                        maskCells[my * maskW + mx] = 1
                    }
                }
                x += step
            }
            y += step
        }

        val rotation = image.imageInfo.rotationDegrees
        val detected = count >= minPixelCount
        var nx = 0f
        var ny = 0f
        if (detected) {
            val bufferX = ((sumX / sumWeight) - left + step / 2.0) / cropW
            val bufferY = ((sumY / sumWeight) - top + step / 2.0) / cropH
            val upright = CoordinateTransform.bufferToUpright(
                bufferX.toFloat().coerceIn(0f, 1f),
                bufferY.toFloat().coerceIn(0f, 1f),
                rotation,
            )
            nx = upright.x
            ny = upright.y
        }

        // Robustes Maximum aus dem Histogramm: Was die Erkennung als LED werten würde, zählt als Umgebungslicht.
        val ignore = minPixelCount - 1
        var brighter = 0
        var robustMax = 0
        for (level in 255 downTo 0) {
            brighter += hist[level]
            if (brighter > ignore) {
                robustMax = level
                break
            }
        }

        val mask = if (makeMask) buildMaskBitmap(maskW, maskH, rotation) else null

        return FrameResult(
            timestampNanos = timestamp,
            detected = detected,
            x = nx,
            y = ny,
            pixelCount = count,
            maxLuma = maxLuma,
            robustMaxLuma = robustMax,
            threshold = threshold,
            aspectRatio = if (rotation == 90 || rotation == 270) cropH.toFloat() / cropW else cropW.toFloat() / cropH,
            mask = mask,
        )
    }

    /** Dreht die Masken-Zellen in die aufrechte Preview-Ausrichtung und erzeugt eine ARGB-Bitmap. */
    private fun buildMaskBitmap(maskW: Int, maskH: Int, rotation: Int): Bitmap {
        val rotated = rotation == 90 || rotation == 270
        val outW = if (rotated) maskH else maskW
        val outH = if (rotated) maskW else maskH
        val pixels = IntArray(outW * outH)
        for (by in 0 until maskH) {
            val rowBase = by * maskW
            for (bx in 0 until maskW) {
                if (maskCells[rowBase + bx].toInt() == 0) continue
                val ox: Int
                val oy: Int
                when (rotation) {
                    90 -> { ox = maskH - 1 - by; oy = bx }
                    180 -> { ox = maskW - 1 - bx; oy = maskH - 1 - by }
                    270 -> { ox = by; oy = maskW - 1 - bx }
                    else -> { ox = bx; oy = by }
                }
                pixels[oy * outW + ox] = MASK_COLOR
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        const val TARGET_SAMPLES_PER_ROW = 480
        const val MASK_COLUMNS = 120
        const val MASK_COLOR = 0xB0FF1744.toInt()
    }
}
