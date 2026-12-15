package com.wledmapper.app.camera

/** Normalisierter Punkt (0.0–1.0) im aufrechten, sichtbaren Preview-Ausschnitt. */
data class NormPoint(val x: Float, val y: Float)

/**
 * Koordinaten-Transformationen zwischen Kamera-Puffer, sichtbarem Preview-Ausschnitt und Overlay.
 *
 * Hintergrund (v. a. auf schmalen 19,5:9-Displays): Der PreviewView zeigt das Kamerabild im Modus
 * FILL_CENTER und schneidet dabei oben/unten bzw. links/rechts etwas ab. Preview und ImageAnalysis
 * werden deshalb in einer `UseCaseGroup` mit dem `ViewPort` des PreviewView gebunden. CameraX setzt
 * dann `ImageProxy.cropRect` der Analyse exakt auf den im View sichtbaren Ausschnitt. Alle
 * Koordinaten der App beziehen sich auf diesen Ausschnitt, d. h. ein Touch bei (tx, ty) im View
 * entspricht exakt der normalisierten Koordinate (tx / viewWidth, ty / viewHeight) –
 * ohne zusätzliche Aspect-Ratio-Korrektur.
 */
object CoordinateTransform {

    /**
     * Rechnet eine normalisierte Puffer-Koordinate (relativ zum Crop-Rect, Sensor-Ausrichtung)
     * in die aufrechte Darstellung um. [rotationDegrees] ist der Wert aus `ImageInfo`, also die
     * Drehung im Uhrzeigersinn, die nötig ist, damit das Bild aufrecht erscheint.
     */
    fun bufferToUpright(x: Float, y: Float, rotationDegrees: Int): NormPoint = when (rotationDegrees) {
        90 -> NormPoint(1f - y, x)
        180 -> NormPoint(1f - x, 1f - y)
        270 -> NormPoint(y, 1f - x)
        else -> NormPoint(x, y)
    }

    /** Touch-Position im Overlay/PreviewView → normalisierte Koordinate. */
    fun viewToNormalized(touchX: Float, touchY: Float, viewWidth: Float, viewHeight: Float): NormPoint {
        if (viewWidth <= 0f || viewHeight <= 0f) return NormPoint(0.5f, 0.5f)
        return NormPoint(
            (touchX / viewWidth).coerceIn(0f, 1f),
            (touchY / viewHeight).coerceIn(0f, 1f),
        )
    }
}
