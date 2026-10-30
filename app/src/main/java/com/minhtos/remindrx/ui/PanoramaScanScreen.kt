package com.minhtos.remindrx.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.minhtos.remindrx.domain.Gray
import com.minhtos.remindrx.domain.LabelStitcher
import com.minhtos.remindrx.domain.StitchState
import com.minhtos.remindrx.ocr.PanoramaAnalyzer
import com.minhtos.remindrx.ocr.PanoramaProgress
import com.minhtos.remindrx.ui.theme.Tokens
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.delay

/**
 * SPIKE: the patient rotates the bottle while the stitcher unrolls the label into one flat strip, shown growing.
 * Done hands the flattened panorama over; OCR happens once, after this screen. Nothing is scheduled here.
 */
@Composable
fun PanoramaScan(onDone: (Gray) -> Unit, onCancel: () -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val stitcher = remember { LabelStitcher() }
    var progress by remember { mutableStateOf(PanoramaProgress()) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var elapsed by remember { mutableStateOf(0) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val analyzer = remember {
        PanoramaAnalyzer(stitcher) { p ->
            progress = p
            p.bitmap?.let { shown = it }
        }
    }

    BackHandler(onBack = onCancel)

    LaunchedEffect(Unit) {
        try {
            val future = ProcessCameraProvider.getInstance(context)
            val provider = suspendCoroutine<ProcessCameraProvider> { cont ->
                future.addListener(
                    { try { cont.resume(future.get()) } catch (e: Exception) { cont.resumeWithException(e) } },
                    ContextCompat.getMainExecutor(context),
                )
            }
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .build()
                .also { it.setAnalyzer(executor, analyzer) }
            provider.unbindAll()
            camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (e: Exception) {
            onFailed()
        }
    }
    LaunchedEffect(progress.state) {
        while (progress.state == StitchState.COLLECTING) {
            delay(1000)
            elapsed++
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            analyzer.close()
            executor.shutdown()
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
        }
    }

    val finished = progress.state != StitchState.COLLECTING
    val canUse = shown != null && (finished || progress.canFinish)

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(Tokens.GapLarge),
            verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
        ) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))) {
                Column(modifier = Modifier.padding(Tokens.GapLarge), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                    Text("Rotate the bottle slowly, keep it at the same distance.", style = MaterialTheme.typography.titleMedium)
                    shown?.let { PanoramaStrip(it, Tokens.PanoramaPreviewHeight) }
                    Text(stateLine(progress.state), style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Accepted ${progress.accepted}", style = MaterialTheme.typography.bodyMedium)
                        Text("Rejected ${progress.rejectedGate} (blur ${progress.rejectedBlur})", style = MaterialTheme.typography.bodyMedium)
                        Text("${elapsed}s", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                OutlinedButton(
                    onClick = { torchOn = !torchOn; camera?.cameraControl?.enableTorch(torchOn) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
                ) { Text(if (torchOn) "Torch: on" else "Torch: off") }
            }
            Button(
                onClick = {
                    stitcher.finish()
                    stitcher.panorama()?.let(onDone)
                },
                enabled = canUse,
                colors = if (progress.state == StitchState.COMPLETE) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
            ) { Text(if (progress.state == StitchState.COMPLETE) "Done — read the label" else "Done") }
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Back") }
        }
    }
}

private fun stateLine(state: StitchState) = when (state) {
    StitchState.COLLECTING -> "Keep rotating…"
    StitchState.COMPLETE -> "Full wrap found"
    StitchState.PARTIAL -> "Partial — stopped with what was captured"
}

/** The panorama at a fixed height, as wide as its aspect ratio needs, scrolling sideways when it is longer than the screen. */
@Composable
private fun PanoramaStrip(bitmap: Bitmap, height: androidx.compose.ui.unit.Dp) {
    val scroll = rememberScrollState()
    // Follow the leading edge while it grows.
    LaunchedEffect(bitmap) { scroll.scrollTo(scroll.maxValue) }
    Box(modifier = Modifier.fillMaxWidth().horizontalScroll(scroll)) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "The label unrolled so far",
            contentScale = ContentScale.FillHeight,
            modifier = Modifier.height(height).aspectRatio(bitmap.width.toFloat() / bitmap.height),
        )
    }
}

/** Confirm-screen viewer for the flattened label the text was read from. */
@Composable
fun LabelScanViewer(path: String, onDismiss: () -> Unit) {
    val bitmap = remember(path) { BitmapFactory.decodeFile(File(path).path) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("The label scan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                Text("This is the flattened image the text was read from. Scroll sideways to see all of it.", style = MaterialTheme.typography.bodyMedium)
                if (bitmap != null) PanoramaStrip(bitmap, Tokens.PanoramaViewerHeight) else Text("The image is no longer available.", style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Close") } },
    )
}
