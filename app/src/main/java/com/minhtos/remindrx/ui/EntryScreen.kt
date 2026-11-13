package com.minhtos.remindrx.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.minhtos.remindrx.Graph
import com.minhtos.remindrx.domain.Directions
import com.minhtos.remindrx.domain.EntryDraft
import com.minhtos.remindrx.domain.FrequencyKind
import com.minhtos.remindrx.domain.LabelField
import com.minhtos.remindrx.domain.LabelParser
import com.minhtos.remindrx.domain.MealRelation
import com.minhtos.remindrx.domain.MedicationInfo
import com.minhtos.remindrx.domain.RotateScan
import com.minhtos.remindrx.domain.StartDay
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ocr.LabelOcr
import com.minhtos.remindrx.ocr.PanoramaOcr
import com.minhtos.remindrx.ui.theme.Tokens
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EntryViewModel(private val graph: Graph, private val editingMedicationId: Long?, startWithScan: Boolean) : ViewModel() {
    private val _draft = MutableStateFlow(EntryDraft())
    val draft: StateFlow<EntryDraft> = _draft.asStateFlow()

    /** The scan step comes first when adding. Scanning only prefills the draft; it never saves or schedules. */
    private val _scanning = MutableStateFlow(startWithScan && editingMedicationId == null)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    /** The recognized text, verbatim, for the "What the camera read" view. */
    private val _ocrText = MutableStateFlow<String?>(null)
    val ocrText: StateFlow<String?> = _ocrText.asStateFlow()

    /** Path of the flattened panorama PNG in the app cache (panoramic scan only), for "View the label scan". */
    private val _scanImagePath = MutableStateFlow<String?>(null)
    val scanImagePath: StateFlow<String?> = _scanImagePath.asStateFlow()

    /** The confirm screen is a separate step: nothing is saved or scheduled until [confirm]. */
    private val _confirming = MutableStateFlow(false)
    val confirming: StateFlow<Boolean> = _confirming.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    val anchors = graph.anchors.get()

    init {
        if (editingMedicationId != null) {
            viewModelScope.launch { graph.service.load(editingMedicationId)?.let { _draft.value = it } }
        }
    }

    fun skipScan() { _scanning.value = false }

    fun readImage(context: Context, image: Uri) {
        if (_scanState.value == ScanState.Reading) return
        _scanState.value = ScanState.Reading
        viewModelScope.launch {
            val text = try {
                LabelOcr.read(context, image)
            } catch (e: Exception) {
                null
            } finally {
                // Camera photos live only in the app cache; drop them as soon as they are read.
                if (image.scheme == "file") image.path?.let { File(it).delete() }
            }
            when {
                text == null -> _scanState.value = ScanState.Failed("The photo could not be read. Try another photo, or enter the medication yourself.")
                text.isBlank() -> _scanState.value = ScanState.Failed("No text was found in that photo. Try a clearer, well-lit photo of the label, or enter it yourself.")
                else -> {
                    _ocrText.value = text
                    _draft.value = EntryDraft.fromLabel(LabelParser.parse(text), anchors)
                    _scanState.value = ScanState.Idle
                    _scanning.value = false
                }
            }
        }
    }

    /**
     * Rotate scan finished: the stitched strip (if one was usable) is saved as a cache PNG and read once; then both
     * channels and the drug matcher are merged. Same prefill-only hand-off as the other paths: the patient still
     * resolves disputes, reviews and confirms.
     */
    fun useRotate(context: Context, r: RotateScanResult) {
        if (_scanState.value == ScanState.Reading) return
        _scanState.value = ScanState.Reading
        viewModelScope.launch {
            var saved: File? = null
            var panoramaText: String? = null
            if (r.panorama != null) {
                try {
                    val bitmap = withContext(Dispatchers.Default) { PanoramaOcr.forOcr(r.panorama) }
                    saved = withContext(Dispatchers.IO) {
                        File.createTempFile("label-scan-", ".png", context.cacheDir).also { f ->
                            f.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        }
                    }
                    panoramaText = PanoramaOcr.read(bitmap)
                } catch (e: Exception) {
                    saved?.delete()
                    saved = null
                    panoramaText = null
                }
            }
            val liveUsable = r.consensus.acceptedFrames > 0
            val stripText = panoramaText
            if (!liveUsable && stripText.isNullOrBlank()) {
                saved?.delete()
                _scanState.value = ScanState.Failed("No text was found in the rotate scan. Try again with more light, use a photo, or enter it yourself.")
                return@launch
            }
            val merged = withContext(Dispatchers.Default) {
                RotateScan.combine(graph.drugMatcher, r.consensus.takeIf { liveUsable }, r.frameFragments, r.frameTexts, stripText, r.panoramaStatus, r.locks)
            }
            clearScanImage()
            _scanImagePath.value = saved?.takeIf { !stripText.isNullOrBlank() }?.path
            _ocrText.value = r.consensus.bestFrameText
            _draft.value = EntryDraft.fromMerged(merged, anchors)
            _scanState.value = ScanState.Idle
            _scanning.value = false
        }
    }

    private fun clearScanImage() {
        _scanImagePath.value?.let { File(it).delete() }
        _scanImagePath.value = null
    }

    override fun onCleared() = clearScanImage()

    fun update(change: (EntryDraft) -> EntryDraft) = _draft.update(change)
    fun review() { if (_draft.value.canContinue) _confirming.value = true }
    fun backToEdit() { _confirming.value = false }

    fun confirm(onSaved: () -> Unit) {
        if (_saving.value || !_draft.value.canContinue) return
        _saving.value = true
        viewModelScope.launch {
            graph.service.saveConfirmed(editingMedicationId, _draft.value)
            _saving.value = false
            onSaved()
        }
    }
}

