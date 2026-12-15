package com.wledmapper.app.ui.screens

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Gradient
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wledmapper.app.domain.mapping.LedMapConverter
import com.wledmapper.app.domain.mapping.LedMapResult
import com.wledmapper.app.domain.mapping.TestGradient
import com.wledmapper.app.ui.AppTab
import com.wledmapper.app.ui.MainViewModel
import com.wledmapper.app.ui.MapTestPattern
import com.wledmapper.app.ui.MapTestTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

private const val PAGE_GRID = 0
private const val PAGE_TEST = 1
private const val PAGE_EXPORT = 2

/**
 * Raster-Vorschau fest oben, darunter drei kurze Seiten: Rastergröße, Map-Test und Export.
 */
@Composable
fun GridScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    val result by viewModel.mapResult.collectAsStateWithLifecycle()
    val scan by viewModel.scan.collectAsStateWithLifecycle()
    val mapTest by viewModel.mapTest.collectAsStateWithLifecycle()
    var selectedCell by remember { mutableStateOf<Int?>(null) }
    var page by rememberSaveable { mutableIntStateOf(PAGE_GRID) }

    DisposableEffect(Unit) {
        onDispose { viewModel.onGridScreenHidden() }
    }

    val current = result
    if (current == null) {
        EmptyGridHint(
            onGoToScan = { viewModel.selectTab(AppTab.SCAN) },
            modifier = modifier,
        )
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        // --------------------------------------------------------- Raster-Vorschau (fest)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1.1f)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatsRow(current, scan.total)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                GridCanvas(
                    result = current,
                    selectedCell = selectedCell,
                    highlightRow = mapTest.highlightRow,
                    highlightCol = mapTest.highlightCol,
                    onCellTap = { cell -> selectedCell = if (selectedCell == cell) null else cell },
                    modifier = Modifier
                        .aspectRatio(
                            current.width.toFloat() / current.height.toFloat(),
                            matchHeightConstraintsFirst = true,
                        )
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0B0D10)),
                )
            }
            val info = selectedCell?.let { cell ->
                val led = current.map.getOrNull(cell) ?: -1
                val col = cell % current.width
                val row = cell / current.width
                if (led >= 0) "Zelle ($col, $row) → LED $led" else "Zelle ($col, $row) ist leer (-1)"
            } ?: "${current.width} x ${current.height} · Farbe: unten rot → oben violett · Zelle antippen für Details"
            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            listOf("Raster", "Testen", "Export").forEachIndexed { index, label ->
                SegmentedButton(
                    selected = page == index,
                    onClick = { page = index },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = 3),
                ) { Text(label) }
            }
        }

        // --------------------------------------------------------- Seiteninhalt (scrollt)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (page) {
                PAGE_GRID -> GridSizePage(viewModel)
                PAGE_TEST -> MapTestPage(viewModel)
                else -> ExportPage(viewModel)
            }
        }
    }
}

@Composable
private fun GridSizePage(viewModel: MainViewModel) {
    val grid by viewModel.grid.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val scan by viewModel.scan.collectAsStateWithLifecycle()
    val suggestion by viewModel.gridSuggestion.collectAsStateWithLifecycle()
    val result by viewModel.mapResult.collectAsStateWithLifecycle()

    suggestion?.let { (w, h) ->
        val isApplied = grid.width == w && grid.height == h
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (isApplied) "Empfohlene Größe $w x $h ist aktiv" else "Empfohlen: $w x $h (aus dem LED-Abstand)",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (!isApplied) {
                FilledTonalButton(onClick = viewModel::applySuggestedGridSize) {
                    Icon(Icons.Filled.AutoFixHigh, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Übernehmen")
                }
            }
        }
    }
    DimensionStepper(label = "Width", value = grid.width, onChange = viewModel::setGridWidth)
    DimensionStepper(label = "Height", value = grid.height, onChange = viewModel::setGridHeight)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FlipButton("X spiegeln", Icons.Filled.SwapHoriz, grid.flipX, { viewModel.setFlipX(!grid.flipX) }, Modifier.weight(1f))
        FlipButton("Y spiegeln", Icons.Filled.SwapVert, grid.flipY, { viewModel.setFlipY(!grid.flipY) }, Modifier.weight(1f))
    }
    if (grid.width * grid.height < scan.detectedCount) {
        WarningText("Das Raster hat weniger Zellen (${grid.width * grid.height}) als erfasste LEDs (${scan.detectedCount}).")
    }
    if (grid.width * grid.height > setup.maxMapCells) {
        WarningText(
            "${grid.width * grid.height} Zellen sind für WLED 0.15 zu viel (max. ca. ${setup.maxMapCells}) – " +
                "ein Teil der LEDs kann nach dem Upload dunkel bleiben."
        )
    }
    result?.takeIf { it.farMovedLeds.isNotEmpty() }?.let {
        WarningText(
            "${it.farMovedLeds.size} LEDs mussten mehr als eine Zelle neben ihre echte Position ausweichen " +
                "(bis ${"%.1f".format(it.maxDisplacement)} Zellen), weil dort zu viele LEDs auf engem Raum sitzen. " +
                "Raster vergrößern oder die Empfehlung übernehmen."
        )
    }
}

