package com.minhtos.remindrx.domain

import java.time.DayOfWeek
import java.time.LocalDate

enum class StartDay { TODAY, TOMORROW }

/** Manual-entry form state. Pure so the safety rules (nothing pre-selected, nothing guessed) are testable. */
data class EntryDraft(
    val name: String = "",
    val strength: String = "",
    val form: String = "",
    val doseText: String = "",
    /** Null until the patient picks one: no frequency is ever defaulted. */
    val frequency: FrequencyKind? = null,
    val weekday: DayOfWeek? = null,
    val startDay: StartDay? = null,
    val mealRelation: MealRelation = MealRelation.NONE,
    val times: List<Int> = emptyList(),
    val timesEdited: Boolean = false,
    val quantity: String = "",
    val fillDate: LocalDate? = null,
) {
    fun withFrequency(value: FrequencyKind, anchors: Anchors): EntryDraft = copy(
        frequency = value,
        weekday = if (value == FrequencyKind.ONCE_WEEKLY) weekday else null,
        startDay = if (value == FrequencyKind.EVERY_OTHER_DAY) startDay else null,
        times = anchors.suggest(value, mealRelation),
        timesEdited = false,
    )

    /** Changing the meal relation re-derives times unless the patient already edited them. */
    fun withMealRelation(value: MealRelation, anchors: Anchors): EntryDraft {
        val f = frequency
        return copy(
            mealRelation = value,
            times = if (f != null && !timesEdited) anchors.suggest(f, value) else times,
        )
    }

    fun withTime(index: Int, minute: Int): EntryDraft =
        copy(times = times.toMutableList().also { it[index] = minute }, timesEdited = true)

    private val quantityValue: Double? get() = quantity.trim().toDoubleOrNull()

    /** Reasons the form cannot continue to the confirm screen; empty means it can. */
    fun problems(): List<String> = buildList {
        if (name.isBlank()) add("Enter the medication name.")
        when (frequency) {
            null -> add("Choose how often you take it.")
            FrequencyKind.ONCE_WEEKLY -> if (weekday == null) add("Choose the day of the week.")
            FrequencyKind.EVERY_OTHER_DAY -> if (startDay == null) add("Choose whether it starts today or tomorrow.")
            else -> Unit
        }
        if (frequency != null && times.distinct().size != times.size) add("Dose times must be different from each other.")
        if (quantity.isNotBlank() && (quantityValue ?: -1.0) <= 0.0) add("Quantity must be a number above zero.")
    }

    val canContinue: Boolean get() = problems().isEmpty()

    /** The directions that will be scheduled. Only valid when [canContinue]. */
    fun toDirections(today: LocalDate): Directions {
        val f = requireNotNull(frequency) { "frequency not chosen" }
        val start = if (f == FrequencyKind.EVERY_OTHER_DAY && startDay == StartDay.TOMORROW) today.plusDays(1) else today
        return Directions(
            frequency = f,
            mealRelation = mealRelation,
            timesOfDay = times.sorted(),
            dayOfWeek = if (f == FrequencyKind.ONCE_WEEKLY) weekday else null,
            boundsStart = start,
            doseText = doseText.trim().ifBlank { null },
        )
    }

    fun quantityDispensed(): Double? = quantityValue?.takeIf { it > 0.0 }

    companion object {
        fun from(medication: MedicationInfo, directions: Directions, dispense: DispenseInfo?, today: LocalDate): EntryDraft =
            EntryDraft(
                name = medication.name,
                strength = medication.strength.orEmpty(),
                form = medication.form.orEmpty(),
                doseText = directions.doseText.orEmpty(),
                frequency = directions.frequency,
                weekday = directions.dayOfWeek,
                startDay = if (directions.frequency == FrequencyKind.EVERY_OTHER_DAY) {
                    if (directions.boundsStart.isAfter(today)) StartDay.TOMORROW else StartDay.TODAY
                } else {
                    null
                },
                mealRelation = directions.mealRelation,
                times = directions.timesOfDay,
                timesEdited = true,
                quantity = dispense?.quantityDispensed?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }.orEmpty(),
                fillDate = dispense?.whenHandedOver,
            )
    }
}

/** MedicationDispense: both fields optional. */
data class DispenseInfo(val quantityDispensed: Double?, val whenHandedOver: LocalDate?)

/** Medication resource: RxNorm code is a nullable placeholder until a later milestone fills it. */
data class MedicationInfo(
    val name: String,
    val strength: String? = null,
    val form: String? = null,
    val rxnormCode: String? = null,
) {
    /** "Metoprolol 50 mg" */
    val displayName: String get() = listOfNotNull(name.trim(), strength?.trim()?.ifBlank { null }).joinToString(" ")
}
