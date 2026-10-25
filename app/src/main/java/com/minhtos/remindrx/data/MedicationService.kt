package com.minhtos.remindrx.data

import androidx.room.withTransaction
import com.minhtos.remindrx.alarm.AlarmController
import com.minhtos.remindrx.alarm.DoseNotifier
import com.minhtos.remindrx.domain.DispenseInfo
import com.minhtos.remindrx.domain.DoseStatus
import com.minhtos.remindrx.domain.EntryDraft
import com.minhtos.remindrx.domain.MedicationInfo
import com.minhtos.remindrx.domain.RequestStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Everything that changes stored medications or dose events, keeping the alarms in step. */
class MedicationService(
    private val db: AppDatabase,
    private val alarms: AlarmController,
    private val notifier: DoseNotifier,
) {
    private val dao get() = db.medications()

    /** The entry form pre-filled from a stored medication, for an edit. */
    suspend fun load(medicationId: Long, today: LocalDate = LocalDate.now()): EntryDraft? {
        val med = dao.medication(medicationId) ?: return null
        val request = dao.requestsFor(medicationId).firstOrNull() ?: return null
        val dispense = dao.dispenseFor(medicationId)?.toInfo()
        return EntryDraft.from(med.toInfo(), request.toDirections(), dispense, today)
    }

    /**
     * The one place a schedule becomes active: called only from the Confirm tap. An edit updates the existing
     * request in place (keeping its dose history), cancels its alarms and rebuilds them.
     */
    suspend fun saveConfirmed(editingMedicationId: Long?, draft: EntryDraft, now: Instant = Instant.now()): Long {
        require(draft.canContinue) { "draft is not valid" }
        val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
        val directions = draft.toDirections(today)
        val info = MedicationInfo(draft.name.trim(), draft.strength.trim().ifBlank { null }, draft.form.trim().ifBlank { null })
        val requestId = db.withTransaction {
            val medicationId: Long
            var requestId: Long
            if (editingMedicationId == null) {
                medicationId = dao.insertMedication(MedicationEntity(name = info.name, strength = info.strength, form = info.form))
                requestId = 0
            } else {
                val existing = dao.medication(editingMedicationId)
                medicationId = editingMedicationId
                dao.updateMedication(
                    MedicationEntity(editingMedicationId, info.name, info.strength, info.form, existing?.rxnormCode),
                )
                requestId = dao.requestsFor(editingMedicationId).firstOrNull()?.id ?: 0
            }
            val request = MedicationRequestEntity(
                id = requestId,
                medicationId = medicationId,
                status = RequestStatus.ACTIVE,
                frequency = directions.frequency,
                timesOfDay = directions.timesOfDay,
                dayOfWeek = directions.dayOfWeek?.value,
                boundsStartEpochDay = directions.boundsStart.toEpochDay(),
                mealRelation = directions.mealRelation,
                doseText = directions.doseText,
                authoredOnMillis = now.toEpochMilli(),
            )
            if (requestId == 0L) requestId = dao.insertRequest(request) else dao.updateRequest(request)
            dao.deleteDispenses(medicationId)
            val quantity = draft.quantityDispensed()
            if (quantity != null || draft.fillDate != null) {
                dao.insertDispense(MedicationDispenseEntity(0, medicationId, quantity, draft.fillDate?.toEpochDay()))
            }
            requestId
        }
        alarms.cancelRequest(requestId)
        alarms.topUp(requestId, now)
        return requestId
    }

    /** Delete the medication, its request, dispense, events and alarms. */
    suspend fun delete(medicationId: Long) {
        val requests = dao.requestsFor(medicationId)
        requests.forEach { alarms.cancelRequest(it.id) }
        dao.deleteMedication(medicationId)
        requests.forEach { notifier.cancelAll(it.id) }
    }

    /** Take / Skip / Snooze from the notification or the Today list. */
    suspend fun recordDose(requestId: Long, doseAt: Long, status: DoseStatus, now: Instant = Instant.now()) {
        if (dao.request(requestId) == null) return
        db.doseEvents().insert(DoseEventEntity(requestId = requestId, scheduledAtMillis = doseAt, status = status, actedAtMillis = now.toEpochMilli()))
        notifier.cancel(requestId, doseAt)
        when (status) {
            DoseStatus.SNOOZED -> alarms.snooze(requestId, doseAt, now)
            DoseStatus.TAKEN, DoseStatus.SKIPPED -> alarms.cancelDose(requestId, doseAt)
            DoseStatus.MISSED -> Unit
        }
    }

    /** Alarm fired: notify (unless already answered), drop the fired row, extend the 7-day window. */
    suspend fun onAlarm(requestId: Long, doseAt: Long, triggerAt: Long, now: Instant = Instant.now()) {
        db.alarms().delete(requestId, doseAt, triggerAt)
        val request = dao.request(requestId)
        val med = request?.let { dao.medication(it.medicationId) }
        if (request != null && med != null && request.status == RequestStatus.ACTIVE) {
            val answered = db.doseEvents().forDose(requestId, doseAt)
                .any { it.status == DoseStatus.TAKEN || it.status == DoseStatus.SKIPPED }
            if (!answered) notifier.post(requestId, doseAt, med.toInfo(), request.toDirections())
        }
        alarms.topUp(requestId, now)
    }
}
