package com.minhtos.remindrx.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import android.graphics.BitmapFactory
import com.minhtos.remindrx.domain.Anchors
import com.minhtos.remindrx.domain.BEST_MATCH_LABEL
import com.minhtos.remindrx.domain.EntryDraft
import com.minhtos.remindrx.domain.FieldFlag
import com.minhtos.remindrx.domain.FieldStatus
import com.minhtos.remindrx.domain.FrequencyEvidence
import com.minhtos.remindrx.domain.FrequencyKind
import com.minhtos.remindrx.domain.LabelField
import com.minhtos.remindrx.domain.MealRelation
import com.minhtos.remindrx.domain.MergedField
import com.minhtos.remindrx.domain.MergedScan
import com.minhtos.remindrx.domain.PanoramaStatus
import com.minhtos.remindrx.domain.ScanSource
import com.minhtos.remindrx.domain.Summary
import com.minhtos.remindrx.ui.theme.Tokens
import java.io.File

private fun sourceName(s: ScanSource) = when (s) {
    ScanSource.DRUG_MATCH -> "drug list match"
    ScanSource.NDC_ANCHOR -> "NDC number on the label"
    ScanSource.LIVE_SCAN -> "live reading"
    ScanSource.LABEL_SCAN -> "label scan"
    ScanSource.LOCKED -> "From your scan"
    ScanSource.CHECK -> "final check of the whole scan"
    ScanSource.BEST_MATCH -> BEST_MATCH_LABEL
}