@Composable
fun EntryScreen(medicationId: Long?, startWithScan: Boolean, onDone: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val vm: EntryViewModel = viewModel(key = "entry-$medicationId-$startWithScan", factory = graphFactory { EntryViewModel(it, medicationId, startWithScan) })
    val draft by vm.draft.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val scanState by vm.scanState.collectAsStateWithLifecycle()
    val ocrText by vm.ocrText.collectAsStateWithLifecycle()
    val scanImagePath by vm.scanImagePath.collectAsStateWithLifecycle()
    val confirming by vm.confirming.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDone() }
    val askPermission = needsNotificationPermission(context)

    BackHandler(enabled = confirming) { vm.backToEdit() }

    if (scanning) {
        ScanStep(state = scanState, onImage = { vm.readImage(context.applicationContext, it) }, onRotate = { vm.useRotate(context.applicationContext, it) }, onManual = vm::skipScan, onCancel = onCancel)
    } else if (confirming) {
        ConfirmStep(
            draft = draft,
            ocrText = ocrText,
            scanImagePath = scanImagePath,
            anchors = vm.anchors,
            editing = medicationId != null,
            askPermission = askPermission,
            saving = saving,
            onConfirm = {
                vm.confirm {
                    // Asked in context, right after the first schedule is confirmed (API 33+).
                    if (askPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onDone()
                    }
                }
            },
            onBack = vm::backToEdit,
        )
    } else {
        FormStep(draft = draft, ocrText = ocrText, scanImagePath = scanImagePath, anchors = vm.anchors, editing = medicationId != null, update = vm::update, onReview = vm::review, onCancel = onCancel)
    }
}

