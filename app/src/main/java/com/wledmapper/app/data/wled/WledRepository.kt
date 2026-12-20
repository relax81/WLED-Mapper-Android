package com.wledmapper.app.data.wled

import com.wledmapper.app.R
import com.wledmapper.app.domain.mapping.LedMapConverter
import com.wledmapper.app.text.HasUiText
import com.wledmapper.app.text.UiText
import com.wledmapper.app.text.uiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Fehler bei der Kommunikation mit dem WLED-Controller. */
open class WledException(override val uiText: UiText, cause: Throwable? = null) :
    IOException(uiText.toString(), cause), HasUiText

/** The entered controller address is missing or malformed. */
class InvalidAddressException(override val uiText: UiText) :
    IllegalArgumentException(uiText.toString()), HasUiText

/** WLED hat mit einem HTTP-Fehlercode geantwortet. */
class WledHttpException(val code: Int, path: String) : WledException(uiText(R.string.error_http, code, path))

/**
 * Ergebnis von [WledRepository.ensurePhysicalAddressing]: ob WLED auf 1D umgestellt wurde und welche
 * 2D-Matrix (ohne ledmap) trotzdem noch aktiv ist.
 */
data class PhysicalAddressing(val switchedToStrip: Boolean, val matrix: WledMatrixInfo?)

/**
 * Kapselt die WLED JSON- und Datei-API. Alle Netzwerkaufrufe laufen auf [Dispatchers.IO].
 * Fehler (Timeout, Disconnect, HTTP-Fehlercodes) werden als [IOException] geworfen, damit der
 * Scan-Loop sie für die Auto-Recovery abfangen kann.
 */