/** Under the name field: where the name came from. Icon + text, never colour alone. */
@Composable
fun NameSourceTag(merged: MergedScan) {
    val matched = merged.nameFromMatch
    val checkCarefully = merged.name.flag == FieldFlag.CHECK_CAREFULLY
    if (!matched && !checkCarefully) return
    Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (matched) Icons.Filled.Check else Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            when {
                matched -> "Matched from your label scan"
                ScanSource.BEST_MATCH in merged.name.sources -> BEST_MATCH_LABEL
                else -> "Read from the label — check carefully"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * The prominent warning on the "How often?" section when the value is a provisional bare "daily" (a missing "twice"
 * would read the same). Warning icon + title + the note, same weight as the name's best-match warning, never colour alone.
 */
@Composable
fun FrequencyCallout(merged: MergedScan, draft: EntryDraft) {
    // Only while the field still holds the flagged value; once the patient picks something, it is theirs.
    draft.frequencyWarning?.let { note ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.padding(Tokens.GapLarge), horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = "Warning", tint = MaterialTheme.colorScheme.onErrorContainer)
                Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                    Text("Weak reading — check how often", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                    Text(note, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

/** Under the amount field: the label gives different amounts at different times, so none was prefilled. */
@Composable
fun DoseCallout(merged: MergedScan) {
    val d = merged.doseText
    if (d.flag == FieldFlag.NEEDS_CLOSER_LOOK) NoticeBanner(d.note ?: "Check the amount on your bottle.", warning = true)
}

/** Notes on fields where the two label reads differ but the consensus value was kept. */
@Composable
fun ChannelNotes(merged: MergedScan) {
    val notes = merged.fields.entries.filter { it.value.flag == FieldFlag.CHANNELS_DIFFER && it.value.note != null }
    if (notes.isEmpty()) return
    NoticeBanner(notes.joinToString(" ") { "${fieldTitle(it.key)}: ${it.value.note}" })
}

private fun fieldTitle(f: LabelField) = when (f) {
    LabelField.NAME -> "Name"
    LabelField.STRENGTH -> "Strength"
    LabelField.DOSE -> "Amount each time"
    LabelField.FREQUENCY -> "How often"
    LabelField.MEAL -> "With meals"
    LabelField.QUANTITY -> "Quantity"
    LabelField.FILL_DATE -> "Fill date"
}

private fun tierText(t: FrequencyEvidence?) = when (t) {
    FrequencyEvidence.EXPLICIT_COUNT -> "the label states the count"
    FrequencyEvidence.ANCHORED_DAILY -> "\"daily\" with a time of day"
    FrequencyEvidence.BARE_DAILY -> "only the word \"daily\""
    else -> null
}

/**
 * Each DISPUTED field shows both candidate values as tappable choices. The field stays empty until one is picked, and
 * the form cannot continue until it is.
 */
@Composable
fun DisputeCards(draft: EntryDraft, anchors: Anchors, update: ((EntryDraft) -> EntryDraft) -> Unit) {
    val merged = draft.merged ?: return
    merged.disputed.forEach { field ->
        val mf = merged.fields.getValue(field)
        val current: Any? = when (field) {
            LabelField.NAME -> draft.name.ifBlank { null }
            LabelField.STRENGTH -> draft.strength.ifBlank { null }
            LabelField.DOSE -> draft.doseText.ifBlank { null }
            LabelField.QUANTITY -> draft.quantity.ifBlank { null }
            LabelField.FREQUENCY -> draft.frequency
            else -> null
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(Tokens.GapLarge), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = "Needs a choice", tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text(
                        "${fieldTitle(field)}: two readings disagree. Tap the one that matches your bottle.",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                mf.candidates.forEach { c ->
                    val selected = current != null && current.toString() == c.value.toString()
                    OutlinedButton(
                        onClick = { update { it.resolve(field, c.value as Any, anchors) } },
                        border = BorderStroke(if (selected) Tokens.SelectedBorder else Tokens.PlainBorder, MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text((if (selected) "Selected: " else "") + shown(c.value), style = MaterialTheme.typography.titleMedium)
                            val detail = listOfNotNull(sourceName(c.source), tierText(c.tier)).joinToString(" — ")
                            Text(detail, style = MaterialTheme.typography.bodyMedium)
                            c.lines.firstOrNull()?.let { Text("\"$it\"", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Primary evidence for a rotate scan: the flattened label image (when one was captured) and, per field, the OCR
 * lines each value came from. With no image it falls back to the best single camera frame, labelled as such.
 */
@Composable
fun EvidenceDialog(scanImagePath: String?, merged: MergedScan, singleViewText: String?, onDismiss: () -> Unit) {
    val bitmap = remember(scanImagePath) { scanImagePath?.let { BitmapFactory.decodeFile(File(it).path) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Check against the label") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                if (bitmap != null) {
                    Text("The flattened label the text was read from. Scroll sideways to see all of it.", style = MaterialTheme.typography.bodyMedium)
                    PanoramaStrip(bitmap, Tokens.PanoramaViewerHeight)
                } else if (singleViewText != null) {
                    Text(
                        "${panoramaReason(merged.panoramaStatus)} This is one single camera view, word for word. If it differs from your label, trust the label.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(singleViewText, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                }
                merged.fields.forEach { (field, mf) ->
                    if (mf.status == FieldStatus.MISSING && mf.lines.isEmpty()) return@forEach
                    Text(fieldTitle(field), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = Tokens.Gap))
                    Text(valueText(mf), style = MaterialTheme.typography.bodyLarge)
                    if (mf.sources.isNotEmpty()) Text("From: " + mf.sources.joinToString(", ") { sourceName(it) }, style = MaterialTheme.typography.bodyMedium)
                    mf.lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Close") } },
    )
}

private fun panoramaReason(status: PanoramaStatus): String = when (status) {
    PanoramaStatus.NO_FRAMES_ACCEPTED -> "No label scan was captured — no camera frames could be joined into a label strip."
    PanoramaStatus.STRIP_TOO_SHORT -> "No label scan was captured — the label strip came out too short."
    PanoramaStatus.STRIP_UNREADABLE -> "No label scan was captured — no text could be read from the label strip."
    PanoramaStatus.PRESENT -> "No label scan image is available."
}

private fun shown(v: Any?): String = when (v) {
    is FrequencyKind -> Summary.frequencyLabel(v)
    is MealRelation -> Summary.mealLabel(v)
    else -> v.toString()
}

private fun valueText(mf: MergedField<*>): String = when (mf.status) {
    FieldStatus.DISPUTED -> "Disputed: " + mf.candidates.joinToString(" or ") { shown(it.value) }
    FieldStatus.MISSING -> "Not read"
    else -> shown(mf.value)
}
