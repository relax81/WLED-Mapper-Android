package com.wledmapper.app.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wledmapper.app.R
import com.wledmapper.app.text.asString
import com.wledmapper.app.ui.AppTab
import com.wledmapper.app.ui.MainViewModel
import com.wledmapper.app.ui.ScanPhase
import com.wledmapper.app.ui.ScanState

@Composable
fun ScanScreen(
    viewModel: MainViewModel,
    cameraGranted: Boolean,
    onRequestCamera: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scan by viewModel.scan.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val detection by viewModel.detection.collectAsStateWithLifecycle()
    val frame by viewModel.frame.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        onDispose { viewModel.onScanScreenHidden() }
    }

    val waitingForTap = scan.phase == ScanPhase.WAITING_MANUAL

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (cameraGranted) {
            CameraPreview(
                analyzer = viewModel.analyzer,
                onCameraBound = viewModel::onCameraBound,
                onImageSource = viewModel::onPreviewImageSource,
                modifier = Modifier.fillMaxSize(),
            )
            DetectionOverlay(
                frame = frame,
                showMask = detection.showMask,
                points = scan.points,
                highlightIndex = if (scan.active) scan.currentIndex else null,
                onTap = if (waitingForTap) viewModel::placeManual else null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            CameraPermissionHint(onRequestCamera, Modifier.align(Alignment.Center))
        }

        // ----------------------------------------------------------- Kopfzeile: Fortschritt
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProgressHeader(scan = scan, ledCount = setup.ledCount, showMask = detection.showMask) {
                viewModel.setShowMask(!detection.showMask)
            }
            if (scan.phase == ScanPhase.CONNECTION_LOST) {
                ConnectionBanner(scan = scan, onRetry = viewModel::retryConnectionNow)
            }
            if (waitingForTap) {
                ManualPlacementBanner(
                    index = scan.currentIndex,
                    onSkip = viewModel::skipCurrentLed,
                    onRetry = viewModel::retryCurrentLed,
                )
            }
            if (scan.phase == ScanPhase.FINISHED && cameraGranted) {
                FilledTonalButton(onClick = viewModel::retakePhoto) {
                    Icon(Icons.Filled.PhotoCamera, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.scan_retake_photo))
                }
            }
            scan.info?.takeIf { !waitingForTap }?.let { InfoChip(it.asString()) }
        }

        // ----------------------------------------------------------- Steuerung
        ScanControls(
            scan = scan,
            canStart = setup.connected && cameraGranted,
            onStart = { viewModel.startScan(resume = false) },
            onResumeSaved = { viewModel.startScan(resume = true) },
            onPause = viewModel::pauseScan,
            onResume = viewModel::resumeScan,
            onStop = viewModel::stopScan,
            onGoToGrid = { viewModel.selectTab(AppTab.GRID) },
            onGoToSetup = { viewModel.selectTab(AppTab.SETUP) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(12.dp),
        )
    }
}

@Composable
private fun ProgressHeader(scan: ScanState, ledCount: Int, showMask: Boolean, onToggleMask: () -> Unit) {
    val total = if (scan.total > 0) scan.total else ledCount
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.scan_progress, scan.currentIndex.coerceAtMost(total), total),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.scan_status, stringResource(phaseLabel(scan.phase)), scan.detectedCount),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = onToggleMask) {
                    Text(stringResource(if (showMask) R.string.scan_mask_off else R.string.scan_mask_on), color = Color.White)
                }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (total > 0) scan.currentIndex.toFloat() / total else 0f },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ConnectionBanner(scan: ScanState, onRetry: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.WifiOff, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.scan_connection_lost),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    scan.connectionError?.let {
                        stringResource(R.string.scan_retry_info_error, scan.currentIndex, scan.retryInSeconds, it.asString())
                    } ?: stringResource(R.string.scan_retry_info, scan.currentIndex, scan.retryInSeconds),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            IconButton(onClick = onRetry) {
                Icon(Icons.Filled.Refresh, stringResource(R.string.scan_retry_now), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun ManualPlacementBanner(index: Int, onSkip: () -> Unit, onRetry: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.TouchApp, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.scan_manual_hint, index),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onRetry) { Text(stringResource(R.string.scan_measure_again)) }
                TextButton(onClick = onSkip) {
                    Icon(Icons.Filled.SkipNext, null)
                    Text(stringResource(R.string.scan_skip))
                }
            }
        }
    }
}

@Composable
private fun InfoChip(text: String) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun ScanControls(
    scan: ScanState,
    canStart: Boolean,
    onStart: () -> Unit,
    onResumeSaved: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onGoToGrid: () -> Unit,
    onGoToSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (scan.phase) {
                ScanPhase.IDLE, ScanPhase.FINISHED -> {
                    if (!canStart) {
                        OutlinedButton(onClick = onGoToSetup) { Text(stringResource(R.string.scan_go_to_setup), color = Color.White) }
                    } else {
                        Button(onClick = onStart) {
                            Icon(Icons.Filled.PlayArrow, null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(if (scan.phase == ScanPhase.FINISHED) R.string.scan_again else R.string.scan_start))
                        }
                        if (scan.resumable) {
                            FilledTonalButton(onClick = onResumeSaved) {
                                Text(stringResource(R.string.scan_from_led, scan.currentIndex))
                            }
                        }
                    }
                    if (scan.detectedCount > 0) {
                        FilledTonalButton(onClick = onGoToGrid) {
                            Icon(Icons.Filled.GridOn, null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.scan_grid))
                        }
                    }
                }

                ScanPhase.PREPARING -> {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.scan_preparing_wled), color = Color.White)
                    StopButton(onStop)
                }

                ScanPhase.RUNNING, ScanPhase.WAITING_MANUAL, ScanPhase.CONNECTION_LOST -> {
                    FilledTonalButton(onClick = onPause) {
                        Icon(Icons.Filled.Pause, null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.scan_pause))
                    }
                    StopButton(onStop)
                }

                ScanPhase.PAUSED -> {
                    Button(onClick = onResume) {
                        Icon(Icons.Filled.PlayArrow, null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.scan_resume))
                    }
                    StopButton(onStop)
                }
            }
        }
    }
}

@Composable
private fun StopButton(onStop: () -> Unit) {
    Button(
        onClick = onStop,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
    ) {
        Icon(Icons.Filled.Stop, null)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.scan_stop))
    }
}

@StringRes
private fun phaseLabel(phase: ScanPhase): Int = when (phase) {
    ScanPhase.IDLE -> R.string.phase_idle
    ScanPhase.PREPARING -> R.string.phase_preparing
    ScanPhase.RUNNING -> R.string.phase_running
    ScanPhase.PAUSED -> R.string.phase_paused
    ScanPhase.WAITING_MANUAL -> R.string.phase_waiting_manual
    ScanPhase.CONNECTION_LOST -> R.string.phase_connection_lost
    ScanPhase.FINISHED -> R.string.phase_finished
}
