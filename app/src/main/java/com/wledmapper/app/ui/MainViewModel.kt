package com.wledmapper.app.ui

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wledmapper.app.camera.CameraLocks
import com.wledmapper.app.camera.ExposureRange
import com.wledmapper.app.camera.ExposureRequest
import com.wledmapper.app.camera.ManualExposureRange
import com.wledmapper.app.camera.FrameResult
import com.wledmapper.app.camera.LedDetectorAnalyzer
import com.wledmapper.app.data.settings.AppPreferences
import com.wledmapper.app.data.settings.StoredScan
import com.wledmapper.app.data.settings.StoredSettings
import com.wledmapper.app.data.wled.WledDevice
import com.wledmapper.app.data.wled.WledDiscovery
import com.wledmapper.app.data.wled.WledException
import com.wledmapper.app.data.wled.WledRepository
import com.wledmapper.app.domain.mapping.GridConfig
import com.wledmapper.app.domain.mapping.LedMapConverter
import com.wledmapper.app.domain.mapping.LedMapResult
import com.wledmapper.app.domain.mapping.LedPoint
import com.wledmapper.app.domain.mapping.PointSource
import com.wledmapper.app.domain.mapping.TestGradient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.IOException

enum class AppTab { SETUP, SCAN, GRID }

data class SetupState(
    val host: String = "",
    val deviceName: String? = null,
    val firmware: String? = null,
    val ledCount: Int = 0,
    val maxSegments: Int = 16,
    /** Größte ledmap (in Zellen), die der Controller vollständig laden kann. */
    val maxMapCells: Int = LedMapConverter.DEFAULT_MAX_CELLS,
    val infoLoading: Boolean = false,
    val infoError: String? = null,
    val discovered: List<WledDevice> = emptyList(),
    val discovering: Boolean = false,
    val discoveryError: String? = null,
) {
    val connected: Boolean get() = ledCount > 0 && infoError == null
}

data class DetectionSettings(
    val threshold: Int = 200,
    val preCaptureDelayMs: Int = 120,
    val framesPerLed: Int = 3,
    val autoSkipDim: Boolean = true,
    val exposureIndex: Int = 0,
    val showMask: Boolean = true,
    /** Feste, kurze Belichtungszeit statt Automatik (nur wenn die Kamera das unterstützt). */
    val manualExposure: Boolean = true,
    val exposureUs: Long = 2000L,
)

enum class MapTestPattern { ROWS, COLUMNS, GRADIENT }

/** PHYSICAL: App rechnet Rasterzellen in physische LED-Indizes um (vor dem Upload).
 *  LEDMAP: App sendet Rasterzellen, WLED übersetzt über die hochgeladene ledmap (nach dem Upload). */
enum class MapTestTarget { PHYSICAL, LEDMAP }

data class MapTestState(
    val running: Boolean = false,
    val pattern: MapTestPattern? = null,
    val target: MapTestTarget = MapTestTarget.PHYSICAL,
    val stepMs: Int = 400,
    val highlightRow: Int? = null,
    val highlightCol: Int? = null,
)

enum class ScanPhase { IDLE, PREPARING, RUNNING, PAUSED, WAITING_MANUAL, CONNECTION_LOST, FINISHED }

data class ScanState(
    val phase: ScanPhase = ScanPhase.IDLE,
    val currentIndex: Int = 0,
    val total: Int = 0,
    val points: List<LedPoint?> = emptyList(),
    /** Seitenverhältnis (Breite / Höhe) des Kamerabilds, auf das sich [points] beziehen. */
    val aspectRatio: Float = 1f,
    val connectionError: String? = null,
    val retryInSeconds: Int = 0,
    val info: String? = null,
) {
    val active: Boolean
        get() = phase == ScanPhase.PREPARING || phase == ScanPhase.RUNNING ||
            phase == ScanPhase.PAUSED || phase == ScanPhase.WAITING_MANUAL ||
            phase == ScanPhase.CONNECTION_LOST
    val detectedCount: Int get() = points.count { it != null }
    val progress: Float get() = if (total <= 0) 0f else currentIndex.toFloat() / total
    /** Ein unterbrochener Scan, der fortgesetzt werden kann. */
    val resumable: Boolean
        get() = !active && phase != ScanPhase.FINISHED && total > 0 && currentIndex in 1 until total
}

data class GridSettings(
    val width: Int = 16,
    val height: Int = 32,
    val flipX: Boolean = false,
    val flipY: Boolean = false,
    val rebootAfterUpload: Boolean = true,
)

/** Entscheidung des Nutzers, wenn eine LED nicht erkannt wurde (autoSkipDim aus). */
private sealed interface ManualDecision {
    data class Place(val x: Float, val y: Float) : ManualDecision
    data object Skip : ManualDecision
    data object Retry : ManualDecision
}

private sealed interface Measurement {
    data class Found(val x: Float, val y: Float) : Measurement
    data object NotFound : Measurement
    data object NoFrames : Measurement
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = WledRepository()
    private val discovery = WledDiscovery(application)
    private val preferences = AppPreferences(application)

    /** Gemeinsamer Analyzer für Setup- und Scan-Screen. */
    val analyzer = LedDetectorAnalyzer()
    val frame: StateFlow<FrameResult?> = analyzer.latest

    private val _tab = MutableStateFlow(AppTab.SETUP)
    val tab: StateFlow<AppTab> = _tab.asStateFlow()

    private val _setup = MutableStateFlow(SetupState())
    val setup: StateFlow<SetupState> = _setup.asStateFlow()

    private val _detection = MutableStateFlow(DetectionSettings())
    val detection: StateFlow<DetectionSettings> = _detection.asStateFlow()

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    private val _grid = MutableStateFlow(GridSettings())
    val grid: StateFlow<GridSettings> = _grid.asStateFlow()

    private val _exposureRange = MutableStateFlow<ExposureRange?>(null)
    val exposureRange: StateFlow<ExposureRange?> = _exposureRange.asStateFlow()

    private val _manualRange = MutableStateFlow<ManualExposureRange?>(null)
    val manualRange: StateFlow<ManualExposureRange?> = _manualRange.asStateFlow()

    private val _mapTest = MutableStateFlow(MapTestState())
    val mapTest: StateFlow<MapTestState> = _mapTest.asStateFlow()

    private val _calibrating = MutableStateFlow(false)
    val calibrating: StateFlow<Boolean> = _calibrating.asStateFlow()