private val weekdays = DayOfWeek.entries

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormStep(
    draft: EntryDraft,
    ocrText: String?,
    scanImagePath: String?,
    anchors: com.minhtos.remindrx.domain.Anchors,
    editing: Boolean,
    update: ((EntryDraft) -> EntryDraft) -> Unit,
    onReview: () -> Unit,
    onCancel: () -> Unit,
) {
    var editingTime by remember { mutableStateOf<Int?>(null) }
    var pickingDate by remember { mutableStateOf(false) }
    var showingRead by remember { mutableStateOf(false) }
    var showingEvidence by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge),
    ) {
        Text(if (editing) "Edit medication" else "Add medication", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)

        val merged = draft.merged
        if (draft.label != null) {
            NoticeBanner("Some details below were read from your label. Check each one against the bottle before you continue.")
            if (merged != null) {
                ChannelNotes(merged)
                DisputeCards(draft, anchors, update)
                OutlinedButton(onClick = { showingEvidence = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Check against the label") }
            } else if (ocrText != null) {
                OutlinedButton(onClick = { showingRead = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("What the camera read") }
            }
        }

        SectionTitle("Medication")
        val fromLabel = @Composable { field: LabelField -> if (draft.fromLabel(field)) FromLabelTag() }
        OutlinedTextField(
            draft.name, { v -> update { it.copy(name = v) } }, label = { Text("Name") },
            supportingText = { if (merged != null && draft.name == merged.name.value) NameSourceTag(merged) else fromLabel(LabelField.NAME) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(draft.strength, { v -> update { it.copy(strength = v) } }, label = { Text("Strength (optional, e.g. 50 mg)") }, supportingText = { fromLabel(LabelField.STRENGTH) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.form, { v -> update { it.copy(form = v) } }, label = { Text("Form (optional, e.g. tablet)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.doseText, { v -> update { it.copy(doseText = v) } }, label = { Text("Amount each time (optional, e.g. 1 tablet)") }, supportingText = { fromLabel(LabelField.DOSE) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        merged?.let { if (draft.doseText.isBlank()) DoseCallout(it) }

        SectionTitle("How often?")
        if (draft.frequencyUnreadable) NoticeBanner(EntryDraft.FREQUENCY_UNREADABLE_NOTICE, warning = true)
        merged?.let { FrequencyCallout(it, draft) }
        fromLabel(LabelField.FREQUENCY)
        Column {
            FrequencyKind.entries.forEach { f ->
                RadioRow(Summary.frequencyLabel(f), f, draft.frequency) { picked -> update { it.withFrequency(picked, anchors) } }
            }
        }

        if (draft.frequency == FrequencyKind.ONCE_WEEKLY) {
            SectionTitle("Which day?")
            Column { weekdays.forEach { d -> RadioRow(Summary.weekday(d), d, draft.weekday) { picked -> update { it.copy(weekday = picked) } } } }
        }
        if (draft.frequency == FrequencyKind.EVERY_OTHER_DAY) {
            SectionTitle("Starting")
            RadioRow("Today", StartDay.TODAY, draft.startDay) { picked -> update { it.copy(startDay = picked) } }
            RadioRow("Tomorrow", StartDay.TOMORROW, draft.startDay) { picked -> update { it.copy(startDay = picked) } }
        }

        SectionTitle("With meals?")
        fromLabel(LabelField.MEAL)
        Column {
            MealRelation.entries.forEach { m ->
                RadioRow(Summary.mealLabel(m), m, draft.mealRelation) { picked -> update { it.withMealRelation(picked, anchors) } }
            }
        }

        if (draft.times.isNotEmpty()) {
            SectionTitle("Dose times")
            draft.times.forEachIndexed { i, minute ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                    Text("Dose ${i + 1}: ${Summary.clock(minute)}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { editingTime = i }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Change") }
                }
            }
        }

        SectionTitle("Pharmacy fill (optional)")
        OutlinedTextField(
            draft.quantity, { v -> update { it.copy(quantity = v) } },
            label = { Text("Quantity dispensed") }, supportingText = { fromLabel(LabelField.QUANTITY) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
            OutlinedButton(onClick = { pickingDate = true }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) {
                Text(draft.fillDate?.toString()?.let { "Fill date: $it" } ?: "Set fill date")
            }
            if (draft.fillDate != null) {
                TextButton(onClick = { update { it.copy(fillDate = null) } }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Clear") }
            }
        }

        fromLabel(LabelField.FILL_DATE)

        val problems = draft.problems()
        problems.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        Button(onClick = onReview, enabled = problems.isEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) {
            Text("Review schedule")
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Cancel") }
    }

    if (showingRead && ocrText != null) CameraReadDialog(ocrText) { showingRead = false }
    if (showingEvidence && draft.merged != null) EvidenceDialog(scanImagePath, draft.merged, ocrText) { showingEvidence = false }
    editingTime?.let { index ->
        TimePickerDialog(
            initial = draft.times[index],
            onDismiss = { editingTime = null },
            onPicked = { minute -> update { it.withTime(index, minute) }; editingTime = null },
        )
    }
    if (pickingDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = (draft.fillDate ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms -> update { it.copy(fillDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) } }
                    pickingDate = false
                }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Cancel") } },
        ) { DatePicker(state = state) }
    }
}

@Composable
private fun ConfirmStep(
    draft: EntryDraft,
    ocrText: String?,
    scanImagePath: String?,
    anchors: com.minhtos.remindrx.domain.Anchors,
    editing: Boolean,
    askPermission: Boolean,
    saving: Boolean,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
) {
    val today = LocalDate.now()
    val directions = draft.toDirections(today)
    var showingRead by remember { mutableStateOf(false) }
    var showingScan by remember { mutableStateOf(false) }
    var showingEvidence by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge),
    ) {
        Text("Confirm your schedule", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text(
            if (editing) "Your current reminders stay as they are until you tap Confirm."
            else "Nothing is scheduled until you tap Confirm. Check that this matches your label.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Card(modifier = Modifier.fillMaxWidth()) { ScheduleSummary(MedicationInfo(draft.name.trim(), draft.strength.trim().ifBlank { null }, draft.form.trim().ifBlank { null }), directions, anchors, today, draft.quantity, draft.fillDate) }
        val labelFields = draft.labelFields
        if (labelFields.isNotEmpty()) {
            NoticeBanner("Read from your label: ${labelFields.joinToString(", ") { labelFieldName(it) }}. Check each one against the bottle.")
        }
        draft.merged?.let { merged ->
            draft.frequency?.let { FrequencyCallout(merged, draft) }
            ChannelNotes(merged)
            OutlinedButton(onClick = { showingEvidence = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Check against the label") }
        } ?: run {
            if (ocrText != null) {
                OutlinedButton(onClick = { showingRead = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("What the camera read") }
            }
        }
        if (scanImagePath != null) {
            OutlinedButton(onClick = { showingScan = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("View the label scan") }
        }
        if (askPermission) {
            Text("After you confirm, Android will ask to allow notifications so your reminders can appear.", style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = onConfirm, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Confirm and start reminders") }
        OutlinedButton(onClick = onBack, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Go back and edit") }
    }
    if (showingRead && ocrText != null) CameraReadDialog(ocrText) { showingRead = false }
    if (showingEvidence && draft.merged != null) EvidenceDialog(scanImagePath, draft.merged, ocrText) { showingEvidence = false }
    if (showingScan && scanImagePath != null) LabelScanViewer(scanImagePath) { showingScan = false }
}

private fun labelFieldName(field: LabelField): String = when (field) {
    LabelField.NAME -> "name"
    LabelField.STRENGTH -> "strength"
    LabelField.DOSE -> "amount each time"
    LabelField.FREQUENCY -> "how often"
    LabelField.MEAL -> "meals"
    LabelField.QUANTITY -> "quantity"
    LabelField.FILL_DATE -> "fill date"
}

/** What exactly will be scheduled: medication, amount, days, times, meal relation, fill. Shared with the detail view. */
@Composable
fun ScheduleSummary(
    med: MedicationInfo,
    directions: Directions,
    anchors: com.minhtos.remindrx.domain.Anchors,
    today: LocalDate,
    quantity: String = "",
    fillDate: LocalDate? = null,
) {
    Column(modifier = Modifier.padding(Tokens.GapLarge), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
        Text(med.displayName, style = MaterialTheme.typography.titleLarge)
        med.form?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        directions.doseText?.let { Text("Take $it each time", style = MaterialTheme.typography.bodyLarge) }
        Text(Summary.frequencyLabel(directions.frequency), style = MaterialTheme.typography.titleMedium)
        Text(Summary.days(directions, today), style = MaterialTheme.typography.bodyLarge)
        Text("At ${Summary.times(directions, anchors)}", style = MaterialTheme.typography.bodyLarge)
        Text(Summary.mealLabel(directions.mealRelation), style = MaterialTheme.typography.bodyLarge)
        if (quantity.isNotBlank()) Text("Quantity dispensed: ${quantity.trim()}", style = MaterialTheme.typography.bodyMedium)
        fillDate?.let { Text("Filled on $it", style = MaterialTheme.typography.bodyMedium) }
    }
}
