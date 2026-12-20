package com.wledmapper.app.ui.screens

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.LocalCafe
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wledmapper.app.R
import com.wledmapper.app.text.AppLanguage
import com.wledmapper.app.text.asString
import com.wledmapper.app.ui.AppTab
import com.wledmapper.app.ui.MainViewModel
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val PAGE_CONNECTION = 0
private const val PAGE_CAMERA = 1

private const val KOFI_URL = "https://ko-fi.com/leif3d"
private val KofiColor = Color(0xFFFF5E5B)

/**
 * Setup in zwei kurzen Seiten statt einer langen Scroll-Liste:
 * "Verbindung" (Controller wählen) und "Kamera" (Vorschau fest oben, Einstellungen darunter).
 */
@Composable
fun SetupScreen(
    viewModel: MainViewModel,
    cameraGranted: Boolean,
    onRequestCamera: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    var page by rememberSaveable {
        mutableIntStateOf(if (setup.connected) PAGE_CAMERA else PAGE_CONNECTION)
    }

    DisposableEffect(Unit) {
        viewModel.startDiscovery()
        onDispose {
            viewModel.stopDiscovery()
            viewModel.persistSettings()
        }
    }
    // Nach erfolgreichem Verbinden zur Kamera-Einrichtung wechseln – nicht bei Warnungen und nicht,
    // wenn nur die LED-Anzahl von Hand geändert wird.
    LaunchedEffect(Unit) {
        viewModel.connectedEvents.collect { page = PAGE_CAMERA }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
            ) {
                SegmentedButton(
                    selected = page == PAGE_CONNECTION,
                    onClick = { page = PAGE_CONNECTION },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text(stringResource(if (setup.connected) R.string.setup_page_connection_done else R.string.setup_page_connection)) }
                SegmentedButton(
                    selected = page == PAGE_CAMERA,
                    onClick = { page = PAGE_CAMERA },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text(stringResource(R.string.setup_page_camera)) }
            }
            LanguageMenu()
        }

        when (page) {
            PAGE_CONNECTION -> ConnectionPage(viewModel, onNext = { page = PAGE_CAMERA })
            else -> CameraPage(viewModel, cameraGranted, onRequestCamera)
        }
    }
}

