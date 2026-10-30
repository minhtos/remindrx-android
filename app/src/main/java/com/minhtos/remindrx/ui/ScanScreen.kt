package com.minhtos.remindrx.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.minhtos.remindrx.domain.ConsensusResult
import com.minhtos.remindrx.domain.Gray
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
 * gallery and manual entry fully usable.
 */
@Composable
fun ScanStep(
    state: ScanState,
    onImage: (Uri) -> Unit,
    onLive: (ConsensusResult) -> Unit,
    onPanorama: (Gray) -> Unit,
    onManual: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var cameraOn by remember { mutableStateOf(false) }
    var liveOn by remember { mutableStateOf(false) }
    var wantLive by remember { mutableStateOf(false) }
    var panoOn by remember { mutableStateOf(false) }
    var wantPano by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onImage) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraDenied = !granted
        if (wantPano) panoOn = granted else if (wantLive) liveOn = granted else cameraOn = granted
    }

    BackHandler(enabled = cameraOn) { cameraOn = false }

    if (panoOn) {
        PanoramaScan(
            onDone = { panoOn = false; onPanorama(it) },
            onCancel = { panoOn = false },
            onFailed = { panoOn = false; cameraFailed = true },
        )
        return
    }

    if (liveOn) {
        LiveScan(
            onDone = { liveOn = false; onLive(it) },
            onCancel = { liveOn = false },
            onFailed = { liveOn = false; cameraFailed = true },
        )
        return
    }

    if (cameraOn) {
        CameraCapture(
            onCaptured = { cameraOn = false; onImage(it) },
            onCancel = { cameraOn = false },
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
                "You check and confirm everything before any reminder is set.",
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
        Button(
            onClick = {
                cameraFailed = false
                wantLive = false
                wantPano = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    cameraOn = true
                } else {
                    permission.launch(Manifest.permission.CAMERA)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
        ) { Text("Take a photo of the label") }
        Button(
            onClick = {
                cameraFailed = false
                wantLive = true
                wantPano = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    liveOn = true
                } else {
                    permission.launch(Manifest.permission.CAMERA)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
        ) { Text("Live scan — rotate the bottle") }
        Button(
            onClick = {
                cameraFailed = false
                wantLive = false
                wantPano = true
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    panoOn = true
                } else {
                    permission.launch(Manifest.permission.CAMERA)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
        ) { Text("Panoramic scan — rotate the bottle") }
        OutlinedButton(
            onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
        ) { Text("Choose an existing photo") }
        OutlinedButton(onClick = onManual, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) {
            Text("Enter it myself")
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Cancel") }
    }
}

/** Live preview with a capture button. Photos go to the app cache and are deleted once read. */
@Composable
private fun CameraCapture(onCaptured: (Uri) -> Unit, onCancel: () -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    LaunchedEffect(Unit) {
        try {
            val future = ProcessCameraProvider.getInstance(context)
            val p = suspendCoroutine<ProcessCameraProvider> { cont ->
                future.addListener(
                    { try { cont.resume(future.get()) } catch (e: Exception) { cont.resumeWithException(e) } },
                    ContextCompat.getMainExecutor(context),
                )
            }
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            p.unbindAll()
            p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            provider = p
        } catch (e: Exception) {
            onFailed()
        }
    }
    DisposableEffect(Unit) { onDispose { provider?.unbindAll() } }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(Tokens.GapLarge),
            verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
        ) {
            Button(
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
            ) { Text("Take photo") }
            Button(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Back") }
        }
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