    private val _uploading = MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    /** Controller erfolgreich verbunden → Setup darf zur Kamera-Seite wechseln. */
    private val _connectedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val connectedEvents = _connectedEvents.asSharedFlow()

    /** Das berechnete Raster – wird bei jeder Änderung an Punkten oder Rastergröße neu berechnet. */
    val mapResult: StateFlow<LedMapResult?> = combine(
        _scan.map { it.points }.distinctUntilChanged(),
        _grid.map { GridConfig(it.width, it.height, it.flipX, it.flipY) }.distinctUntilChanged(),
    ) { points, config ->
        if (points.none { it != null }) null else LedMapConverter.convert(points, config)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Aus dem LED-Abstand empfohlene Rastergröße (width, height). */
    val gridSuggestion: StateFlow<Pair<Int, Int>?> = combine(
        _scan.map { it.points to it.aspectRatio }.distinctUntilChanged(),
        _setup.map { it.maxMapCells }.distinctUntilChanged(),
    ) { (points, aspectRatio), maxCells -> LedMapConverter.suggestGridSize(points, aspectRatio, maxCells) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var camera: Camera? = null
    private var aeLocked = false

    /** Die Kamera wurde neu gebunden: Belichtung muss erst einschwingen und neu gesperrt werden. */
    private var exposureRelockNeeded = false
    private var scanJob: Job? = null
    private var mapTestJob: Job? = null
    private var calibrationJob: Job? = null
    private var exposureJob: Job? = null
    private var exposureUpdatePending = false
    private var discoveryJob: Job? = null
    private var infoJob: Job? = null
    private val paused = MutableStateFlow(false)
    private val retrySignal = Channel<Unit>(Channel.CONFLATED)
    private var manualDecision: CompletableDeferred<ManualDecision>? = null

    init {
        val stored = preferences.load()
        _setup.update { it.copy(host = stored.host) }
        _detection.value = DetectionSettings(
            threshold = stored.threshold,
            preCaptureDelayMs = stored.preCaptureDelayMs,
            framesPerLed = stored.framesPerLed,
            autoSkipDim = stored.autoSkipDim,
            exposureIndex = stored.exposureIndex,
            manualExposure = stored.manualExposure,
            exposureUs = stored.exposureUs,
        )
        _grid.value = GridSettings(
            width = stored.gridWidth,
            height = stored.gridHeight,
            flipX = stored.flipX,
            flipY = stored.flipY,
            rebootAfterUpload = stored.rebootAfterUpload,
        )
        analyzer.brightnessThreshold = stored.threshold

        viewModelScope.launch {
            val savedScan = preferences.loadScan()
            if (savedScan != null && savedScan.points.size == savedScan.ledCount && savedScan.ledCount > 0) {
                val finished = savedScan.nextIndex >= savedScan.ledCount
                _scan.value = ScanState(
                    phase = if (finished) ScanPhase.FINISHED else ScanPhase.IDLE,
                    currentIndex = savedScan.nextIndex,
                    total = savedScan.ledCount,
                    points = savedScan.points,
                    aspectRatio = savedScan.aspectRatio,
                )
            }
        }
        // Ändert sich das Raster während eines Map-Tests, läuft der Test mit dem neuen Raster weiter.
        viewModelScope.launch {
            mapResult.drop(1).collectLatest { result ->
                delay(MAP_TEST_RESTART_DELAY_MS)
                val test = _mapTest.value
                if (!test.running || test.pattern == null) return@collectLatest
                if (result == null) stopMapTest() else startMapTest(test.pattern)
            }
        }
        if (stored.host.isNotBlank()) loadDeviceInfo()
    }

    // ---------------------------------------------------------------------------------------
    // Navigation & Nachrichten
    // ---------------------------------------------------------------------------------------

    fun selectTab(tab: AppTab) {
        _tab.value = tab
    }

    private fun message(text: String) {
        _messages.tryEmit(text)
    }

    // ---------------------------------------------------------------------------------------
    // Setup: Discovery & Geräte-Info
    // ---------------------------------------------------------------------------------------

    fun startDiscovery() {
        if (discoveryJob?.isActive == true) return
        _setup.update { it.copy(discovering = true, discoveryError = null) }
        discoveryJob = viewModelScope.launch {
            // Die Suche läuft maximal 30 s, um Akku zu sparen.
            withTimeoutOrNull(DISCOVERY_DURATION_MS) {
                discovery.discover()
                    .catch { e ->
                        _setup.update { it.copy(discoveryError = e.message ?: "mDNS-Suche fehlgeschlagen") }
                    }
                    .collect { devices -> _setup.update { it.copy(discovered = devices) } }
            }
            _setup.update { it.copy(discovering = false) }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        _setup.update { it.copy(discovering = false) }
    }

    fun onHostChanged(host: String) {
        _setup.update { it.copy(host = host.trim()) }
    }

    fun selectDevice(device: WledDevice) {
        _setup.update { it.copy(host = device.address) }
        loadDeviceInfo()
    }

    fun loadDeviceInfo() {
        val host = _setup.value.host
        if (host.isBlank()) {
            _setup.update { it.copy(infoError = "Bitte eine IP-Adresse eingeben") }
            return
        }
        persistSettings()
        infoJob?.cancel()
        infoJob = viewModelScope.launch {
            _setup.update { it.copy(infoLoading = true, infoError = null) }
            try {
                val info = repository.fetchInfo(host)
                val ledCount = repository.fetchPhysicalLedCount(host) ?: info.leds.count
                _setup.update {
                    it.copy(
                        deviceName = info.name,
                        firmware = info.ver,
                        ledCount = ledCount,
                        maxSegments = info.leds.maxseg.coerceAtLeast(1),
                        maxMapCells = WledRepository.maxLedMapCells(info.arch),
                        infoLoading = false,
                        infoError = null,
                    )
                }
                if (_grid.value.width * _grid.value.height < ledCount) {
                    message("Hinweis: Das Raster hat weniger Zellen als LEDs – bitte vergrößern.")
                }
                selectMapTestTarget(host)
                if (_setup.value.connected) _connectedEvents.tryEmit(Unit)
            } catch (e: IOException) {
                _setup.update {
                    it.copy(infoLoading = false, infoError = "Keine Verbindung: ${e.message ?: e.javaClass.simpleName}")
                }
            } catch (e: IllegalArgumentException) {
                _setup.update { it.copy(infoLoading = false, infoError = e.message ?: "Ungültige Adresse") }
            }
        }
    }

    /** Wählt das Map-Test-Ziel danach vor, ob auf dem Controller schon eine ledmap.json liegt. */
    private suspend fun selectMapTestTarget(host: String) {
        val present = try {
            repository.fetchLedMap(host) != null
        } catch (e: IOException) {
            return
        }
        _mapTest.update { it.copy(target = if (present) MapTestTarget.LEDMAP else MapTestTarget.PHYSICAL) }
    }

    fun overrideLedCount(count: Int) {
        _setup.update { it.copy(ledCount = count.coerceIn(0, MAX_LEDS)) }
    }

    // ---------------------------------------------------------------------------------------
    // Erkennungs-Einstellungen
    // ---------------------------------------------------------------------------------------

    fun setThreshold(value: Int) {
        val v = value.coerceIn(0, 255)
        analyzer.brightnessThreshold = v
        _detection.update { it.copy(threshold = v) }
    }

    fun setPreCaptureDelay(ms: Int) = _detection.update { it.copy(preCaptureDelayMs = ms.coerceIn(0, 2000)) }

    fun setFramesPerLed(frames: Int) = _detection.update { it.copy(framesPerLed = frames.coerceIn(1, 9)) }

    fun setAutoSkip(enabled: Boolean) = _detection.update { it.copy(autoSkipDim = enabled) }

    fun setShowMask(enabled: Boolean) {
        analyzer.maskEnabled = enabled
        _detection.update { it.copy(showMask = enabled) }
    }

    fun setExposureIndex(index: Int) {
        _detection.update { it.copy(exposureIndex = index) }
        val cam = camera ?: return
        viewModelScope.launch {
            // Eine Belichtungskorrektur wirkt nur bei entsperrter Automatik.
            if (aeLocked && !_scan.value.active) setLocked(cam, false)
            CameraLocks.setExposureIndex(cam, index)
        }
    }

    /** Manuelle (feste) Belichtung ein/aus. */
    fun setManualExposure(enabled: Boolean) {
        _detection.update { it.copy(manualExposure = enabled) }
        val cam = camera ?: return
        viewModelScope.launch {
            if (useManualExposure()) {
                setLocked(cam, true)
                exposureRelockNeeded = false
            } else {
                setLocked(cam, false)
                CameraLocks.setExposureIndex(cam, _detection.value.exposureIndex)
                exposureRelockNeeded = true
            }
        }
    }

    /** Belichtungszeit in Mikrosekunden für die manuelle Belichtung. */
    fun setExposureUs(us: Long) {
        val range = _manualRange.value
        val clamped = if (range != null) us.coerceIn(range.minExposureUs, range.maxExposureUs) else us
        _detection.update { it.copy(exposureUs = clamped) }
        if (useManualExposure()) requestExposureUpdate()
    }

    /** Überträgt Regler-Änderungen nacheinander; Zwischenwerte während einer laufenden Anfrage entfallen. */
    private fun requestExposureUpdate() {
        exposureUpdatePending = true
        if (exposureJob?.isActive == true) return
        exposureJob = viewModelScope.launch {
            while (exposureUpdatePending) {
                exposureUpdatePending = false
                camera?.let { setLocked(it, true) }
            }
        }
    }

    private fun useManualExposure(): Boolean = _detection.value.manualExposure && _manualRange.value != null

    fun persistSettings() {
        val s = _setup.value
        val d = _detection.value
        val g = _grid.value
        preferences.save(
            StoredSettings(
                host = s.host,
                threshold = d.threshold,
                preCaptureDelayMs = d.preCaptureDelayMs,
                framesPerLed = d.framesPerLed,
                autoSkipDim = d.autoSkipDim,
                exposureIndex = d.exposureIndex,
                manualExposure = d.manualExposure,
                exposureUs = d.exposureUs,
                gridWidth = g.width,
                gridHeight = g.height,
                flipX = g.flipX,
                flipY = g.flipY,
                rebootAfterUpload = g.rebootAfterUpload,
            )
        )
    }

    // ---------------------------------------------------------------------------------------
    // Kamera
    // ---------------------------------------------------------------------------------------

    /** Wird vom CameraPreview aufgerufen, sobald die Kamera gebunden bzw. wieder gelöst ist. */
    fun onCameraBound(boundCamera: Camera?) {
        camera = boundCamera
        if (boundCamera == null) {
            if (calibrationJob?.isActive == true) {
                calibrationJob?.cancel()
                message("Kalibrierung abgebrochen – Kamera wurde geschlossen")
            }
            _exposureRange.value = null
            analyzer.clearLatest()
            return
        }
        _exposureRange.value = CameraLocks.exposureRange(boundCamera)
        _manualRange.value = CameraLocks.manualExposureRange(boundCamera)
        // Nach einem Neu-Binden sind die Capture-Request-Optionen zurückgesetzt.
        aeLocked = false
        if (useManualExposure()) {
            // Feste Belichtung braucht kein Einschwingen und kann sofort gesetzt werden.
            exposureRelockNeeded = false
            viewModelScope.launch { setLocked(boundCamera, true) }
        } else {
            // Automatik: nicht sofort sperren, Scan und Kalibrierung lassen erst einschwingen.
            CameraLocks.setExposureIndex(boundCamera, _detection.value.exposureIndex)
            exposureRelockNeeded = true
        }
    }

    /** Wird aufgerufen, wenn der Scan-Screen verlassen wird: laufender Scan pausiert. */
    fun onScanScreenHidden() {
        val st = _scan.value
        if (st.phase == ScanPhase.RUNNING || st.phase == ScanPhase.PREPARING) pauseScan()
    }

    private fun exposureRequest(locked: Boolean): ExposureRequest {
        val range = _manualRange.value
        val manual = if (useManualExposure() && range != null) {
            _detection.value.exposureUs.coerceIn(range.minExposureUs, range.maxExposureUs)
        } else {
            null
        }
        return ExposureRequest(manualExposureUs = manual, iso = range?.iso ?: 100, locked = locked)
    }

    private suspend fun setLocked(cam: Camera, locked: Boolean) {
        try {
            CameraLocks.apply(cam, exposureRequest(locked))
            aeLocked = locked
        } catch (e: CancellationException) {
            throw e
        } catch (e: CameraControl.OperationCanceledException) {
            // Durch eine neuere Anfrage ersetzt oder Kamera gelöst – kein Fehler.
        } catch (e: Exception) {
            message("Belichtung konnte nicht ${if (locked) "gesperrt" else "entsperrt"} werden")
        }
    }

    /** Entsperren, Belichtung einschwingen lassen, sperren. Die LEDs müssen dabei aus sein. */
    private suspend fun settleAndLockExposure(cam: Camera) {
        exposureRelockNeeded = false
        if (useManualExposure()) {
            setLocked(cam, true)
            delay(LOCK_SETTLE_MS)
            return
        }
        setLocked(cam, false)
        delay(AE_SETTLE_MS)
        setLocked(cam, true)
        delay(LOCK_SETTLE_MS)
    }

    /**
     * Auto-Kalibrierung:
     * 1. WLED wie für den Scan vorbereiten (volle Helligkeit, nur Segment 0), alle LEDs aus, Belichtung setzen/einschwingen und sperren.
     * 2. Umgebungslicht als robustes Maximum messen (einzelne Hotpixel/Reflexe werden ignoriert).
     * 3. Zur Kontrolle drei LEDs kurz einschalten und deren Helligkeit messen.
     * 4. Ist die Umgebung zu hell, wird die Belichtung automatisch Stufe für Stufe gesenkt
     *    (sind die LEDs zu dunkel, angehoben) und neu gemessen.
     * 5. Schwellenwert = Umgebung + 25 (aber sicher unterhalb der LED-Helligkeit).
     */
    fun autoCalibrate() {
        if (_calibrating.value || _scan.value.active) return
        val cam = camera
        if (cam == null) {
            message("Kamera ist nicht aktiv")
            return
        }
        val s = _setup.value
        val before = _detection.value
        val runningTest = detachMapTest()
        calibrationJob = viewModelScope.launch {
            _calibrating.value = true
            var completed = false
            try {
                runningTest?.cancelAndJoin()
                val host = s.host.takeIf { it.isNotBlank() }
                if (host != null) {
                    val addressing = repository.ensurePhysicalAddressing(host)
                    if (s.ledCount > 0) {
                        repository.prepareForScan(host, s.ledCount, s.maxSegments, addressing.matrix)
                    } else {
                        repository.allOff(host, s.ledCount)
                    }
                }

                var ambient = 0
                var peak: Int? = null
                var round = 0
                while (true) {
                    settleAndLockExposure(cam)
                    ambient = measureAmbient() ?: run {
                        message("Keine Kamerabilder erhalten – Kalibrierung abgebrochen")
                        return@launch
                    }
                    peak = if (host != null && s.ledCount > 0) probeLedPeak(host, s.ledCount) else null
                    val direction = when {
                        ambient > AMBIENT_TARGET_MAX -> -1
                        peak != null && peak >= 250 && ambient > AMBIENT_COMFORT -> -1
                        peak != null && peak < LED_TARGET_MIN && ambient < AMBIENT_COMFORT -> +1
                        else -> 0
                    }
                    round++
                    // Nur verstellen, wenn danach noch gemessen wird.
                    if (direction == 0 || round >= MAX_CALIBRATION_ROUNDS || !stepExposure(cam, direction)) break
                }

                var threshold = ambient + 25
                val ledPeak = peak
                if (ledPeak != null) threshold = minOf(threshold, ledPeak - 15).coerceAtLeast(ambient + 5)
                threshold = threshold.coerceIn(1, 254)
                setThreshold(threshold)
                completed = true
                persistSettings()

                val exposureText = exposureLabel()
                message(
                    when {
                        ledPeak != null && ledPeak < ambient + 20 ->
                            "LEDs kaum heller als die Umgebung (LED $ledPeak, Umgebung $ambient). " +
                                "Raum weiter abdunkeln oder näher heran."
                        ambient + 25 > 254 ->
                            "Umgebung trotz kürzester Belichtung sehr hell ($ambient) – Lichtquelle aus dem Bild nehmen"
                        ledPeak != null ->
                            "Kalibriert: Umgebung $ambient, LED $ledPeak → Schwellenwert $threshold ($exposureText)"
                        else ->
                            "Kalibriert: Umgebung $ambient → Schwellenwert $threshold ($exposureText)"
                    }
                )
            } catch (e: IOException) {
                message("WLED nicht erreichbar: ${e.message}")
            } catch (e: IllegalArgumentException) {
                message(e.message ?: "Ungültige Adresse")
            } finally {
                if (!completed) restoreExposure(before)
                _calibrating.value = false
            }
        }
    }

    /** Nach einer abgebrochenen Kalibrierung: Belichtung wieder passend zum alten Schwellenwert. */
    private fun restoreExposure(before: DetectionSettings) {
        _detection.update { it.copy(exposureUs = before.exposureUs, exposureIndex = before.exposureIndex) }
        val cam = camera ?: return
        if (useManualExposure()) {
            requestExposureUpdate()
        } else {
            CameraLocks.setExposureIndex(cam, before.exposureIndex)
            exposureRelockNeeded = true
        }
    }

    /** Hellster Bereich bei ausgeschalteten LEDs (robustes Maximum über mehrere Frames). */
    private suspend fun measureAmbient(): Int? {
        val since = System.nanoTime()
        val frames = withTimeoutOrNull(CALIBRATION_WINDOW_MS) {
            analyzer.frames.filter { it.timestampNanos >= since }.take(CALIBRATION_FRAMES).toList()
        }
        if (frames.isNullOrEmpty()) return null
        return frames.maxOf { it.robustMaxLuma }
    }

    /** Schaltet drei verteilte LEDs ein und misst, wie hell sie im Bild erscheinen. */
    private suspend fun probeLedPeak(host: String, ledCount: Int): Int? {
        val probes = listOf(ledCount / 4, ledCount / 2, ledCount * 3 / 4).distinct()
        repository.showOnly(host, ledCount, probes)
        delay(_detection.value.preCaptureDelayMs.toLong() + 150L)
        val since = System.nanoTime()
        val frames = withTimeoutOrNull(CALIBRATION_WINDOW_MS) {
            analyzer.frames.filter { it.timestampNanos >= since }.take(PROBE_FRAMES).toList()
        }
        repository.allOff(host, ledCount)
        delay(_detection.value.preCaptureDelayMs.toLong() + 100L)
        return frames?.takeIf { it.isNotEmpty() }?.maxOf { it.robustMaxLuma }
    }

    /** Belichtung eine Stufe (≈ 1 Blende) dunkler (-1) oder heller (+1). false = Grenze erreicht. */
    private fun stepExposure(cam: Camera, direction: Int): Boolean {
        val range = _manualRange.value
        if (useManualExposure() && range != null) {
            val current = _detection.value.exposureUs
            val next = (if (direction < 0) current / 2 else current * 2)
                .coerceIn(range.minExposureUs, range.maxExposureUs)
            if (next == current) return false
            _detection.update { it.copy(exposureUs = next) }
            return true
        }
        val ev = _exposureRange.value ?: return false
        if (!ev.supported || ev.stepEv <= 0f) return false
        val stepsPerEv = kotlin.math.max(1, kotlin.math.round(1f / ev.stepEv).toInt())
        val current = _detection.value.exposureIndex
        val next = (current + direction * stepsPerEv).coerceIn(ev.minIndex, ev.maxIndex)
        if (next == current) return false
        _detection.update { it.copy(exposureIndex = next) }
        CameraLocks.setExposureIndex(cam, next)
        return true
    }

    private fun exposureLabel(): String {
        if (useManualExposure()) return "Belichtung ${formatExposure(_detection.value.exposureUs)}"
        val ev = _exposureRange.value ?: return "Automatik"
        return String.format(java.util.Locale.GERMANY, "Belichtung %+.1f EV", _detection.value.exposureIndex * ev.stepEv)
    }

    // ---------------------------------------------------------------------------------------
    // Scan-State-Machine
    // ---------------------------------------------------------------------------------------

    fun startScan(resume: Boolean = false) {
        if (_calibrating.value) {
            message("Bitte warten, bis die Kalibrierung fertig ist")
            return
        }
        if (_uploading.value) {
            message("Bitte warten, bis der Upload fertig ist")
            return
        }
        val s = _setup.value
        if (s.host.isBlank() || s.ledCount <= 0) {
            message("Zuerst im Setup mit einem WLED-Controller verbinden")
            _tab.value = AppTab.SETUP
            return
        }
        if (camera == null) {
            message("Kamera ist nicht aktiv")
            return
        }
        try {
            WledRepository.baseUrl(s.host)
        } catch (e: IllegalArgumentException) {
            message(e.message ?: "Ungültige Adresse")
            return
        }
        persistSettings()
        scanJob?.cancel()
        manualDecision?.cancel()
        manualDecision = null
        paused.value = false

        val previous = _scan.value
        val canResume = resume && previous.total == s.ledCount && previous.points.size == s.ledCount
        val startIndex = if (canResume) previous.currentIndex.coerceIn(0, s.ledCount) else 0
        val points = if (canResume) previous.points else List<LedPoint?>(s.ledCount) { null }

        _scan.value = ScanState(
            phase = ScanPhase.PREPARING,
            currentIndex = startIndex,
            total = s.ledCount,
            points = points,
            aspectRatio = if (canResume) previous.aspectRatio else 1f,
        )
        val runningTest = detachMapTest()
        scanJob = viewModelScope.launch {
            runningTest?.cancelAndJoin()
            runScan(s.host, s.ledCount, s.maxSegments, startIndex)
        }
    }

    fun pauseScan() {
        if (!_scan.value.active) return
        paused.value = true
        _scan.update { if (it.phase == ScanPhase.RUNNING || it.phase == ScanPhase.PREPARING) it.copy(phase = ScanPhase.PAUSED) else it }
        saveScanSnapshot()
    }

    fun resumeScan() {
        paused.value = false
        _scan.update { if (it.phase == ScanPhase.PAUSED) it.copy(phase = ScanPhase.RUNNING, info = null) else it }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        manualDecision?.cancel()
        manualDecision = null
        paused.value = false
        _scan.update { it.copy(phase = ScanPhase.IDLE, connectionError = null, info = null) }
        saveScanSnapshot()
        val s = _setup.value
        val cam = camera
        viewModelScope.launch {
            runCatching { repository.allOff(s.host, s.ledCount) }
            if (cam != null) setLocked(cam, false)
        }
    }

    /** "Jetzt erneut versuchen" im Verbindungs-Banner. */
    fun retryConnectionNow() {
        retrySignal.trySend(Unit)
    }

    /** Touch-to-Place: Normalisierte Koordinate einer verdeckten / nicht erkannten LED. */
    fun placeManual(x: Float, y: Float) {
        manualDecision?.complete(ManualDecision.Place(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)))
    }

    fun skipCurrentLed() {
        manualDecision?.complete(ManualDecision.Skip)
    }

    fun retryCurrentLed() {
        manualDecision?.complete(ManualDecision.Retry)
    }

    fun clearScan() {
        if (_scan.value.active) return
        _scan.value = ScanState()
        viewModelScope.launch { preferences.saveScan(StoredScan("", 0, 0, emptyList())) }
    }

    private suspend fun runScan(host: String, ledCount: Int, maxSegments: Int, startIndex: Int) {
        // Vorbereitung: Segment konfigurieren, alle LEDs aus.
        withConnectionRecovery(startIndex) {
            // 2D-Matrix aus und ledmap ab, sonst würde WLED die Indizes beim Scan umrechnen.
            val addressing = repository.ensurePhysicalAddressing(host)
            if (addressing.switchedToStrip) message("WLED für den Scan auf 1D (Strip) umgestellt")
            repository.prepareForScan(host, ledCount, maxSegments, addressing.matrix)
        }

        // Belichtung bei ausgeschalteten LEDs sperren (falls nicht schon durch die Kalibrierung).
        camera?.let { cam ->
            if (!aeLocked || exposureRelockNeeded) settleAndLockExposure(cam)
        }

        var index = startIndex
        while (index < ledCount) {
            awaitNotPaused()

            // Kamera wurde während des Scans neu gebunden (z. B. Tab-Wechsel): bei dunklen LEDs neu sperren.
            val reboundCamera = camera
            if (exposureRelockNeeded && reboundCamera != null) {
                withConnectionRecovery(index) { repository.allOff(host, ledCount) }
                settleAndLockExposure(reboundCamera)
                continue
            }
            _scan.update { it.copy(phase = ScanPhase.RUNNING, currentIndex = index, info = null) }

            // 1. LED i einschalten (mit Auto-Recovery bei Verbindungsverlust)
            withConnectionRecovery(index) { repository.lightSingle(host, index, ledCount) }

            // 2. Warten, bis die LED sicher leuchtet und ein neuer Frame belichtet ist
            val settings = _detection.value
            delay(settings.preCaptureDelayMs.toLong())

            // 3. Mehrere Frames auswerten, Median bilden
            val measurement = measure(settings.framesPerLed)
            // Kamera erst während der Messung neu gebunden → Belichtung war nicht gesperrt, LED wiederholen.
            if (exposureRelockNeeded && camera != null) continue
            val point: LedPoint? = when (val m = measurement) {
                is Measurement.Found -> LedPoint(index, m.x, m.y, PointSource.DETECTED)
                Measurement.NoFrames -> {
                    // Kamera liefert keine Bilder (z. B. Screen verlassen) → pausieren, LED wiederholen.
                    paused.value = true
                    _scan.update { it.copy(phase = ScanPhase.PAUSED, info = "Keine Kamerabilder – Scan pausiert") }
                    continue
                }
                Measurement.NotFound -> {
                    // 4. Nicht erkannt: automatisch überspringen oder Nutzer entscheiden lassen
                    if (settings.autoSkipDim) {
                        null
                    } else {
                        when (val decision = awaitManualDecision(index)) {
                            is ManualDecision.Place -> LedPoint(index, decision.x, decision.y, PointSource.MANUAL)
                            ManualDecision.Skip -> null
                            ManualDecision.Retry -> continue
                        }
                    }
                }
            }

            _scan.update { st ->
                val updated = st.points.toMutableList().also { list -> if (index < list.size) list[index] = point }
                st.copy(
                    points = updated,
                    currentIndex = index + 1,
                    aspectRatio = analyzer.latest.value?.aspectRatio ?: st.aspectRatio,
                )
            }
            if ((index + 1) % SNAPSHOT_INTERVAL == 0) saveScanSnapshot()
            index++
        }

        runCatching { repository.allOff(host, ledCount) }
        camera?.let { setLocked(it, false) }
        _scan.update { it.copy(phase = ScanPhase.FINISHED, currentIndex = ledCount, info = null) }
        saveScanSnapshot()
        val detected = _scan.value.detectedCount
        val finished = _scan.value
        val suggestion = withContext(Dispatchers.Default) {
            LedMapConverter.suggestGridSize(finished.points, finished.aspectRatio, _setup.value.maxMapCells)
        }
        if (suggestion != null) {
            _grid.update { it.copy(width = suggestion.first, height = suggestion.second) }
            persistSettings()
            message("Scan abgeschlossen: $detected von $ledCount LEDs erfasst · Raster ${suggestion.first} x ${suggestion.second}")
        } else {
            message("Scan abgeschlossen: $detected von $ledCount LEDs erfasst")
        }
        _tab.value = AppTab.GRID
    }

    private suspend fun awaitNotPaused() {
        if (!paused.value) return
        _scan.update { it.copy(phase = ScanPhase.PAUSED) }
        paused.first { !it }
        _scan.update { it.copy(phase = ScanPhase.RUNNING, info = null) }
    }

    private suspend fun awaitManualDecision(index: Int): ManualDecision {
        val deferred = CompletableDeferred<ManualDecision>()
        manualDecision = deferred
        _scan.update {
            it.copy(
                phase = ScanPhase.WAITING_MANUAL,
                currentIndex = index,
                info = "LED $index nicht erkannt – tippe auf ihre Position im Bild",
            )
        }
        return try {
            deferred.await()
        } finally {
            manualDecision = null
            _scan.update { it.copy(phase = ScanPhase.RUNNING, info = null) }
        }
    }

    /**
     * Wertet [frames] Kamera-Frames aus, die **nach** dem Pre-Capture-Delay aufgenommen wurden,
     * und bildet den Median der erkannten Koordinaten. Die Mehrheit der Frames muss eine LED zeigen.
     */
    private suspend fun measure(frames: Int): Measurement {
        val since = System.nanoTime()
        val results = withTimeoutOrNull(FRAME_TIMEOUT_BASE_MS + frames * FRAME_TIMEOUT_PER_FRAME_MS) {
            analyzer.frames.filter { it.timestampNanos >= since }.take(frames).toList()
        }
        if (results.isNullOrEmpty()) return Measurement.NoFrames
        val hits = results.filter { it.detected }
        if (hits.size * 2 < results.size || hits.isEmpty()) return Measurement.NotFound
        return Measurement.Found(median(hits.map { it.x }), median(hits.map { it.y }))
    }

    /**
     * Führt [block] aus. Bei Netzwerkfehlern pausiert der Scan, zeigt den Retry-Banner und versucht
     * es mit steigendem Abstand (bzw. sofort per Button) erneut – exakt beim selben LED-Index.
     */
    private suspend fun <T> withConnectionRecovery(index: Int, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                val result = block()
                if (_scan.value.phase == ScanPhase.CONNECTION_LOST) {
                    _scan.update { it.copy(phase = ScanPhase.RUNNING, connectionError = null, retryInSeconds = 0) }
                    message("Verbindung wiederhergestellt – weiter bei LED $index")
                }
                return result
            } catch (e: IOException) {
                attempt++
                val waitSeconds = RETRY_BACKOFF_SECONDS[minOf(attempt - 1, RETRY_BACKOFF_SECONDS.lastIndex)]
                _scan.update {
                    it.copy(
                        phase = ScanPhase.CONNECTION_LOST,
                        currentIndex = index,
                        connectionError = e.message ?: e.javaClass.simpleName,
                        retryInSeconds = waitSeconds,
                    )
                }
                saveScanSnapshot()
                // Countdown bis zum nächsten automatischen Versuch, abbrechbar per Retry-Button.
                withTimeoutOrNull(waitSeconds * 1000L) {
                    var remaining = waitSeconds
                    while (remaining > 0) {
                        val pressed = withTimeoutOrNull(1000L) { retrySignal.receive() }
                        if (pressed != null) break
                        remaining--
                        _scan.update { it.copy(retryInSeconds = remaining) }
                    }
                }
                awaitNotPausedWhileDisconnected()
            }
        }
    }

