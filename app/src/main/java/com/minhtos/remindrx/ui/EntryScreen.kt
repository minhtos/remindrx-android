package com.minhtos.remindrx.ui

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
import com.minhtos.remindrx.domain.MealRelation
import com.minhtos.remindrx.domain.MedicationInfo
import com.minhtos.remindrx.domain.StartDay
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ui.theme.Tokens
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class EntryViewModel(private val graph: Graph, private val editingMedicationId: Long?) : ViewModel() {
    private val _draft = MutableStateFlow(EntryDraft())
    val draft: StateFlow<EntryDraft> = _draft.asStateFlow()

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
fun EntryScreen(medicationId: Long?, onDone: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val vm: EntryViewModel = viewModel(key = "entry-$medicationId", factory = graphFactory { EntryViewModel(it, medicationId) })
    val draft by vm.draft.collectAsStateWithLifecycle()
    val confirming by vm.confirming.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDone() }
    val askPermission = needsNotificationPermission(context)

    BackHandler(enabled = confirming) { vm.backToEdit() }

    if (confirming) {
        ConfirmStep(
            draft = draft,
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
        FormStep(draft = draft, anchors = vm.anchors, editing = medicationId != null, update = vm::update, onReview = vm::review, onCancel = onCancel)
    }
}

private val weekdays = DayOfWeek.entries

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormStep(
    draft: EntryDraft,
    anchors: com.minhtos.remindrx.domain.Anchors,
    editing: Boolean,
    update: ((EntryDraft) -> EntryDraft) -> Unit,
    onReview: () -> Unit,
    onCancel: () -> Unit,
) {
    var editingTime by remember { mutableStateOf<Int?>(null) }
    var pickingDate by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge),
    ) {
        Text(if (editing) "Edit medication" else "Add medication", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)

        SectionTitle("Medication")
        OutlinedTextField(draft.name, { v -> update { it.copy(name = v) } }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.strength, { v -> update { it.copy(strength = v) } }, label = { Text("Strength (optional, e.g. 50 mg)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.form, { v -> update { it.copy(form = v) } }, label = { Text("Form (optional, e.g. tablet)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.doseText, { v -> update { it.copy(doseText = v) } }, label = { Text("Amount each time (optional, e.g. 1 tablet)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

        SectionTitle("How often?")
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
            label = { Text("Quantity dispensed") }, singleLine = true,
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

        val problems = draft.problems()
        problems.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        Button(onClick = onReview, enabled = problems.isEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) {
            Text("Review schedule")
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Cancel") }
    }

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
    anchors: com.minhtos.remindrx.domain.Anchors,
    editing: Boolean,
    askPermission: Boolean,
    saving: Boolean,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
) {
    val today = LocalDate.now()
    val directions = draft.toDirections(today)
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
        if (askPermission) {
            Text("After you confirm, Android will ask to allow notifications so your reminders can appear.", style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = onConfirm, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Confirm and start reminders") }
        OutlinedButton(onClick = onBack, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Go back and edit") }
    }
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
