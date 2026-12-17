package com.autoscan.app.ui

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.ViewGroup
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.autoscan.app.camera.Lens
import com.autoscan.app.camera.torchAfterCameraChange
import com.autoscan.app.capture.AutoCaptureAnalyzer
import com.autoscan.app.capture.TriggerAction
import com.autoscan.app.enhance.EnhancementMode
import com.autoscan.app.imaging.PointF
import com.autoscan.app.imaging.Quad
import com.autoscan.app.pdf.PdfExporter
import com.autoscan.app.scan.CaptureProcessor
import com.autoscan.app.scan.ScanOutcome
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live camera preview with a manual shutter and automatic scanning.
 *
 * One stable item is captured once. The app then waits until the item leaves or
 * is replaced before it looks for the next one.
 */
@Composable
fun CameraScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val processor = remember { CaptureProcessor(context.applicationContext) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val busyFlag = remember { AtomicBoolean(false) }
    val view = LocalView.current
    val audioManager = remember { context.getSystemService(AudioManager::class.java) }
    val tone = remember {
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55) }.getOrNull()
    }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            tone?.release()
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val cameraProviderFuture = remember { ProcessCameraProvider.getInstance(context) }

    var lens by rememberSaveable { mutableStateOf(Lens.BACK) }
    var torchOn by rememberSaveable { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var busy by remember { mutableStateOf(false) }
    var scans by remember { mutableStateOf<List<SavedScan>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var autoEnabled by rememberSaveable { mutableStateOf(true) }
    var overlay by remember { mutableStateOf<ScanOverlay?>(null) }
    var mode by rememberSaveable { mutableStateOf(EnhancementMode.COLOR) }

    val capturePhoto: () -> Unit = capture@{
        if (camera == null || !busyFlag.compareAndSet(false, true)) return@capture
        // Freeze the choice for this shot: changing the mode mid-save must not
        // change the file that is already being written.
        val captureMode = mode
        busy = true
        statusMessage = null
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (audioManager?.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
        }
        val file = File(context.cacheDir, "scan_${System.currentTimeMillis()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(file).build()
        val started = runCatching {
            imageCapture.takePicture(
                outputOptions,
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(
                        outputFileResults: ImageCapture.OutputFileResults
                    ) {
                        if (!scope.isActive) {
                            file.delete()
                            busyFlag.set(false)
                            busy = false
                            return
                        }
                        scope.launch {
                            val outcome = try {
                                processor.process(file, captureMode)
                            } finally {
                                file.delete()
                            }
                            when (outcome) {
                                is ScanOutcome.Success -> {
                                    scans = (listOf(
                                        SavedScan(outcome.uri, outcome.thumbnail)
                                    ) + scans).take(MAX_SESSION_SCANS)
                                    statusMessage =
                                        if (outcome.cropped) "Saved" else "Saved without crop"
                                }
                                is ScanOutcome.Failure -> statusMessage = outcome.message
                            }
                            busyFlag.set(false)
                            busy = false
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        file.delete()
                        busyFlag.set(false)
                        busy = false
                        statusMessage = "Capture failed. Try again."
                    }
                }
            )
        }.isSuccess

        if (!started) {
            file.delete()
            busyFlag.set(false)
            busy = false
            statusMessage = "Capture failed. Try again."
        }
    }

    val currentCapture = rememberUpdatedState(capturePhoto)
    val autoEnabledState = rememberUpdatedState(autoEnabled)
    val analyzer = remember {
        AutoCaptureAnalyzer { result ->
            mainHandler.post {
                overlay = if (!autoEnabledState.value) {
                    null
                } else {
                    result.detection?.let {
                        ScanOverlay(
                            quad = it.quad,
                            frameWidth = result.frameWidth,
                            frameHeight = result.frameHeight,
                            stableFraction = result.stableFraction
                        )
                    }
                }
                if (result.action is TriggerAction.Capture && autoEnabledState.value) {
                    currentCapture.value.invoke()
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, analyzer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                analyzer.reset()
                overlay = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            analyzer.close()
            analysisExecutor.shutdown()
        }
    }

    DisposableEffect(lens, lifecycleOwner) {
        val executor = ContextCompat.getMainExecutor(context)
        var released = false
        var boundCamera: Camera? = null
        var boundAnalysis: ImageAnalysis? = null
        analyzer.reset()
        overlay = null

        val listener = Runnable {
            if (released) return@Runnable
            try {
                val provider = cameraProviderFuture.get()
                val selector = CameraSelector.Builder()
                    .requireLensFacing(
                        if (lens == Lens.FRONT) CameraSelector.LENS_FACING_FRONT
                        else CameraSelector.LENS_FACING_BACK
                    )
                    .build()
                val preview = Preview.Builder()
                    .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                    .build()
                    .also { it.setAnalyzer(analysisExecutor, analyzer) }

                provider.unbindAll()
                val bound = provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageCapture,
                    analysis
                )
                boundCamera = bound
                boundAnalysis = analysis
                camera = bound
                hasFlash = bound.cameraInfo.hasFlashUnit()
                val restoreTorch = torchAfterCameraChange(torchOn, hasFlash)
                bound.cameraInfo.torchState.observe(lifecycleOwner) { state ->
                    torchOn = state == TorchState.ON
                }
                bound.cameraControl.enableTorch(restoreTorch)

                // The view is attached by now, so its display rotation is valid.
                previewView.post {
                    imageCapture.targetRotation =
                        previewView.display?.rotation ?: Surface.ROTATION_0
                }
                errorMessage = null
            } catch (t: Throwable) {
                errorMessage = t.message ?: "Could not start the camera."
            }
        }
        cameraProviderFuture.addListener(listener, executor)
        onDispose {
            released = true
            camera = null
            boundAnalysis?.clearAnalyzer()
            boundCamera?.cameraInfo?.torchState?.removeObservers(lifecycleOwner)
            if (cameraProviderFuture.isDone) {
                runCatching { cameraProviderFuture.get().unbindAll() }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        ScanOverlayCanvas(overlay)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "AutoScan",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = when {
                        errorMessage != null -> errorMessage!!
                        busy -> "Saving..."
                        !autoEnabled -> "Auto is off. Use the shutter."
                        overlay != null && overlay!!.stableFraction > 0.15f -> "Hold still..."
                        overlay != null -> "Item found. Hold still."
                        else -> "Point at one document or photo"
                    },
                    color = if (errorMessage != null) Color(0xFFFF8A80) else Color(0xFFBDBDBD),
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xB3000000))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = statusMessage ?: if (autoEnabled) {
                        "Auto scan is on. ${scans.size} saved."
                    } else {
                        "Hold the item inside the frame. ${scans.size} saved."
                    },
                    color = if (statusMessage == null) Color(0xFFBDBDBD) else Color.White,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ThumbnailSlot(
                        bitmap = scans.firstOrNull()?.thumbnail,
                        onClick = {
                            scans.firstOrNull()?.let { scan -> openImage(context, scan.uri) }
                        }
                    )
                    ShutterButton(
                        busy = busy,
                        enabled = camera != null,
                        onClick = {
                            analyzer.notifyManualCapture()
                            capturePhoto()
                        }
                    )
                    PdfButton(
                        enabled = scans.isNotEmpty() && !exporting,
                        exporting = exporting,
                        onClick = {
                            if (scans.isNotEmpty() && !exporting) {
                                exporting = true
                                statusMessage = null
                                scope.launch {
                                    // Session order is newest first; a PDF reads oldest first.
                                    val pdf = PdfExporter.export(
                                        context,
                                        scans.asReversed().map { it.uri }
                                    )
                                    exporting = false
                                    if (pdf == null) {
                                        statusMessage = "Could not make the PDF."
                                    } else {
                                        statusMessage = "PDF saved"
                                        runCatching { sharePdf(context, pdf) }
                                    }
                                }
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EnhancementMode.entries.forEach { candidate ->
                        OutlinedButton(
                            onClick = { mode = candidate },
                            contentPadding = ButtonDefaults.ContentPadding,
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (mode == candidate) {
                                    Color.White.copy(alpha = 0.16f)
                                } else {
                                    Color.Transparent
                                }
                            )
                        ) {
                            Text(
                                when (candidate) {
                                    EnhancementMode.COLOR -> "Color"
                                    EnhancementMode.GRAYSCALE -> "Gray"
                                    EnhancementMode.BLACK_WHITE -> "B&W"
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            autoEnabled = !autoEnabled
                            analyzer.reset()
                            overlay = null
                            statusMessage = null
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (autoEnabled) {
                                Color.White.copy(alpha = 0.16f)
                            } else {
                                Color.Transparent
                            }
                        )
                    ) {
                        Text("Auto")
                    }
                    OutlinedButton(onClick = { lens = lens.toggled() }) {
                        Text("Flip")
                    }
                    if (hasFlash) {
                        OutlinedButton(
                            onClick = {
                                val next = !torchOn
                                torchOn = next
                                camera?.cameraControl?.enableTorch(next)
                            }
                        ) {
                            Text("Torch")
                        }
                    }
                }
            }
        }
    }
}

private data class ScanOverlay(
    val quad: Quad,
    val frameWidth: Int,
    val frameHeight: Int,
    val stableFraction: Float
)

@Composable
private fun ScanOverlayCanvas(overlay: ScanOverlay?) {
    if (overlay == null) return
    Canvas(modifier = Modifier.fillMaxSize()) {
        val frameAspect = overlay.frameWidth.toFloat() / overlay.frameHeight
        val viewAspect = size.width / size.height
        val contentWidth: Float
        val contentHeight: Float
        if (frameAspect > viewAspect) {
            contentWidth = size.width
            contentHeight = contentWidth / frameAspect
        } else {
            contentHeight = size.height
            contentWidth = contentHeight * frameAspect
        }
        val left = (size.width - contentWidth) / 2f
        val top = (size.height - contentHeight) / 2f

        fun map(point: PointF) = Offset(
            left + point.x / overlay.frameWidth * contentWidth,
            top + point.y / overlay.frameHeight * contentHeight
        )

        val color = if (overlay.stableFraction > 0.15f) {
            Color(0xFF66BB6A)
        } else {
            Color.White.copy(alpha = 0.85f)
        }
        val corners = listOf(
            overlay.quad.topLeft,
            overlay.quad.topRight,
            overlay.quad.bottomRight,
            overlay.quad.bottomLeft
        ).map(::map)
        val path = Path().apply {
            moveTo(corners[0].x, corners[0].y)
            for (i in 1 until corners.size) lineTo(corners[i].x, corners[i].y)
            close()
        }
        drawPath(path, color = color, style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round))
        for (corner in corners) {
            drawCircle(color = color, radius = 5.dp.toPx(), center = corner)
        }
    }
}

private data class SavedScan(val uri: Uri, val thumbnail: Bitmap)

private const val MAX_SESSION_SCANS = 50

private fun openImage(context: android.content.Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("scan", uri) }
    runCatching { context.startActivity(intent) }
}

private fun sharePdf(context: android.content.Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("pdf", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Share PDF"))
}

@Composable
private fun ThumbnailSlot(bitmap: Bitmap?, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(enabled = bitmap != null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Last saved scan",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun PdfButton(enabled: Boolean, exporting: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        if (exporting) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Color.White,
                strokeWidth = 2.dp
            )
        } else {
            OutlinedButton(
                onClick = onClick,
                enabled = enabled,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)
            ) {
                Text("PDF")
            }
        }
    }
}

@Composable
private fun ShutterButton(
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(84.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.12f))
            .border(3.dp, Color.White, CircleShape)
            .clickable(enabled = enabled && !busy, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(36.dp),
                color = Color.White,
                strokeWidth = 3.dp
            )
        } else {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(if (enabled) Color.White else Color.Gray)
            )
        }
    }
}