@Composable
private fun FlipButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (active) {
        Button(onClick = onClick, modifier = modifier) {
            Icon(icon, null)
            Spacer(Modifier.width(6.dp))
            Text(label)
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) {
            Icon(icon, null)
            Spacer(Modifier.width(6.dp))
            Text(label)
        }
    }
}

@Composable
private fun MapTestPage(viewModel: MainViewModel) {
    val mapTest by viewModel.mapTest.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val result by viewModel.mapResult.collectAsStateWithLifecycle()

    Text(
        "Lässt ein Lauflicht über die echten LEDs laufen. Die gleiche Zeile bzw. Spalte wird oben im " +
            "Raster weiß umrandet – stimmt beides überein, passt die Map.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        SegmentedButton(
            selected = mapTest.target == MapTestTarget.PHYSICAL,
            onClick = { viewModel.setMapTestTarget(MapTestTarget.PHYSICAL) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
        ) { Text("Vor dem Upload") }
        SegmentedButton(
            selected = mapTest.target == MapTestTarget.LEDMAP,
            onClick = { viewModel.setMapTestTarget(MapTestTarget.LEDMAP) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
        ) { Text("ledmap auf WLED") }
    }
    Text(
        if (mapTest.target == MapTestTarget.PHYSICAL) {
            "Die App rechnet die Rasterzellen selbst in LED-Nummern um. WLED wird dafür auf 1D ohne ledmap " +
                "umgestellt – danach erneut hochladen oder „ledmap auf WLED“ testen, um die 2D-Matrix wieder einzuschalten."
        } else {
            "Die App sendet Rasterzellen, WLED übersetzt sie über die hochgeladene ledmap.json. So prüfst du die Datei auf dem Controller."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (mapTest.target == MapTestTarget.LEDMAP) {
        result?.let {
            Text(
                "Beim Start stellt die App in WLED die 2D-Matrix ${it.width} x ${it.height} ein und legt " +
                    "Segment 0 über das ganze Raster.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TestPatternButton("Zeilen ↑", mapTest.pattern == MapTestPattern.ROWS, setup.connected, Modifier.weight(1f)) {
            viewModel.startMapTest(MapTestPattern.ROWS)
        }
        TestPatternButton("Spalten →", mapTest.pattern == MapTestPattern.COLUMNS, setup.connected, Modifier.weight(1f)) {
            viewModel.startMapTest(MapTestPattern.COLUMNS)
        }
        TestPatternButton("Verlauf", mapTest.pattern == MapTestPattern.GRADIENT, setup.connected, Modifier.weight(1f)) {
            viewModel.startMapTest(MapTestPattern.GRADIENT)
        }
    }
    LabeledSlider(
        label = "Tempo",
        valueText = "${mapTest.stepMs} ms pro Schritt",
        value = mapTest.stepMs.toFloat(),
        range = 100f..1500f,
        steps = 0,
        onChange = { viewModel.setMapTestSpeed((it / 50f).roundToInt() * 50) },
    )
    Button(
        onClick = viewModel::stopMapTest,
        enabled = mapTest.running,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Stop, null)
        Spacer(Modifier.width(6.dp))
        Text("Test stoppen & LEDs aus")
    }
}

@Composable
private fun TestPatternButton(
    label: String,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (active) {
        Button(onClick = onClick, enabled = enabled, modifier = modifier) { Text(label) }
    } else {
        FilledTonalButton(onClick = onClick, enabled = enabled, modifier = modifier) { Text(label) }
    }
}

@Composable
private fun ExportPage(viewModel: MainViewModel) {
    val grid by viewModel.grid.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val uploading by viewModel.uploading.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) viewModel.saveToUri(context.contentResolver, uri)
    }

    Button(
        onClick = viewModel::uploadToWled,
        enabled = !uploading && setup.host.isNotBlank(),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        if (uploading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp))
            Text("Lade hoch …")
        } else {
            Icon(Icons.Filled.CloudUpload, null)
            Spacer(Modifier.width(8.dp))
            Text("Direkt auf WLED hochladen")
        }
    }
    SwitchRow(
        title = "Nach dem Upload neu starten",
        subtitle = "Damit WLED die neue ledmap.json lädt",
        checked = grid.rebootAfterUpload,
        onChange = viewModel::setRebootAfterUpload,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            onClick = {
                val json = viewModel.currentJson() ?: return@FilledTonalButton
                scope.launch { shareJson(context, json) }
            },
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.Share, null)
            Spacer(Modifier.width(6.dp))
            Text("JSON teilen")
        }
        FilledTonalButton(
            onClick = { saveLauncher.launch("ledmap.json") },
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.Save, null)
            Spacer(Modifier.width(6.dp))
            Text("Speichern")
        }
    }
    Text(
        "Nach dem Upload unter „Testen“ → „ledmap auf WLED“ prüfen, ob die Datei auf dem Controller stimmt.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StatsRow(result: LedMapResult, total: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        Stat("Platziert", "${result.placedCount}/$total")
        Stat("Verschoben", result.movedLeds.size.toString())
        if (result.farMovedLeds.isNotEmpty()) Stat("Weit verschoben", result.farMovedLeds.size.toString())
        Stat("Ohne Pos.", result.unmappedLeds.size.toString())
        if (result.droppedLeds.isNotEmpty()) Stat("Kein Platz", result.droppedLeds.size.toString())
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Zeichnet das Raster: belegte Zellen mit Zeilen-Gradient (unten → oben) und LED-Index.
 * Beim Map-Test wird die aktuell leuchtende Zeile/Spalte weiß umrandet.
 */
@Composable
private fun GridCanvas(
    result: LedMapResult,
    selectedCell: Int?,
    highlightRow: Int?,
    highlightCol: Int?,
    onCellTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val rowColors = remember(result.height) {
        List(result.height) { row -> Color(0xFF000000.toInt() or TestGradient.colorForRow(row, result.height)) }
    }
    Canvas(
        modifier = modifier.pointerInput(result.width, result.height) {
            detectTapGestures { offset ->
                val col = (offset.x / size.width * result.width).toInt().coerceIn(0, result.width - 1)
                val row = (offset.y / size.height * result.height).toInt().coerceIn(0, result.height - 1)
                onCellTap(row * result.width + col)
            }
        },
    ) {
        val cellW = size.width / result.width
        val cellH = size.height / result.height
        val gap = min(cellW, cellH) * 0.08f
        val corner = CornerRadius(min(cellW, cellH) * 0.18f)
        val showLabels = min(cellW, cellH) >= 16.dp.toPx()
        val fontSize = (min(cellW, cellH) * 0.38f / density).coerceIn(6f, 14f).sp
        val labelStyle = TextStyle(color = Color.Black, fontSize = fontSize, fontWeight = FontWeight.Bold)
        val testing = highlightRow != null || highlightCol != null

        for (row in 0 until result.height) {
            for (col in 0 until result.width) {
                val cell = row * result.width + col
                val led = result.map[cell]
                val topLeft = Offset(col * cellW + gap / 2, row * cellH + gap / 2)
                val cellSize = Size(cellW - gap, cellH - gap)
                val inTest = row == highlightRow || col == highlightCol
                val baseColor = if (led >= 0) rowColors[row] else Color(0xFF1C2127)
                val color = if (testing && !inTest && led >= 0) baseColor.copy(alpha = 0.25f) else baseColor
                drawRoundRect(color = color, topLeft = topLeft, size = cellSize, cornerRadius = corner)
                if (led >= 0 && showLabels) {
                    val layout = textMeasurer.measure(led.toString(), labelStyle)
                    drawText(
                        textLayoutResult = layout,
                        topLeft = Offset(
                            topLeft.x + (cellSize.width - layout.size.width) / 2f,
                            topLeft.y + (cellSize.height - layout.size.height) / 2f,
                        ),
                    )
                }
                if (cell == selectedCell) {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = topLeft,
                        size = cellSize,
                        cornerRadius = corner,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
        // Rahmen um die getestete Zeile/Spalte
        if (highlightRow != null) {
            drawRect(
                color = Color.White,
                topLeft = Offset(0f, highlightRow * cellH),
                size = Size(size.width, cellH),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
        if (highlightCol != null) {
            drawRect(
                color = Color.White,
                topLeft = Offset(highlightCol * cellW, 0f),
                size = Size(cellW, size.height),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    }
}


@Composable
private fun DimensionStepper(label: String, value: Int, onChange: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            FilledTonalIconButton(onClick = { onChange(value - 1) }, enabled = value > 1) {
                Icon(Icons.Filled.Remove, "$label verringern")
            }
            Text(
                value.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(48.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            FilledTonalIconButton(
                onClick = { onChange(value + 1) },
                enabled = value < LedMapConverter.MAX_GRID_SIZE,
            ) {
                Icon(Icons.Filled.Add, "$label erhöhen")
            }
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = 1f..LedMapConverter.MAX_GRID_SIZE.toFloat(),
        )
    }
}

@Composable
private fun EmptyGridHint(onGoToScan: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.GridOn, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("Noch keine LED-Positionen", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Führe zuerst einen Scan durch. Danach erscheint hier das 2D-Raster.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onGoToScan) { Text("Zum Scan") }
    }
}

/** Schreibt die JSON in den Cache und öffnet das Android Share Sheet (FileProvider-URI). */
private suspend fun shareJson(context: Context, json: String) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "export").apply { mkdirs() }
        File(dir, "ledmap.json").apply { writeText(json) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "ledmap.json")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "ledmap.json teilen"))
}
