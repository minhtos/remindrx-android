package com.minhtos.remindrx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.minhtos.remindrx.Graph
import com.minhtos.remindrx.data.toDirections
import com.minhtos.remindrx.data.toInfo
import com.minhtos.remindrx.domain.Directions
import com.minhtos.remindrx.domain.MedicationInfo
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ui.theme.Tokens
import java.time.LocalDate
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MedItem(val medicationId: Long, val info: MedicationInfo, val directions: Directions)

class MedicationsViewModel(private val graph: Graph) : ViewModel() {
    val items: StateFlow<List<MedItem>?> = combine(
        graph.db.medications().observeMedications(),
        graph.db.medications().observeRequests(),
    ) { meds, requests ->
        meds.mapNotNull { med ->
            requests.firstOrNull { it.medicationId == med.id }?.let { MedItem(med.id, med.toInfo(), it.toDirections()) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val anchors get() = graph.anchors.get()

    fun delete(medicationId: Long) {
        viewModelScope.launch { graph.service.delete(medicationId) }
    }
}

@Composable
fun MedicationsScreen(onAdd: () -> Unit, onOpen: (Long) -> Unit) {
    val vm: MedicationsViewModel = viewModel(factory = graphFactory { MedicationsViewModel(it) })
    val items by vm.items.collectAsStateWithLifecycle()
    val anchors = vm.anchors
    Scaffold(
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAdd, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text("Add medication", modifier = Modifier.padding(start = Tokens.Gap))
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = Tokens.GapLarge),
            verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
        ) {
            item { Text("Medications", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = Tokens.GapLarge)) }
            if (items?.isEmpty() == true) {
                item { Text("No medications yet. Tap Add medication to set up your first reminder.", style = MaterialTheme.typography.bodyLarge) }
            }
            items(items.orEmpty(), key = { it.medicationId }) { item ->
                Card(onClick = { onOpen(item.medicationId) }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) {
                    Column(modifier = Modifier.padding(Tokens.GapLarge), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                        Text(item.info.displayName, style = MaterialTheme.typography.titleMedium)
                        Text("${Summary.frequencyLabel(item.directions.frequency)} · ${Summary.times(item.directions, anchors)}", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
fun MedicationDetailScreen(medicationId: Long, onEdit: () -> Unit, onDeleted: () -> Unit) {
    val vm: MedicationsViewModel = viewModel(factory = graphFactory { MedicationsViewModel(it) })
    val items by vm.items.collectAsStateWithLifecycle()
    val item = items?.firstOrNull { it.medicationId == medicationId }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge),
    ) {
        if (item == null) {
            Text(if (items == null) "Loading…" else "This medication was removed.", style = MaterialTheme.typography.bodyLarge)
            return@Column
        }
        Card(modifier = Modifier.fillMaxWidth()) { ScheduleSummary(item.info, item.directions, vm.anchors, LocalDate.now()) }
        Button(onClick = onEdit, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Edit") }
        OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)) { Text("Delete") }
    }

    if (confirmDelete && item != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${item.info.name}?") },
            text = { Text("Its reminders will stop and its dose history will be removed. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.delete(item.medicationId); onDeleted() }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Keep") } },
        )
    }
}