    /** Pausiert der Nutzer während eines Verbindungsfehlers, wird erst nach Fortsetzen erneut versucht. */
    private suspend fun awaitNotPausedWhileDisconnected() {
        if (paused.value) {
            paused.first { !it }
        }
    }

    private fun saveScanSnapshot() {
        val st = _scan.value
        val host = _setup.value.host
        if (st.total <= 0) return
        viewModelScope.launch {
            preferences.saveScan(StoredScan(host, st.total, st.currentIndex, st.points, st.aspectRatio))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Grid-Editor & Export
    // ---------------------------------------------------------------------------------------

    fun setGridWidth(width: Int) {
        _grid.update { it.copy(width = width.coerceIn(1, LedMapConverter.MAX_GRID_SIZE)) }
        persistSettings()
    }

    fun setGridHeight(height: Int) {
        _grid.update { it.copy(height = height.coerceIn(1, LedMapConverter.MAX_GRID_SIZE)) }
        persistSettings()
    }

    fun setFlipX(enabled: Boolean) {
        _grid.update { it.copy(flipX = enabled) }
        persistSettings()
    }

    fun setFlipY(enabled: Boolean) {
        _grid.update { it.copy(flipY = enabled) }
        persistSettings()
    }

    fun setRebootAfterUpload(enabled: Boolean) {
        _grid.update { it.copy(rebootAfterUpload = enabled) }
        persistSettings()
    }

    /** Übernimmt die aus dem LED-Abstand empfohlene Rastergröße. */
    fun applySuggestedGridSize() {
        val suggestion = gridSuggestion.value
        if (suggestion == null) {
            message("Zu wenige Punkte für einen Vorschlag")
            return
        }
        _grid.update { it.copy(width = suggestion.first, height = suggestion.second) }
        persistSettings()
    }

    // ---------------------------------------------------------------------------------------
    // Map-Test auf den echten LEDs
    // ---------------------------------------------------------------------------------------

    fun setMapTestTarget(target: MapTestTarget) {
        val wasRunning = _mapTest.value.running
        val pattern = _mapTest.value.pattern
        _mapTest.update { it.copy(target = target) }
        if (wasRunning && pattern != null) startMapTest(pattern)
    }

    fun setMapTestSpeed(stepMs: Int) {
        _mapTest.update { it.copy(stepMs = stepMs.coerceIn(100, 2000)) }
    }

    fun startMapTest(pattern: MapTestPattern) {
        val result = mapResult.value
        val s = _setup.value
        if (result == null) {
            message("Noch keine Messdaten vorhanden")
            return
        }
        if (s.host.isBlank() || s.ledCount <= 0) {
            message("Nicht mit WLED verbunden")
            return
        }
        if (_scan.value.active) {
            message("Während eines Scans nicht möglich")
            return
        }
        if (_calibrating.value) {
            message("Während der Kalibrierung nicht möglich")
            return
        }
        if (_uploading.value) {
            message("Bitte warten, bis der Upload fertig ist")
            return
        }
        val previousTest = detachMapTest()
        _mapTest.update { it.copy(running = true, pattern = pattern, highlightRow = null, highlightCol = null) }
        mapTestJob = viewModelScope.launch {
            try {
                previousTest?.cancelAndJoin()
                runMapTest(s.host, s.ledCount, s.maxSegments, result, pattern)
            } catch (e: IOException) {
                message("Map-Test abgebrochen: ${e.message}")
                _mapTest.update { it.copy(running = false, pattern = null, highlightRow = null, highlightCol = null) }
            } catch (e: IllegalArgumentException) {
                message(e.message ?: "Ungültige Adresse")
                _mapTest.update { it.copy(running = false, pattern = null, highlightRow = null, highlightCol = null) }
            }
        }
    }

    /**
     * Setzt den Map-Test-Zustand zurück und bricht den laufenden Job ab. Wer danach LEDs ansteuert, wartet
     * erst auf dessen Ende (`cancelAndJoin`), damit kein später Request mehr dazwischenfunkt.
     */
    private fun detachMapTest(): Job? {
        val job = mapTestJob
        job?.cancel()
        mapTestJob = null
        _mapTest.update { it.copy(running = false, pattern = null, highlightRow = null, highlightCol = null) }
        return job
    }

    /** Wird aufgerufen, wenn der Grid-Tab verlassen wird. */
    fun onGridScreenHidden() {
        if (_mapTest.value.running) stopMapTest()
    }

    fun stopMapTest() {
        val target = _mapTest.value.target
        val runningTest = detachMapTest()
        val s = _setup.value
        if (s.host.isBlank()) return
        val total = addressableCount(target)
        mapTestJob = viewModelScope.launch {
            runningTest?.cancelAndJoin()
            try {
                repository.allOff(s.host, total)
            } catch (e: IOException) {
                message("LEDs konnten nicht ausgeschaltet werden: ${e.message}")
            } catch (e: IllegalArgumentException) {
                message(e.message ?: "Ungültige Adresse")
            }
        }
    }

    /** Anzahl der Indizes, die WLED kennt: bei aktiver Matrix alle Rasterzellen, sonst die LEDs. */
    private fun addressableCount(target: MapTestTarget): Int {
        val ledCount = _setup.value.ledCount
        val result = mapResult.value
        return if (target == MapTestTarget.LEDMAP && result != null) {
            maxOf(result.width * result.height, ledCount)
        } else {
            ledCount
        }
    }

    /** Liegt auf dem Controller genau die ledmap, die zum aktuellen Raster gehört? */
    private suspend fun isUploaded(host: String, result: LedMapResult): Boolean {
        val stored = repository.fetchLedMap(host) ?: return false
        val expected = withContext(Dispatchers.Default) {
            Json.parseToJsonElement(LedMapConverter.toJson(result)).jsonObject
        }
        return listOf("width", "height", "map").all { stored[it] == expected[it] }
    }

    private suspend fun runMapTest(
        host: String,
        ledCount: Int,
        maxSegments: Int,
        result: LedMapResult,
        pattern: MapTestPattern,
    ) {
        val target = _mapTest.value.target
        val width = result.width
        val height = result.height
        val total: Int
        // Rasterzelle → Index, den WLED bekommt.
        val indexOfCell: (Int) -> Int
        if (target == MapTestTarget.LEDMAP) {
            // WLED nimmt die Maße aus der ledmap.json – ein inzwischen geändertes Raster würde falsch angezeigt.
            if (!isUploaded(host, result)) {
                throw WledException("Auf WLED liegt keine ledmap.json zum aktuellen Raster – bitte zuerst hochladen")
            }
            // 2D-Matrix passend zur ledmap einrichten (lädt die ledmap.json auf dem Controller neu).
            val matrix = repository.applyMatrix(host, width, height, maxSegments)
            if (matrix?.w != width || matrix.h != height) throw WledException(matrixHint(width, height))
            repository.prepareForMapTest(host, maxSegments)
            total = maxOf(width * height, ledCount)
            indexOfCell = { cell -> if (result.map[cell] >= 0) cell else -1 }
        } else {
            val addressing = repository.ensurePhysicalAddressing(host)
            repository.prepareForScan(host, ledCount, maxSegments, addressing.matrix)
            total = ledCount
            indexOfCell = { cell -> result.map[cell] }
        }

        when (pattern) {
            MapTestPattern.GRADIENT -> {
                val colors = IntArray(total)
                for (cell in 0 until width * height) {
                    val index = indexOfCell(cell)
                    if (index in 0 until total) colors[index] = TestGradient.colorForRow(cell / width, height)
                }
                repository.setColors(host, colors)
            }

            MapTestPattern.ROWS -> while (true) {
                // Von unten nach oben
                for (row in height - 1 downTo 0) {
                    val indices = (0 until width).map { col -> indexOfCell(row * width + col) }.filter { it >= 0 }
                    if (indices.isEmpty()) continue
                    _mapTest.update { it.copy(highlightRow = row, highlightCol = null) }
                    repository.showOnly(host, total, indices, TestGradient.colorForRow(row, height))
                    delay(_mapTest.value.stepMs.toLong())
                }
            }

            MapTestPattern.COLUMNS -> while (true) {
                // Von links nach rechts
                for (col in 0 until width) {
                    val indices = (0 until height).map { row -> indexOfCell(row * width + col) }.filter { it >= 0 }
                    if (indices.isEmpty()) continue
                    _mapTest.update { it.copy(highlightCol = col, highlightRow = null) }
                    repository.showOnly(host, total, indices, COLUMN_TEST_COLOR)
                    delay(_mapTest.value.stepMs.toLong())
                }
            }
        }
    }

    fun currentJson(): String? = mapResult.value?.let { LedMapConverter.toJson(it) }

    fun uploadToWled() {
        val result = mapResult.value
        val host = _setup.value.host
        if (result == null) {
            message("Noch keine Messdaten vorhanden")
            return
        }
        if (host.isBlank()) {
            message("Keine WLED-Adresse gesetzt")
            return
        }
        if (_uploading.value) return
        // Der Upload schaltet WLED auf 2D um – ein laufender Scan würde danach falsche LEDs ansteuern.
        if (_scan.value.active || _calibrating.value) {
            message("Während Scan oder Kalibrierung nicht möglich")
            return
        }
        val maxCells = _setup.value.maxMapCells
        val runningTest = detachMapTest()
        _uploading.value = true
        viewModelScope.launch {
            try {
                runningTest?.cancelAndJoin()
                val json = withContext(Dispatchers.Default) { LedMapConverter.toJson(result) }
                repository.uploadLedMap(host, json)
                _mapTest.update { it.copy(target = MapTestTarget.LEDMAP) }
                // 2D-Matrix in WLED passend einstellen (WLED lädt dabei die neue ledmap.json) und Segment 0
                // über das ganze Raster legen, damit Effekte die komplette Matrix nutzen.
                val matrix = repository.applyMatrix(host, result.width, result.height, _setup.value.maxSegments)
                val matrixOk = matrix != null && matrix.w == result.width && matrix.h == result.height
                if (_grid.value.rebootAfterUpload) repository.reboot(host)
                message(
                    when {
                        matrixOk && result.map.size > maxCells ->
                            "ledmap.json hochgeladen, aber ${result.map.size} Zellen sind für WLED 0.15 zu viel " +
                                "(max. ca. $maxCells): Ein Teil der LEDs kann dunkel bleiben. Bitte Raster verkleinern."
                        matrixOk -> "ledmap.json hochgeladen und 2D-Matrix ${result.width} x ${result.height} in WLED eingestellt" +
                            if (_grid.value.rebootAfterUpload) " – WLED startet neu" else ""
                        else -> "ledmap.json hochgeladen, aber WLED meldet keine passende 2D-Matrix " +
                            "(${matrix?.w ?: 0} x ${matrix?.h ?: 0}). ${matrixHint(result.width, result.height)}"
                    }
                )
            } catch (e: IOException) {
                message("Upload fehlgeschlagen: ${e.message}")
            } catch (e: IllegalArgumentException) {
                message(e.message ?: "Ungültige Adresse")
            } finally {
                _uploading.value = false
            }
        }
    }

    fun turnAllOff() {
        val s = _setup.value
        if (s.host.isBlank()) return
        viewModelScope.launch {
            try {
                repository.allOff(s.host, addressableCount(_mapTest.value.target))
            } catch (e: IOException) {
                message("WLED nicht erreichbar: ${e.message}")
            } catch (e: IllegalArgumentException) {
                message(e.message ?: "Ungültige Adresse")
            }
        }
    }

    fun saveToUri(contentResolver: ContentResolver, uri: Uri) {
        val json = currentJson() ?: return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("Datei konnte nicht geöffnet werden")
                }.isSuccess
            }
            message(if (ok) "ledmap.json gespeichert" else "Speichern fehlgeschlagen")
        }
    }

    override fun onCleared() {
        super.onCleared()
        mapTestJob?.cancel()
        discoveryJob?.cancel()
        persistSettings()
    }

    companion object {
        private const val MAX_LEDS = 4096
        private const val MAP_TEST_RESTART_DELAY_MS = 400L
        private const val DISCOVERY_DURATION_MS = 30_000L
        private const val AE_SETTLE_MS = 800L
        private const val LOCK_SETTLE_MS = 300L
        private const val CALIBRATION_WINDOW_MS = 1500L
        private const val CALIBRATION_FRAMES = 8
        private const val PROBE_FRAMES = 4
        private const val MAX_CALIBRATION_ROUNDS = 7
        private const val AMBIENT_TARGET_MAX = 150
        private const val AMBIENT_COMFORT = 90
        private const val LED_TARGET_MIN = 180
        private const val COLUMN_TEST_COLOR = 0x00E5FF

        /** Hinweis: WLED wertet die ledmap nur bei eingerichteter 2D-Matrix als Raster aus. */
        fun matrixHint(width: Int, height: Int): String = if (width < 2 || height < 2) {
            "WLED braucht für 2D mindestens 2 x 2 Zellen – bitte das Raster vergrößern."
        } else {
            "Bitte in WLED unter Einstellungen → 2D eine Matrix mit $width x $height einstellen " +
                "(evtl. ist ein Einstellungs-PIN gesetzt oder die Firmware ohne 2D gebaut)."
        }

        /** Belichtungszeit als Kehrwert, z. B. 2000 µs → "1/500 s". */
        fun formatExposure(us: Long): String =
            "1/${kotlin.math.round(1_000_000.0 / us.coerceAtLeast(1L)).toInt()} s"
        private const val FRAME_TIMEOUT_BASE_MS = 1500L
        private const val FRAME_TIMEOUT_PER_FRAME_MS = 250L
        private const val SNAPSHOT_INTERVAL = 25
        private val RETRY_BACKOFF_SECONDS = intArrayOf(2, 3, 5, 5, 10)

        private fun median(values: List<Float>): Float {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
        }
    }
}
