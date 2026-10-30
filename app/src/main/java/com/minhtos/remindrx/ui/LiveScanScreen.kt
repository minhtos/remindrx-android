package com.minhtos.remindrx.ui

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import com.minhtos.remindrx.domain.ConsensusField
import com.minhtos.remindrx.domain.ConsensusResult
import com.minhtos.remindrx.domain.ParsedLabel
import com.minhtos.remindrx.domain.ScanConsensus
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ocr.FrameReader
import com.minhtos.remindrx.ui.theme.Tokens
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.delay

/**
 * SPIKE: streams the camera into OCR while the patient rotates the bottle, voting each field across frames.
 * Done hands the consensus to the same prefilled confirm flow as a photo; nothing is scheduled here.
 */
@Composable
fun LiveScan(onDone: (ConsensusResult) -> Unit, onCancel: () -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val consensus = remember { ScanConsensus() }
    var result by remember { mutableStateOf(consensus.result()) }
    var elapsed by remember { mutableStateOf(0) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val reader = remember {
        FrameReader { text ->
            consensus.add(text)
            result = consensus.result()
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
                .also { it.setAnalyzer(executor, reader) }
            provider.unbindAll()
            camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (e: Exception) {
            onFailed()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            elapsed++
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            reader.close()
            executor.shutdown()
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(Tokens.GapLarge),
            verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
        ) {
            Checklist(result, elapsed)
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                OutlinedButton(
                    onClick = { torchOn = !torchOn; camera?.cameraControl?.enableTorch(torchOn) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
                ) { Text(if (torchOn) "Torch: on" else "Torch: off") }
            }
            val ready = result.acceptedFrames > 0
            val emphasized = result.coreStable
            Button(
                onClick = { onDone(result) },
                enabled = ready,
                colors = if (emphasized) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
            ) { Text(if (emphasized) "Done — label read" else "Done") }
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Back") }
        }
    }
}

@Composable
private fun Checklist(result: ConsensusResult, elapsedSeconds: Int) {
    val p = result.parsed
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))) {
        Column(modifier = Modifier.padding(Tokens.GapLarge), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
            Text("Rotate the bottle slowly.", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Frames read: ${result.acceptedFrames}", style = MaterialTheme.typography.bodyMedium)
                Text("${elapsedSeconds}s", style = MaterialTheme.typography.bodyMedium)
            }
            FieldRow("Drug name", p.name.ifBlank { null }, result, listOf(ConsensusField.NAME))
            FieldRow("Strength", p.strength.ifBlank { null }, result, listOf(ConsensusField.STRENGTH))
            FieldRow("Directions", directions(p), result, listOf(ConsensusField.FREQUENCY, ConsensusField.DOSE_TEXT, ConsensusField.MEAL_RELATION))
            FieldRow("Quantity", p.quantity?.toString(), result, listOf(ConsensusField.QUANTITY))
        }
    }
}

private fun directions(p: ParsedLabel): String? {
    val parts = listOfNotNull(
        p.doseText.ifBlank { null },
        p.frequency?.let { Summary.frequencyLabel(it).lowercase() },
        p.mealRelation.takeIf { it != com.minhtos.remindrx.domain.MealRelation.NONE }?.let { Summary.mealLabel(it).lowercase() },
    )
    return parts.joinToString(", ").ifEmpty { null }
}

/** One row: label, current value, a check once every field it covers is stable, and the weakest winner's vote share. */
@Composable
private fun FieldRow(label: String, value: String?, result: ConsensusResult, fields: List<ConsensusField>) {
    val votes = fields.map { result.vote(it) }.filter { it.votes > 0 }
    // Meal relation is optional evidence; the row is stable when its required fields are.
    val required = fields.filter { it != ConsensusField.MEAL_RELATION }
    val stable = required.all { result.vote(it).stable }
    val share = votes.minByOrNull { it.votes }?.let { "${it.votes}/${it.frames}" }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.3f))
        Text(value ?: "—", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(0.5f))
        if (stable) Icon(Icons.Filled.Check, contentDescription = "Stable")
        Text(share ?: "", style = MaterialTheme.typography.bodyMedium)
    }
}
