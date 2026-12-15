package com.wledmapper.app.data.wled

import kotlinx.serialization.Serializable

/** Antwort von `GET /json/info` (nur die für die App relevanten Felder). */
@Serializable
data class WledInfo(
    val ver: String = "",
    val name: String = "WLED",
    val arch: String = "",
    val mac: String = "",
    val leds: WledLedsInfo = WledLedsInfo(),
)

@Serializable
data class WledLedsInfo(
    val count: Int = 0,
    val fps: Int = 0,
    val maxseg: Int = 16,
    val matrix: WledMatrixInfo? = null,
)

/** Wird von WLED nur geliefert, wenn in den LED-Einstellungen eine 2D-Matrix konfiguriert ist. */
@Serializable
data class WledMatrixInfo(
    val w: Int = 0,
    val h: Int = 0,
)

/** Ein per mDNS gefundener oder manuell eingegebener WLED-Controller. */
data class WledDevice(
    val name: String,
    val host: String,
    val port: Int = 80,
) {
    val address: String get() = if (port == 80) host else "$host:$port"
}
