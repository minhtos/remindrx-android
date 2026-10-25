package com.minhtos.remindrx.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.minhtos.remindrx.domain.DoseStatus
import com.minhtos.remindrx.domain.FrequencyKind
import com.minhtos.remindrx.domain.MealRelation
import com.minhtos.remindrx.domain.RequestStatus

/** FHIR Medication. `rxnormCode` is Medication.code.coding[RxNorm].code, null until a later milestone. */
@Entity(tableName = "medication")
data class MedicationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val strength: String? = null,
    val form: String? = null,
    val rxnormCode: String? = null,
)

/** FHIR MedicationRequest with its single dosageInstruction flattened into columns. */
@Entity(
    tableName = "medication_request",
    foreignKeys = [ForeignKey(MedicationEntity::class, ["id"], ["medicationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("medicationId")],
)
data class MedicationRequestEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val medicationId: Long,
    val status: RequestStatus,
    /** dosageInstruction.timing.repeat.frequency/period, as the picker kind. */
    val frequency: FrequencyKind,
    /** dosageInstruction.timing.repeat.timeOfDay, as minutes after midnight (confirmed by the patient). */
    val timesOfDay: List<Int>,
    /** dosageInstruction.timing.repeat.dayOfWeek, ISO 1 (Mon) to 7 (Sun); weekly only. */
    val dayOfWeek: Int?,
    /** dosageInstruction.timing.repeat.boundsPeriod.start, epoch day; parity anchor for every-other-day. */
    val boundsStartEpochDay: Long,
    /** Meal relation (timing.repeat.when: AC / C / PC). PRN (asNeeded) is out of scope and not modelled. */
    val mealRelation: MealRelation,
    /** dosageInstruction.doseAndRate / text, as the patient typed it. */
    val doseText: String?,
    /** When the patient tapped Confirm (authoredOn). Doses before this instant are never scheduled. */
    val authoredOnMillis: Long,
)

/** FHIR MedicationDispense: both fields optional, captured on the entry/confirm flow. */
@Entity(
    tableName = "medication_dispense",
    foreignKeys = [ForeignKey(MedicationEntity::class, ["id"], ["medicationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("medicationId")],
)
data class MedicationDispenseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val medicationId: Long,
    val quantityDispensed: Double?,
    /** whenHandedOver as epoch day. */
    val whenHandedOverEpochDay: Long?,
)

/** FHIR MedicationAdministration: one row per Take / Snooze / Skip. */
@Entity(
    tableName = "dose_event",
    foreignKeys = [ForeignKey(MedicationRequestEntity::class, ["id"], ["requestId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("requestId", "scheduledAtMillis")],
)
data class DoseEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val requestId: Long,
    /** The dose's scheduled instant (identifies the dose within its request). */
    val scheduledAtMillis: Long,
    val status: DoseStatus,
    /** MedicationAdministration.effectiveDateTime: when the patient acted. */
    val actedAtMillis: Long,
)

/** Bookkeeping, not FHIR: every alarm currently handed to AlarmManager, so it can be cancelled exactly. */
@Entity(
    tableName = "scheduled_alarm",
    primaryKeys = ["requestId", "doseAtMillis", "triggerAtMillis"],
    foreignKeys = [ForeignKey(MedicationRequestEntity::class, ["id"], ["requestId"], onDelete = ForeignKey.CASCADE)],
)
data class ScheduledAlarmEntity(
    val requestId: Long,
    /** The dose this alarm is for. */
    val doseAtMillis: Long,
    /** When it fires: equal to doseAtMillis for a dose alarm, later for a snooze. */
    val triggerAtMillis: Long,
)

class Converters {
    @TypeConverter fun intsToString(v: List<Int>): String = v.joinToString(",")
    @TypeConverter fun stringToInts(s: String): List<Int> = if (s.isBlank()) emptyList() else s.split(",").map(String::toInt)
    @TypeConverter fun freqToString(v: FrequencyKind): String = v.name
    @TypeConverter fun stringToFreq(s: String): FrequencyKind = FrequencyKind.valueOf(s)
    @TypeConverter fun mealToString(v: MealRelation): String = v.name
    @TypeConverter fun stringToMeal(s: String): MealRelation = MealRelation.valueOf(s)
    @TypeConverter fun reqStatusToString(v: RequestStatus): String = v.name
    @TypeConverter fun stringToReqStatus(s: String): RequestStatus = RequestStatus.valueOf(s)
    @TypeConverter fun doseStatusToString(v: DoseStatus): String = v.name
    @TypeConverter fun stringToDoseStatus(s: String): DoseStatus = DoseStatus.valueOf(s)
}
