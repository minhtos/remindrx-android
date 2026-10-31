package com.minhtos.remindrx.ui

import android.graphics.Bitmap
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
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
import com.minhtos.remindrx.RemindRxApp
import com.minhtos.remindrx.domain.ConsensusField
import com.minhtos.remindrx.domain.ConsensusResult
import com.minhtos.remindrx.domain.DrugMatch
import com.minhtos.remindrx.domain.DrugMatcher
import com.minhtos.remindrx.domain.LockedState
import com.minhtos.remindrx.domain.MatchSnapshot
import com.minhtos.remindrx.domain.SessionLocks
import com.minhtos.remindrx.domain.PanoramaStatus
import com.minhtos.remindrx.domain.Gray
import com.minhtos.remindrx.domain.LabelStitcher
import com.minhtos.remindrx.domain.MatchConfidence
import com.minhtos.remindrx.domain.ParsedLabel
import com.minhtos.remindrx.domain.RotateScan
import com.minhtos.remindrx.domain.ScanConsensus
import com.minhtos.remindrx.domain.StitchState
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ocr.FrameReader
import com.minhtos.remindrx.ocr.PanoramaAnalyzer
import com.minhtos.remindrx.ocr.PanoramaProgress
import com.minhtos.remindrx.ui.theme.Tokens
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Everything a finished Rotate session hands to the confirm flow. [panorama] is null when the strip was too short to use. */
class RotateScanResult(
    val consensus: ConsensusResult,
    val frameFragments: List<DrugMatcher.Source>,
    val frameTexts: List<String>,
    val panorama: Gray?,
    val panoramaStatus: PanoramaStatus,
    /** What the session locked in; Done's final pass is merged against it as the check read. */
    val locks: LockedState,
)

/**
 * One analysis stream, both channels: every frame goes to the stitcher (flattening the label into one strip) and, when
 * the recognizer is idle, to live OCR (per-field consensus). Frames are not alternated: [FrameReader] copies the frame
 * to a bitmap and releases it at once, so neither channel starves the other. A drug-match status line runs on the
 * frames read so far; the final match adds the panorama read after Done.
 */
@Composable
fun RotateScan(onDone: (RotateScanResult) -> Unit, onCancel: () -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val consensus = remember { ScanConsensus() }
    val sessionLocks = remember { SessionLocks() }
    var locked by remember { mutableStateOf(LockedState.EMPTY) }
    val stitcher = remember { LabelStitcher() }
    var result by remember { mutableStateOf(consensus.result()) }
    var progress by remember { mutableStateOf(PanoramaProgress()) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var drugMatch by remember { mutableStateOf<DrugMatch?>(null) }
    var elapsed by remember { mutableStateOf(0) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var incompletePrompt by remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val finished = progress.state != StitchState.COLLECTING
    val reader = remember {
        FrameReader { text ->
            // The session caps (60 s / full wrap) belong to the stitcher; once it stops, live reads stop too.
            if (stitcher.state == StitchState.COLLECTING) {
                consensus.add(text)
                result = consensus.result()
                sessionLocks.observe(result)
                locked = sessionLocks.state()
            }
        }
    }
    val panoramaAnalyzer = remember {
        PanoramaAnalyzer(stitcher) { p ->
            progress = p
            p.bitmap?.let { shown = it }
        }
    }
    val composite = remember {
        ImageAnalysis.Analyzer { image: ImageProxy ->
            try {
                reader.submit(image)
                panoramaAnalyzer.process(image)
            } finally {
                image.close()
            }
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
                .also { it.setAnalyzer(executor, composite) }
            provider.unbindAll()
            camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (e: Exception) {
            onFailed()
        }
    }
    LaunchedEffect(finished) {
        while (!finished) {
            delay(1000)
            elapsed++
        }
    }
    // Drug-match status: re-run on the frames read so far whenever a new frame arrived; off the main thread.
    LaunchedEffect(Unit) {
        val matcher = (context.applicationContext as RemindRxApp).graph.drugMatcher
        var lastFrames = 0
        while (true) {
            delay(MATCH_INTERVAL_MS)
            val frames = consensus.acceptedFrames
            if (frames == lastFrames) continue
            lastFrames = frames
            val snapshot = result
            val fragments = consensus.frameFragments(snapshot.parsed.strength.ifBlank { null })
            val texts = consensus.frameTexts
            drugMatch = withContext(Dispatchers.Default) { RotateScan.match(matcher, snapshot, fragments, texts, null) }
            drugMatch?.let { sessionLocks.offer(it) }
            locked = sessionLocks.state()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            reader.close()
            panoramaAnalyzer.close()
            executor.shutdown()
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
        }
    }

    fun finishScan() {
        stitcher.finish()
        val strip = if (stitcher.canFinish) stitcher.panorama() else null
        val strength = consensus.result().parsed.strength.ifBlank { null }
        onDone(RotateScanResult(consensus.result(), consensus.frameFragments(strength), consensus.frameTexts, strip, PanoramaStatus.of(stitcher.accepted, strip != null), sessionLocks.state()))
    }

    val panoramaUsable = shown != null && (finished || progress.canFinish)
    val ready = result.acceptedFrames > 0 || panoramaUsable
    val emphasized = finished || result.coreStable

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
                        Text("Strip ${progress.accepted} (rejected ${progress.rejectedGate}, blur ${progress.rejectedBlur})", style = MaterialTheme.typography.bodyMedium)
                        Text("Frames read: ${result.acceptedFrames}", style = MaterialTheme.typography.bodyMedium)
                        Text("${elapsed}s", style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(matchLine(locked.snapshot, drugMatch), style = MaterialTheme.typography.titleSmall)
                    ConsensusRows(result, locked)
                    if (incompletePrompt) {
                        Text(INCOMPLETE_PROMPT, style = MaterialTheme.typography.bodyLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), modifier = Modifier.fillMaxWidth()) {
                            Button(onClick = { incompletePrompt = false }, modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget)) { Text("Keep rotating") }
                            OutlinedButton(onClick = { finishScan() }, modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget)) { Text("Finish without it") }
                        }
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
                    // A strip that has frames but is not yet usable would be discarded: ask first (only while it can still grow).
                    if (stitcher.state == StitchState.COLLECTING && stitcher.accepted >= 1 && !stitcher.canFinish) incompletePrompt = true else finishScan()
                },
                enabled = ready,
                colors = if (emphasized) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
            ) { Text(if (emphasized) "Done — read the label" else "Done") }
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Back") }
        }
    }
}

