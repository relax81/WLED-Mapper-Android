package com.wledmapper.app.ui.screens

import android.graphics.Bitmap
import android.util.Size
import android.view.ViewGroup
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wledmapper.app.camera.LedDetectorAnalyzer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * CameraX-Preview mit gekoppelter [ImageAnalysis].
 *
 * Preview und Analyse werden als [UseCaseGroup] mit dem [ViewPort] des PreviewView gebunden.
 * Dadurch ist `ImageProxy.cropRect` der Analyse identisch mit dem sichtbaren Bildausschnitt
 * (FILL_CENTER schneidet auf schmalen Displays oben/unten ab). Overlay und
 * Touch-Koordinaten können deshalb 1:1 über die View-Größe normalisiert werden.
 *
 * Lifecycle: Die Kamera wird an den LifecycleOwner gebunden und beim Verlassen des Composables
 * (DisposableEffect.onDispose) wieder vollständig gelöst.
 */
@Composable
fun CameraPreview(
    analyzer: LedDetectorAnalyzer,
    onCameraBound: (Camera?) -> Unit,
    modifier: Modifier = Modifier,
    onImageSource: (((() -> Bitmap?)?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val currentOnCameraBound = rememberUpdatedState(onCameraBound)

    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    AndroidView(factory = { previewView }, modifier = modifier)

    if (onImageSource != null) {
        DisposableEffect(previewView) {
            // The bitmap contains exactly the visible area, like the LED coordinates.
            onImageSource { previewView.bitmap }
            onDispose { onImageSource(null) }
        }
    }

    DisposableEffect(lifecycleOwner, analyzer) {
        var provider: ProcessCameraProvider? = null
        var analysis: ImageAnalysis? = null

        val job = scope.launch {
            try {
                val cameraProvider = awaitCameraProvider(context)
                provider = cameraProvider

                // Warten, bis der PreviewView gelayoutet ist und einen ViewPort liefern kann.
                var viewPort: ViewPort? = previewView.viewPort
                while (viewPort == null) {
                    delay(16)
                    viewPort = previewView.viewPort
                }
                val rotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0

                val preview = Preview.Builder()
                    .setTargetRotation(rotation)
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .setTargetRotation(rotation)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                                )
                            )
                            .build()
                    )
                    .build()
                // Bildanalyse auf Dispatchers.Default (CPU-gebunden).
                imageAnalysis.setAnalyzer(Dispatchers.Default.asExecutor(), analyzer)
                analysis = imageAnalysis

                val group = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(imageAnalysis)
                    .setViewPort(viewPort)
                    .build()

                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    group,
                )
                currentOnCameraBound.value(camera)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentOnCameraBound.value(null)
            }
        }

        onDispose {
            job.cancel()
            analysis?.clearAnalyzer()
            provider?.unbindAll()
            currentOnCameraBound.value(null)
        }
    }
}

/** Wartet auf den [ProcessCameraProvider], ohne den Main-Thread zu blockieren. */
private suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    continuation.resume(future.get())
                } catch (e: Exception) {
                    continuation.resumeWithException(e.cause ?: e)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        continuation.invokeOnCancellation { future.cancel(false) }
    }
