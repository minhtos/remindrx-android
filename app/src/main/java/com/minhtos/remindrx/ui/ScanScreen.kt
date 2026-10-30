package com.minhtos.remindrx.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.minhtos.remindrx.domain.LabelText
import com.minhtos.remindrx.ui.theme.Tokens
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Where the scan step is: waiting for a photo, or reading the one just given. */
sealed interface ScanState {
    data object Idle : ScanState
    data object Reading : ScanState
    data class Failed(val message: String) : ScanState
}

/**
 * First step of adding a medication: take a photo, pick one from the gallery, or skip to manual entry.
 * The camera permission is requested here, when the patient taps "Take a photo"; refusing it leaves the
 * gallery and manual entry fully usable. Up to [LabelText.MAX_PHOTOS] photos of one label are collected
 * before "Read the label", because labels wrap around the bottle.
 */
@Composable
fun ScanStep(state: ScanState, photoCount: Int, onImage: (Uri) -> Unit, onRead: () -> Unit, onManual: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var cameraOn by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onImage) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraDenied = !granted
        cameraOn = granted
    }

    // Back before any capture cancels to the scan step with nothing collected; after captures it acts like Done.
    BackHandler(enabled = cameraOn) { cameraOn = false }

    if (cameraOn) {
        CameraCapture(
            photoCount = photoCount,
            onCaptured = onImage,
            onDone = { cameraOn = false },
            onFailed = { cameraOn = false; cameraFailed = true },
        )
        return
    }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge),
    ) {
        Text("Add medication", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text(
            "Scan the pharmacy label to fill in the form for you. The photo is read on this phone and never leaves it. " +
                "You check and confirm everything before any reminder is set. " +
                "If the text wraps around the bottle, add a photo after turning the bottle a little.",
            style = MaterialTheme.typography.bodyLarge,
        )

        when (state) {
            ScanState.Reading -> Row(horizontalArrangement = Arrangement.spacedBy(Tokens.GapLarge), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text("Reading the label on this phone…", style = MaterialTheme.typography.bodyLarge)
            }
            is ScanState.Failed -> NoticeBanner(state.message, warning = true)
            ScanState.Idle -> Unit
        }
        if (cameraDenied) {
            NoticeBanner("Camera access is off, so you can't take a photo here. Choose a photo you already have, or enter the medication yourself.", warning = true)
        }
        if (cameraFailed) {
            NoticeBanner("The camera could not take a photo. Choose a photo you already have, or enter the medication yourself.", warning = true)
        }

        val busy = state == ScanState.Reading
        if (photoCount > 0) {
            Text(
                if (photoCount == 1) "1 photo added" else "$photoCount photos added",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Button(onClick = onRead, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) {
                Text("Read the label")
            }
        }
        if (photoCount < LabelText.MAX_PHOTOS) {
            val takePhoto = {
                cameraFailed = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    cameraOn = true
                } else {
                    permission.launch(Manifest.permission.CAMERA)
                }
            }
            val wide = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)
            if (photoCount > 0) {
                OutlinedButton(onClick = takePhoto, enabled = !busy, modifier = wide) { Text("Add another photo of this label") }
            } else {
                Button(onClick = takePhoto, enabled = !busy, modifier = wide) { Text("Take a photo of the label") }
            }
            OutlinedButton(
                onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
            ) { Text("Choose an existing photo" + if (photoCount > 0) " of this label" else "") }
        }
        OutlinedButton(onClick = onManual, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) {
            Text("Enter it myself")
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Cancel") }
    }
}

/** Live preview with a capture button. Photos go to the app cache and are deleted once read. */
@Composable
private fun CameraCapture(photoCount: Int, onCaptured: (Uri) -> Unit, onDone: () -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    // One 4:3 ratio for preview and capture, so what the patient sees is what gets captured and read.
    val resolution = remember {
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO))
            .build()
    }
    val imageCapture = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setResolutionSelector(resolution).build()
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    val hasTorch = camera?.cameraInfo?.hasFlashUnit() == true

    LaunchedEffect(Unit) {
        try {
            val future = ProcessCameraProvider.getInstance(context)
            val p = suspendCoroutine<ProcessCameraProvider> { cont ->
                future.addListener(
                    { try { cont.resume(future.get()) } catch (e: Exception) { cont.resumeWithException(e) } },
                    ContextCompat.getMainExecutor(context),
                )
            }
            val preview = Preview.Builder().setResolutionSelector(resolution).build().also { it.surfaceProvider = previewView.surfaceProvider }
            p.unbindAll()
            camera = p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            provider = p
        } catch (e: Exception) {
            onFailed()
        }
    }
    LaunchedEffect(camera, torchOn) { camera?.takeIf { hasTorch }?.cameraControl?.enableTorch(torchOn) }
    DisposableEffect(Unit) { onDispose { provider?.unbindAll() } }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        FramingGuide(modifier = Modifier.align(Alignment.Center))
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(Tokens.GapLarge),
            verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
        ) {
            if (photoCount > 0) {
                Text(
                    if (photoCount == 1) "1 photo of this label" else "$photoCount photos of this label",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(Tokens.Gap)).padding(horizontal = Tokens.GapLarge, vertical = Tokens.Gap),
                )
            }
            if (hasTorch) {
                OutlinedButton(
                    onClick = { torchOn = !torchOn },
                    modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(Tokens.GapLarge)),
                ) { Text(if (torchOn) "Torch: on (tap to turn off)" else "Torch: off (tap to turn on)", color = Color.White) }
            }
            if (photoCount < LabelText.MAX_PHOTOS) Button(
                onClick = {
                    val file = File.createTempFile("label", ".jpg", context.cacheDir)
                    imageCapture.takePicture(
                        ImageCapture.OutputFileOptions.Builder(file).build(),
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) = onCaptured(Uri.fromFile(file))
                            override fun onError(exception: ImageCaptureException) { file.delete(); onFailed() }
                        },
                    )
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
            ) { Text(if (photoCount > 0) "Add another angle" else "Take photo") }
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text(if (photoCount > 0) "Done" else "Back") }
        }
    }
}

/** Outline plus one line of guidance, drawn over the preview. Compose only; it does not change what is captured. */
@Composable
private fun FramingGuide(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(0.9f).padding(bottom = Tokens.MinTouchTarget * 3),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
    ) {
        Text(
            "Fit the whole label inside the frame",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(Tokens.Gap)).padding(horizontal = Tokens.GapLarge, vertical = Tokens.Gap),
        )
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f).border(Tokens.Gap / 2, Color.White, RoundedCornerShape(Tokens.GapLarge)))
    }
}

/** A plain-language notice: icon + text, never colour alone. */
@Composable
fun NoticeBanner(text: String, warning: Boolean = false, modifier: Modifier = Modifier) {
    val container = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container)) {
        Row(
            modifier = Modifier.padding(Tokens.GapLarge),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (warning) Icons.Filled.Warning else Icons.Filled.Info, contentDescription = if (warning) "Warning" else "Note", tint = content)
            Text(text, style = MaterialTheme.typography.bodyLarge, color = content)
        }
    }
}

/** Marks a field whose value was read from the label and has not been changed by the patient. */
@Composable
fun FromLabelTag() {
    Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text("From your label. Check it.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** The recognized text exactly as read, so the patient can spot OCR mistakes. */
@Composable
fun CameraReadDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What the camera read") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("This is the text found in your photo, word for word. If it differs from your label, trust the label.", style = MaterialTheme.typography.bodyMedium)
                Text(text, style = MaterialTheme.typography.bodyLarge, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, modifier = Modifier.padding(top = Tokens.Gap))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Close") } },
    )
}
