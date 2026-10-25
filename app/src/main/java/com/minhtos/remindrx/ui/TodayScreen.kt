package com.minhtos.remindrx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.minhtos.remindrx.Graph
import com.minhtos.remindrx.data.toDirections
import com.minhtos.remindrx.data.toInfo
import com.minhtos.remindrx.data.authoredOn
import com.minhtos.remindrx.domain.DoseState
import com.minhtos.remindrx.domain.DoseStateResolver
import com.minhtos.remindrx.domain.DoseStatus
import com.minhtos.remindrx.domain.RecordedEvent
import com.minhtos.remindrx.domain.RequestStatus
import com.minhtos.remindrx.domain.ScheduleEngine
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ui.theme.Tokens
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DoseRow(
    val requestId: Long,
    val doseAt: Instant,
    val title: String,
    val detail: String,
    val state: DoseState,
)

data class TimeGroup(val doseAt: Instant, val rows: List<DoseRow>)

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(private val graph: Graph) : ViewModel() {
    private val zone = ZoneId.systemDefault()

    private val ticker: Flow<Instant> = flow {
        while (true) {
            emit(Instant.now())
            delay(30_000)
        }
    }

    val groups: StateFlow<List<TimeGroup>> = ticker
        .map { it.atZone(zone).toLocalDate() }
        .distinctUntilChanged()
        .flatMapLatest { day ->
            val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            combine(
                graph.db.medications().observeMedications(),
                graph.db.medications().observeRequests(),
                graph.db.doseEvents().observeBetween(from, to),
                ticker,
            ) { meds, requests, events, now -> build(day, meds, requests, events, now) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun build(
        day: LocalDate,
        meds: List<com.minhtos.remindrx.data.MedicationEntity>,
        requests: List<com.minhtos.remindrx.data.MedicationRequestEntity>,
        events: List<com.minhtos.remindrx.data.DoseEventEntity>,
        now: Instant,
    ): List<TimeGroup> {
        val anchors = graph.anchors.get()
        val medById = meds.associateBy { it.id }
        val rows = requests.filter { it.status == RequestStatus.ACTIVE }.flatMap { request ->
            val med = medById[request.medicationId] ?: return@flatMap emptyList()
            val directions = request.toDirections()
            val info = med.toInfo()
            val own = events.filter { it.requestId == request.id }
            val answered = own.map { it.scheduledAtMillis }.toSet()
            ScheduleEngine.dosesOn(directions, anchors, zone, day)
                .filter { !it.isBefore(request.authoredOn) || it.toEpochMilli() in answered }
                .map { doseAt ->
                    val recorded = own.filter { it.scheduledAtMillis == doseAt.toEpochMilli() }
                        .map { RecordedEvent(it.status, Instant.ofEpochMilli(it.actedAtMillis)) }
                    DoseRow(request.id, doseAt, info.displayName, directions.doseText.orEmpty(), DoseStateResolver.resolve(doseAt, now, recorded))
                }
        }
        return rows.groupBy { it.doseAt }.toSortedMap().map { (at, list) -> TimeGroup(at, list.sortedBy { it.title.lowercase() }) }
    }

    fun act(row: DoseRow, status: DoseStatus) {
        viewModelScope.launch { graph.service.recordDose(row.requestId, row.doseAt.toEpochMilli(), status) }
    }
}

private fun DoseState.icon(): ImageVector = when (this) {
    DoseState.UPCOMING -> Icons.Filled.Notifications
    DoseState.TAKEN -> Icons.Filled.CheckCircle
    DoseState.SNOOZED -> Icons.Filled.Refresh
    DoseState.SKIPPED -> Icons.Filled.Clear
    DoseState.MISSED -> Icons.Filled.Warning
}

fun DoseState.label(): String = when (this) {
    DoseState.UPCOMING -> "Upcoming"
    DoseState.TAKEN -> "Taken"
    DoseState.SNOOZED -> "Snoozed"
    DoseState.SKIPPED -> "Skipped"
    DoseState.MISSED -> "Missed"
}

@Composable
fun TodayScreen(onAdd: () -> Unit) {
    val context = LocalContext.current
    val vm: TodayViewModel = viewModel(factory = graphFactory { TodayViewModel(it) })
    val groups by vm.groups.collectAsStateWithLifecycle()

    var exactOk by remember { mutableStateOf(true) }
    var notificationsOk by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exactOk = exactAlarmsAllowed(context)
        notificationsOk = notificationsAllowed(context)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge),
    ) {
        item { Text("Today", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = Tokens.GapLarge)) }
        if (!exactOk) {
            item {
                WarningBanner("Exact alarms are off — reminders may be late. Tap to allow.", onClick = { openExactAlarmSettings(context) })
            }
        }
        if (!notificationsOk) {
            item {
                WarningBanner("Notifications are off — you won't see dose reminders. Tap to turn them on.", onClick = { openNotificationSettings(context) })
            }
        }
        if (groups.isEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(Tokens.GapLarge)) {
                    Text("No doses today.", style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = onAdd, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Add a medication") }
                }
            }
        }
        items(groups, key = { it.doseAt.toEpochMilli() }) { group ->
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                Text(
                    Summary.clock(group.doseAt.atZone(ZoneId.systemDefault()).let { it.hour * 60 + it.minute }),
                    style = MaterialTheme.typography.titleLarge,
                )
                group.rows.forEach { row -> DoseCard(row, onTake = { vm.act(row, DoseStatus.TAKEN) }, onSkip = { vm.act(row, DoseStatus.SKIPPED) }) }
            }
        }
    }
}

@Composable
private fun DoseCard(row: DoseRow, onTake: () -> Unit, onSkip: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(Tokens.GapLarge), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium)
            if (row.detail.isNotBlank()) Text("Take ${row.detail}", style = MaterialTheme.typography.bodyLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                Icon(row.state.icon(), contentDescription = null, modifier = Modifier.size(Tokens.StateIconSize))
                Text(row.state.label(), style = MaterialTheme.typography.titleSmall)
            }
            if (row.state == DoseState.UPCOMING || row.state == DoseState.SNOOZED || row.state == DoseState.MISSED) {
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                    Button(onClick = onTake, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Take") }
                    OutlinedButton(onClick = onSkip, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Skip") }
                }
            }
        }
    }
}