@Composable
private fun ConnectionPage(viewModel: MainViewModel, onNext: () -> Unit) {
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(title = stringResource(R.string.setup_controller), icon = { Icon(Icons.Filled.Router, null) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(if (setup.discovering) R.string.setup_searching else R.string.setup_devices_found),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                if (setup.discovering) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(onClick = viewModel::startDiscovery) {
                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.setup_search_again))
                    }
                }
            }
            if (setup.discovered.isEmpty()) {
                Text(
                    text = setup.discoveryError?.asString()
                        ?: stringResource(if (setup.discovering) R.string.setup_no_devices_yet else R.string.setup_no_devices),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            setup.discovered.forEach { device ->
                val selected = device.address == setup.host
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                        )
                        .clickable { viewModel.selectDevice(device) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Lightbulb, null, tint = MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(device.name, fontWeight = FontWeight.SemiBold)
                        Text(device.address, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 4.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = setup.host,
                    onValueChange = viewModel::onHostChanged,
                    label = { Text(stringResource(R.string.setup_ip_address)) },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { viewModel.loadDeviceInfo() }),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = viewModel::loadDeviceInfo, enabled = !setup.infoLoading) {
                    if (setup.infoLoading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.setup_connect))
                    }
                }
            }

            setup.infoError?.let {
                Text(it.asString(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (setup.deviceName != null && setup.infoError == null) {
                Text(
                    text = stringResource(R.string.device_summary, setup.deviceName.orEmpty(), setup.firmware.orEmpty(), setup.ledCount),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            LedCountField(ledCount = setup.ledCount, onChange = viewModel::overrideLedCount)
        }

        Button(
            onClick = onNext,
            enabled = setup.connected,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text(stringResource(R.string.setup_next_camera))
        }
        OutlinedButton(
            onClick = viewModel::turnAllOff,
            enabled = setup.host.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.setup_all_off))
        }
        KofiButton(modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

/** Voluntary support link in the colors of Ko-fi. */
@Composable
private fun KofiButton(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    Button(
        // Throws if no app can open web links.
        onClick = { runCatching { uriHandler.openUri(KOFI_URL) } },
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = KofiColor, contentColor = Color.White),
    ) {
        Icon(Icons.Filled.LocalCafe, null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.setup_support_kofi), fontWeight = FontWeight.Bold)
    }
}

/** Button with the languages of the app, each listed under its own name. */
@Composable
private fun LanguageMenu() {
    val activity = LocalActivity.current ?: return
    val current = remember(activity) { AppLanguage.load(activity) }
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.Translate, stringResource(R.string.setup_language))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            AppLanguage.entries.forEach { language ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                when (language) {
                                    AppLanguage.SYSTEM -> R.string.language_system
                                    AppLanguage.GERMAN -> R.string.language_german
                                    AppLanguage.ENGLISH -> R.string.language_english
                                }
                            )
                        )
                    },
                    leadingIcon = { RadioButton(selected = language == current, onClick = null) },
                    onClick = {
                        open = false
                        if (language != current) {
                            language.save(activity)
                            // The ViewModels survive this, so connection and scan are kept.
                            activity.recreate()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun CameraPage(
    viewModel: MainViewModel,
    cameraGranted: Boolean,
    onRequestCamera: () -> Unit,
) {
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val detection by viewModel.detection.collectAsStateWithLifecycle()
    val frame by viewModel.frame.collectAsStateWithLifecycle()
    val calibrating by viewModel.calibrating.collectAsStateWithLifecycle()
    val exposure by viewModel.exposureRange.collectAsStateWithLifecycle()
    val manualRange by viewModel.manualRange.collectAsStateWithLifecycle()
    var advancedOpen by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // ------------------------------------------------ Vorschau: fest oben, scrollt nicht mit
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
        ) {
            if (cameraGranted) {
                CameraPreview(
                    analyzer = viewModel.analyzer,
                    onCameraBound = viewModel::onCameraBound,
                    modifier = Modifier.fillMaxSize(),
                )
                DetectionOverlay(
                    frame = frame,
                    showMask = detection.showMask,
                    modifier = Modifier.fillMaxSize(),
                )
                if (detection.showMask) {
                    OverlayLabel(
                        text = stringResource(R.string.camera_mask_hint),
                        modifier = Modifier.align(Alignment.TopStart),
                    )
                }
                OverlayLabel(
                    text = frame?.let {
                        stringResource(R.string.camera_levels, it.robustMaxLuma, it.maxLuma, detection.threshold)
                    } ?: stringResource(R.string.camera_waiting),
                    modifier = Modifier.align(Alignment.BottomStart),
                )
            } else {
                CameraPermissionHint(onRequestCamera, Modifier.align(Alignment.Center))
            }
        }

        // ------------------------------------------------ Einstellungen: eigener Scrollbereich
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = viewModel::autoCalibrate,
                    enabled = cameraGranted && !calibrating,
                    modifier = Modifier.weight(1f),
                ) {
                    if (calibrating) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.camera_calibrating))
                    } else {
                        Icon(Icons.Filled.AutoFixHigh, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.camera_auto_calibrate))
                    }
                }
                Button(
                    onClick = { viewModel.selectTab(AppTab.SCAN) },
                    enabled = setup.connected,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.camera_go_to_scan))
                }
            }

            LabeledSlider(
                label = stringResource(R.string.camera_threshold),
                valueText = detection.threshold.toString(),
                value = detection.threshold.toFloat(),
                range = 0f..255f,
                steps = 0,
                onChange = { viewModel.setThreshold(it.roundToInt()) },
            )

            val manual = manualRange
            if (manual != null) {
                SwitchRow(
                    title = stringResource(R.string.camera_fixed_exposure),
                    subtitle = stringResource(R.string.camera_fixed_exposure_hint),
                    checked = detection.manualExposure,
                    onChange = viewModel::setManualExposure,
                )
            }
            if (manual != null && detection.manualExposure) {
                val minLog = log2(manual.minExposureUs.toFloat())
                val maxLog = log2(manual.maxExposureUs.toFloat())
                LabeledSlider(
                    label = stringResource(R.string.camera_exposure_time),
                    valueText = MainViewModel.formatExposure(detection.exposureUs),
                    value = log2(detection.exposureUs.toFloat()).coerceIn(minLog, maxLog),
                    range = minLog..maxLog,
                    steps = 0,
                    onChange = { viewModel.setExposureUs(2.0.pow(it.toDouble()).roundToLong()) },
                )
            } else {
                exposure?.takeIf { it.supported && it.maxIndex > it.minIndex }?.let { range ->
                    val ev = detection.exposureIndex * range.stepEv
                    LabeledSlider(
                        label = stringResource(R.string.camera_exposure_compensation),
                        valueText = stringResource(R.string.value_ev, ev),
                        value = detection.exposureIndex.toFloat().coerceIn(range.minIndex.toFloat(), range.maxIndex.toFloat()),
                        range = range.minIndex.toFloat()..range.maxIndex.toFloat(),
                        steps = (range.maxIndex - range.minIndex - 1).coerceAtLeast(0),
                        onChange = { viewModel.setExposureIndex(it.roundToInt()) },
                    )
                }
            }

            TextButton(onClick = { advancedOpen = !advancedOpen }) {
                Icon(if (advancedOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(if (advancedOpen) R.string.camera_less_settings else R.string.camera_more_settings))
            }
            if (advancedOpen) {
                LabeledSlider(
                    label = stringResource(R.string.camera_pre_capture_delay),
                    valueText = stringResource(R.string.value_ms, detection.preCaptureDelayMs),
                    value = detection.preCaptureDelayMs.toFloat(),
                    range = 20f..1000f,
                    steps = 0,
                    onChange = { viewModel.setPreCaptureDelay((it / 10f).roundToInt() * 10) },
                )
                LabeledSlider(
                    label = stringResource(R.string.camera_frames_per_led),
                    valueText = detection.framesPerLed.toString(),
                    value = detection.framesPerLed.toFloat(),
                    range = 1f..9f,
                    steps = 7,
                    onChange = { viewModel.setFramesPerLed(it.roundToInt()) },
                )
                SwitchRow(
                    title = stringResource(R.string.camera_auto_skip),
                    subtitle = stringResource(R.string.camera_auto_skip_hint),
                    checked = detection.autoSkipDim,
                    onChange = viewModel::setAutoSkip,
                )
                SwitchRow(
                    title = stringResource(R.string.camera_mask_preview),
                    subtitle = stringResource(R.string.camera_mask_preview_hint),
                    checked = detection.showMask,
                    onChange = viewModel::setShowMask,
                )
            }
        }
    }
}

@Composable
internal fun OverlayLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        modifier = modifier
            .padding(8.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun LedCountField(ledCount: Int, onChange: (Int) -> Unit) {
    var text by remember { mutableStateOf(if (ledCount > 0) ledCount.toString() else "") }
    LaunchedEffect(ledCount) {
        if (text.toIntOrNull() != ledCount) text = if (ledCount > 0) ledCount.toString() else ""
    }
    OutlinedTextField(
        value = text,
        onValueChange = { value ->
            text = value.filter { it.isDigit() }.take(4)
            onChange(text.toIntOrNull() ?: 0)
        },
        label = { Text(stringResource(R.string.setup_led_count)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun SectionCard(
    title: String,
    icon: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                icon()
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
internal fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun WarningText(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
        Spacer(Modifier.width(8.dp))
        Text(text, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun CameraPermissionHint(onRequestCamera: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.camera_permission_needed), color = Color.White)
        Spacer(Modifier.height(8.dp))
        Button(onClick = onRequestCamera) { Text(stringResource(R.string.camera_permission_grant)) }
    }
}