private const val MATCH_INTERVAL_MS = 1200L
private const val INCOMPLETE_PROMPT = "The label picture isn't complete yet. A few more seconds of rotating captures the whole label."

private fun stateLine(state: StitchState) = when (state) {
    StitchState.COLLECTING -> "Keep rotating…"
    StitchState.COMPLETE -> "Full wrap found"
    StitchState.PARTIAL -> "Stopped with what was captured"
}

/** The session's best snapshot leads once there is one; the live computation's weak/strong wording covers the time before. */
private fun matchLine(snapshot: MatchSnapshot?, m: DrugMatch?): String = when {
    snapshot != null && snapshot.confident -> "Medication match: ${snapshot.entry.displayName} ${snapshot.entry.strengthText} — locked"
    snapshot != null -> "Best match so far: ${snapshot.entry.displayName} ${snapshot.entry.strengthText} — keep rotating to confirm"
    m?.confidence == MatchConfidence.CONFIDENT && m.entry != null -> "Medication match: ${m.entry.displayName} ${m.entry.strengthText} — strong"
    m?.leader != null -> "Medication match: ${m.leader.displayName} ${m.leader.strengthText} — weak, keep rotating"
    else -> "Medication match: looking…"
}

@Composable
private fun ConsensusRows(result: ConsensusResult, locked: LockedState) {
    val p = result.parsed
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
        FieldRow("Strength", (locked.strength?.value ?: p.strength).ifBlank { null }, result, listOf(ConsensusField.STRENGTH), locked.strength != null)
        // A locked field shows its locked value, not whatever the consensus says now.
        FieldRow(
            "Directions", directions(p, locked), result, listOf(ConsensusField.FREQUENCY, ConsensusField.DOSE_TEXT, ConsensusField.MEAL_RELATION),
            locked.frequency != null && locked.doseText != null,
            // A bare "daily" is shown but never locked: say so, so a missing "twice" is not mistaken for a settled reading.
            note = if (locked.frequency == null && locked.provisionalFrequency != null) "Frequency: provisional — weak reading" else null,
        )
        FieldRow("Quantity", (locked.quantity?.value ?: p.quantity)?.toString(),result, listOf(ConsensusField.QUANTITY), locked.quantity != null)
    }
}

private fun directions(p: ParsedLabel, locked: LockedState): String? {
    val parts = listOfNotNull(
        (locked.doseText?.value ?: p.doseText).ifBlank { null },
        (locked.frequency?.value ?: p.frequency)?.let { Summary.frequencyLabel(it).lowercase() },
        (locked.mealRelation?.value ?: p.mealRelation).takeIf { it != com.minhtos.remindrx.domain.MealRelation.NONE }?.let { Summary.mealLabel(it).lowercase() },
    )
    return parts.joinToString(", ").ifEmpty { null }
}

/** One row: label, current value, a check once every field it covers is stable, and the weakest winner's vote share. */
@Composable
private fun FieldRow(label: String, value: String?, result: ConsensusResult, fields: List<ConsensusField>, locked: Boolean, note: String? = null) {
    val votes = fields.map { result.vote(it) }.filter { it.votes > 0 }
    // Meal relation is optional evidence; the row is stable when its required fields are.
    val required = fields.filter { it != ConsensusField.MEAL_RELATION }
    val stable = required.all { result.vote(it).stable }
    val share = votes.minByOrNull { it.votes }?.let { "${it.votes}/${it.frames}" }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.3f))
            Text(value ?: "—", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(0.5f))
            // Locked is icon + text, never colour alone; it replaces the plain check and the vote share (the value no longer moves).
            if (locked) {
                Icon(Icons.Filled.Lock, contentDescription = null)
                Text("Locked", style = MaterialTheme.typography.labelLarge)
            } else {
                // A provisional reading is stable but weak: a warning, not a check.
                if (note != null) Icon(Icons.Filled.Warning, contentDescription = "Provisional") else if (stable) Icon(Icons.Filled.Check, contentDescription = "Stable")
                Text(share ?: "", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (note != null && !locked) Text(note, style = MaterialTheme.typography.bodyMedium)
    }
}
