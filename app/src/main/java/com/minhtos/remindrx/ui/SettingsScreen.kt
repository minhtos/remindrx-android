package com.minhtos.remindrx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import com.minhtos.remindrx.RemindRxApp
import com.minhtos.remindrx.domain.Anchors
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ui.theme.Tokens

private enum class Anchor(val label: String) {
    WAKE("Wake-up"), BREAKFAST("Breakfast"), LUNCH("Lunch"), DINNER("Dinner"), BEDTIME("Bedtime");

    fun get(a: Anchors) = when (this) { WAKE -> a.wake; BREAKFAST -> a.breakfast; LUNCH -> a.lunch; DINNER -> a.dinner; BEDTIME -> a.bedtime }
    fun set(a: Anchors, minute: Int) = when (this) {
        WAKE -> a.copy(wake = minute); BREAKFAST -> a.copy(breakfast = minute); LUNCH -> a.copy(lunch = minute)
        DINNER -> a.copy(dinner = minute); BEDTIME -> a.copy(bedtime = minute)
    }
}

@Composable
fun SettingsScreen() {
    val store = (LocalContext.current.applicationContext as RemindRxApp).graph.anchors
    var anchors by remember { mutableStateOf(store.get()) }
    var editing by remember { mutableStateOf<Anchor?>(null) }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(Tokens.GapLarge),
        verticalArrangement = Arrangement.spacedBy(Tokens.Gap),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text("Your daily times", style = MaterialTheme.typography.titleMedium)
        Text(
            "New medications suggest dose times from these. Reminders you already confirmed keep their times.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Anchor.entries.forEach { anchor ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                Text("${anchor.label}: ${Summary.clock(anchor.get(anchors))}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { editing = anchor }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Change") }
            }
        }
    }

    editing?.let { anchor ->
        TimePickerDialog(
            initial = anchor.get(anchors),
            onDismiss = { editing = null },
            onPicked = { minute ->
                anchors = anchor.set(anchors, minute).also(store::set)
                editing = null
            },
        )
    }
}