class WledRepository(
    private val client: OkHttpClient = defaultClient(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val uploadClient: OkHttpClient = client.newBuilder()
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    /** `GET /json/info`: liefert u. a. die Gesamtanzahl der LEDs (`leds.count`). */
    suspend fun fetchInfo(host: String): WledInfo {
        val request = Request.Builder()
            .url("${baseUrl(host)}/json/info")
            .get()
            .build()
        val body = execute(client, request)
        return try {
            json.decodeFromString(WledInfo.serializer(), body)
        } catch (e: SerializationException) {
            throw WledException(uiText(R.string.error_unexpected_response), e)
        } catch (e: IllegalArgumentException) {
            throw WledException(uiText(R.string.error_unexpected_response), e)
        }
    }

    /**
     * Anzahl der wirklich angeschlossenen LEDs laut LED-Konfiguration (`GET /json/cfg`). `leds.count` aus
     * [fetchInfo] taugt dafür nicht: Bei aktiver 2D-Matrix meldet WLED dort Breite x Höhe inklusive
     * leerer Zellen. null, wenn die Konfiguration nicht lesbar ist.
     */
    suspend fun fetchPhysicalLedCount(host: String): Int? {
        val request = Request.Builder()
            .url("${baseUrl(host)}/json/cfg")
            .get()
            .build()
        return try {
            val root = json.parseToJsonElement(execute(client, request)) as? JsonObject
            val led = (root?.get("hw") as? JsonObject)?.get("led") as? JsonObject
            (led?.get("ins") as? JsonArray)
                ?.filterIsInstance<JsonObject>()
                ?.maxOfOrNull { (it.intValue("start") ?: 0) + (it.intValue("len") ?: 0) }
                ?.takeIf { it > 0 }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            // auch SerializationException: unerwartetes Format
            null
        }
    }

    /** `GET /ledmap.json`: die auf dem Controller gespeicherte ledmap oder null, wenn keine (gültige) da ist. */
    suspend fun fetchLedMap(host: String): JsonObject? {
        val request = Request.Builder()
            .url("${baseUrl(host)}/ledmap.json")
            .get()
            .build()
        val body = withContext(Dispatchers.IO) {
            client.newCall(request).await().use { response ->
                when {
                    response.isSuccessful -> response.body?.string().orEmpty()
                    response.code == 404 -> null
                    else -> throw WledHttpException(response.code, request.url.encodedPath)
                }
            }
        } ?: return null
        return try {
            (json.parseToJsonElement(body) as? JsonObject)?.takeIf { it["map"] is JsonArray }
        } catch (e: SerializationException) {
            null
        }
    }

    /** `GET /<path>`: content of a file on the controller or null if it does not exist. */
    suspend fun fetchFile(host: String, path: String): String? {
        val request = Request.Builder()
            .url("${baseUrl(host)}/$path")
            .get()
            .build()
        return withRetry {
            try {
                execute(uploadClient, request)
            } catch (e: WledHttpException) {
                if (e.code != 404) throw e
                null
            }
        }
    }

    /** null if [text] is not a JSON object. */
    fun parseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    }

    suspend fun postStateWithRetry(host: String, body: JsonObject) = withRetry { postState(host, body) }

    /**
     * Bereitet den Controller auf den Scan vor: Segment 0 deckt alle LEDs ab, Effekt "Solid" (fx 0),
     * volle Helligkeit, keine Übergänge, weitere Segmente aus, danach alle LEDs schwarz.
     *
     * [matrix] ist die von [ensurePhysicalAddressing] gemeldete, noch aktive 2D-Matrix: Dann muss das
     * Segment das ganze Raster abdecken, sonst wäre nur dessen erste Zeile erreichbar.
     */
    suspend fun prepareForScan(host: String, ledCount: Int, maxSegments: Int, matrix: WledMatrixInfo? = null) {
        val body = buildJsonObject {
            put("on", true)
            put("bri", 255)
            put("transition", 0)
            put("mainseg", 0)
            putJsonArray("seg") {
                addJsonObject {
                    put("id", 0)
                    put("start", 0)
                    put("stop", matrix?.w ?: ledCount)
                    put("startY", 0)
                    put("stopY", matrix?.h ?: 1)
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
                        add(buildJsonArray { add(0); add(0); add(0) })
                    }
                }
                // Alle weiteren Segmente ausschalten, damit nur Segment 0 Licht erzeugt.
                for (id in 1 until maxSegments.coerceIn(1, 32)) {
                    addJsonObject {
                        put("id", id)
                        put("on", false)
                    }
                }
            }
        }
        postState(host, body)
        allOff(host, ledCount)
    }

    /** Schaltet alle LEDs per Individual LED Control (Range-Syntax) auf Schwarz. */
    suspend fun allOff(host: String, ledCount: Int) {
        val body = if (ledCount > 0) {
            buildJsonObject {
                put("on", true)
                put("tt", 0)
                putJsonArray("seg") {
                    addJsonObject {
                        put("id", 0)
                        putJsonArray("i") { addRange(0, ledCount, BLACK) }
                    }
                }
            }
        } else {
            buildJsonObject { put("on", false) }
        }
        postState(host, body)
    }

    /**
     * Lässt exakt eine LED hellweiß leuchten. Es wird immer der komplette Strip gesetzt
     * (`[0, i, "000000", i, "FFFFFF", i+1, count, "000000"]`), damit auch nach einem verlorenen
     * Request garantiert keine zweite LED mehr an ist.
     */
    suspend fun lightSingle(host: String, index: Int, ledCount: Int) {
        val body = buildJsonObject {
            put("tt", 0)
            putJsonArray("seg") {
                addJsonObject {
                    put("id", 0)
                    putJsonArray("i") {
                        if (index > 0) addRange(0, index, BLACK)
                        add(index)
                        add(WHITE)
                        if (index + 1 < ledCount) addRange(index + 1, ledCount, BLACK)
                    }
                }
            }
        }
        withRetry { postState(host, body) }
    }

    /**
     * Schaltet alle LEDs aus und nur die angegebenen [indices] in [color] (0xRRGGBB) ein.
     * [totalCount] ist die Anzahl adressierbarer LEDs (physisch bzw. Rasterzellen bei aktiver ledmap).
     */
    suspend fun showOnly(host: String, totalCount: Int, indices: Collection<Int>, color: Int = 0xFFFFFF) {
        val hex = color.toHex()
        val body = buildJsonObject {
            put("on", true)
            put("tt", 0)
            putJsonArray("seg") {
                addJsonObject {
                    put("id", 0)
                    putJsonArray("i") {
                        if (totalCount > 0) addRange(0, totalCount, BLACK)
                        for (index in indices) {
                            if (index < 0 || index >= totalCount) continue
                            add(index)
                            add(hex)
                        }
                    }
                }
            }
        }
        withRetry { postState(host, body) }
    }

    /**
     * Vorbereitung für den Map-Test bei aktiver ledmap: Effekt "Solid", volle Helligkeit, Segment-Grenzen
     * bleiben unangetastet (WLED hat das 2D-Raster aus der ledmap selbst eingerichtet).
     */
    suspend fun prepareForMapTest(host: String, maxSegments: Int) {
        val body = buildJsonObject {
            put("on", true)
            put("bri", 255)
            put("transition", 0)
            put("mainseg", 0)
            putJsonArray("seg") {
                addJsonObject {
                    put("id", 0)
                    put("on", true)
                    put("frz", false)
                    put("bri", 255)
                    put("fx", 0)
                    put("pal", 0)
                }
                for (id in 1 until maxSegments.coerceIn(1, 32)) {
                    addJsonObject {
                        put("id", id)
                        put("on", false)
                    }
                }
            }
        }
        postState(host, body)
    }

    /**
     * Setzt jede LED auf die angegebene Farbe (0xRRGGBB). Nutzt die kompakte Folge-Syntax
     * `[start, "c0", "c1", ...]` und teilt große Strips in mehrere Requests auf.
     */
    suspend fun setColors(host: String, colors: IntArray) {
        var start = 0
        while (start < colors.size) {
            val end = minOf(colors.size, start + COLOR_CHUNK)
            val body = buildJsonObject {
                put("on", true)
                put("tt", 0)
                putJsonArray("seg") {
                    addJsonObject {
                        put("id", 0)
                        putJsonArray("i") {
                            add(start)
                            for (i in start until end) add(colors[i].toHex())
                        }
                    }
                }
            }
            withRetry { postState(host, body) }
            start = end
        }
    }

    /**
     * Richtet in WLED eine 2D-Matrix aus einem einzigen Panel [width] x [height] ein – über dasselbe
     * Formular wie die Seite "Einstellungen → 2D" (`POST /settings/2D`). WLED baut die Matrix sofort neu
     * auf, legt passende Segmente an, lädt die ledmap.json und speichert die Konfiguration.
     */
    private suspend fun setMatrix(host: String, width: Int, height: Int) {
        val form = FormBody.Builder()
            .add("SOMP", "1")
            .add("MPC", "1")
            .add("P0B", "0")
            .add("P0R", "0")
            .add("P0V", "0")
            .add("P0X", "0")
            .add("P0Y", "0")
            .add("P0W", width.toString())
            .add("P0H", height.toString())
            .build()
        postSettings2D(host, form)
    }

    /**
     * Richtet die 2D-Matrix ein und legt Segment 0 über das ganze Raster. Gibt die Matrix zurück, die WLED
     * danach meldet. Passt sie nicht, bleibt das Segment unangetastet: Im 1D-Betrieb würde es sonst auf die
     * ersten [width] LEDs gekürzt.
     */
    suspend fun applyMatrix(host: String, width: Int, height: Int, maxSegments: Int): WledMatrixInfo? {
        setMatrix(host, width, height)
        delay(SETTINGS_APPLY_MS)
        val matrix = withRetry { fetchInfo(host) }.leds.matrix
        if (matrix?.w == width && matrix.h == height) {
            withRetry { fitSegmentToMatrix(host, width, height, maxSegments) }
        }
        return matrix
    }

    /** Setzt Segment 0 auf das ganze 2D-Raster (x 0…width, y 0…height); weitere Segmente aus. */
    private suspend fun fitSegmentToMatrix(host: String, width: Int, height: Int, maxSegments: Int) {
        val body = buildJsonObject {
            put("on", true)
            put("mainseg", 0)
            putJsonArray("seg") {
                addJsonObject {
                    put("id", 0)
                    put("start", 0)
                    put("stop", width)
                    put("startY", 0)
                    put("stopY", height)
                    put("grp", 1)
                    put("spc", 0)
                    put("of", 0)
                    put("on", true)
                    put("frz", false)
                }
                for (id in 1 until maxSegments.coerceIn(1, 32)) {
                    addJsonObject {
                        put("id", id)
                        put("on", false)
                    }
                }
            }
        }
        postState(host, body)
    }

    /**
     * Stellt WLED auf 1D (Strip) zurück – nötig, damit beim Scan physische LED-Indizes adressiert werden.
     *
     * Absichtlich nicht mit `SOMP=0`: WLED (0.14/0.15) übernimmt dabei Breite x Höhe der alten Matrix als
     * Strip-Länge und behält die 2D-Segmente bis zum Neustart. Eine 1x1-Matrix weist WLED dagegen als
     * ungültig ab, schaltet dabei selbst auf 1D und setzt Länge und Segmente auf die echten LEDs zurück.
     */
    private suspend fun setStripMode(host: String) = setMatrix(host, 1, 1)

    /**
     * Schaltet eine geladene ledmap ab, ohne die Datei zu löschen: WLED wird angewiesen, eine nicht
     * vorhandene ledmap zu laden, und verwirft dabei die aktuelle Zuordnung. Beim nächsten Neustart
     * oder beim Einrichten der 2D-Matrix lädt WLED die ledmap.json wieder.
     */
    private suspend fun disableLedMap(host: String) {
        withRetry { postState(host, buildJsonObject { put("ledmap", UNUSED_LEDMAP_SLOT) }) }
        // WLED lädt die ledmap nicht im Request, sondern erst im nächsten Durchlauf der Hauptschleife.
        delay(LEDMAP_APPLY_MS)
    }

    /**
     * Sorgt dafür, dass der Controller physische LED-Indizes adressiert: 2D-Matrix aus (falls aktiv)
     * und ledmap abgeschaltet.
     */
    suspend fun ensurePhysicalAddressing(host: String): PhysicalAddressing {
        val matrixActive = activeMatrix(host) != null
        if (matrixActive) {
            setStripMode(host)
            // WLED speichert die Konfiguration und antwortet währenddessen teils mit HTTP 503.
            delay(SETTINGS_APPLY_MS)
        }
        disableLedMap(host)
        // Neuere WLED-Versionen schalten 2D wieder ein, sobald eine ledmap.json mit Breite/Höhe existiert.
        // Ohne geladene ledmap entspricht die Zelle dort trotzdem dem LED-Index.
        val remaining = if (matrixActive) withRetry { activeMatrix(host) } else null
        return PhysicalAddressing(switchedToStrip = matrixActive && remaining == null, matrix = remaining)
    }

    private suspend fun activeMatrix(host: String): WledMatrixInfo? =
        fetchInfo(host).leds.matrix?.takeIf { it.w > 0 && it.h > 0 }

    private suspend fun postSettings2D(host: String, form: FormBody) {
        val request = Request.Builder()
            .url("${baseUrl(host)}/settings/2D")
            .post(form)
            .build()
        try {
            execute(client, request)
        } catch (e: WledHttpException) {
            if (e.code != 401) throw e
            throw WledException(uiText(R.string.error_settings_locked), e)
        }
    }

    /** Lädt die `ledmap.json` als multipart/form-data in das LittleFS des Controllers hoch. */
    suspend fun uploadLedMap(host: String, jsonText: String, fileName: String = "ledmap.json") {
        val filePart = jsonText.toByteArray(Charsets.UTF_8)
            .toRequestBody("application/json".toMediaType())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("data", fileName, filePart)
            .build()
        val request = Request.Builder()
            .url("${baseUrl(host)}/upload")
            .post(multipart)
            .build()
        execute(uploadClient, request)
    }

    /** Sendet `{"rb": true}` – der Controller startet neu und lädt dabei die neue ledmap.json. */
    suspend fun reboot(host: String) {
        try {
            postState(host, buildJsonObject { put("rb", true) })
        } catch (e: IOException) {
            // Der ESP trennt die Verbindung beim Neustart häufig bevor die Antwort ankommt.
        }
    }

    private suspend fun postState(host: String, body: JsonObject) {
        val request = Request.Builder()
            .url("${baseUrl(host)}/json/state")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        execute(client, request)
    }

    private suspend fun <T> withRetry(attempts: Int = 2, block: suspend () -> T): T {
        var lastError: IOException? = null
        repeat(attempts) { attempt ->
            try {
                return block()
            } catch (e: IOException) {
                lastError = e
                if (attempt < attempts - 1) delay(RETRY_DELAY_MS)
            }
        }
        throw lastError ?: WledException(uiText(R.string.error_unknown_network))
    }

    private suspend fun execute(httpClient: OkHttpClient, request: Request): String =
        withContext(Dispatchers.IO) {
            httpClient.newCall(request).await().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw WledHttpException(response.code, request.url.encodedPath)
                }
                text
            }
        }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val WHITE = "FFFFFF"
        private const val BLACK = "000000"
        private const val COLOR_CHUNK = 200
        private const val RETRY_DELAY_MS = 150L

        /** ledmap-Nummer, für die es keine Datei gibt (ledmap9.json) → WLED nutzt keine Zuordnung. */
        private const val UNUSED_LEDMAP_SLOT = 9

        /** Zeit, die WLED nach einer Änderung der 2D-Einstellungen zum Neuaufbau und Speichern braucht. */
        private const val SETTINGS_APPLY_MS = 800L
        private const val LEDMAP_APPLY_MS = 150L

        /**
         * Größte ledmap (in Zellen), die WLED 0.15 vollständig laden kann. WLED liest die Datei in einen
         * festen JSON-Puffer (ESP32 32767, S2 24576, ESP8266 10240 Byte) mit 16 Byte je Eintrag; was nicht
         * hineinpasst, fehlt ohne Fehlermeldung und die LEDs dort bleiben dunkel.
         */
        fun maxLedMapCells(arch: String): Int = when {
            arch.contains("8266") -> 600
            arch.contains("S2", ignoreCase = true) -> 1500
            else -> LedMapConverter.DEFAULT_MAX_CELLS
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(3000, TimeUnit.MILLISECONDS)
            .writeTimeout(3000, TimeUnit.MILLISECONDS)
            .callTimeout(6000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /** Akzeptiert "192.168.1.50", "192.168.1.50:8080", "http://wled.local/" usw. */
        fun baseUrl(host: String): String {
            val cleaned = host.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .trimEnd('/')
            if (cleaned.isEmpty()) throw InvalidAddressException(uiText(R.string.error_no_address))
            val url = "http://$cleaned"
            if (url.toHttpUrlOrNull() == null) {
                throw InvalidAddressException(uiText(R.string.error_invalid_address_value, cleaned))
            }
            return url
        }

        private fun JsonArrayBuilder.addRange(start: Int, stop: Int, color: String) {
            add(start)
            add(stop)
            add(color)
        }

        private fun JsonObject.intValue(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull

        private fun Int.toHex(): String = String.format("%06X", this and 0xFFFFFF)
    }
}

/** Suspendierende OkHttp-Ausführung mit sauberem Abbruch bei Coroutine-Cancellation. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response)
        }

        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isCancelled) return
            continuation.resumeWithException(e)
        }
    })
    continuation.invokeOnCancellation {
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
}
