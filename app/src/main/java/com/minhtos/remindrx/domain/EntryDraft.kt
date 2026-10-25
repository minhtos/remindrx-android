package com.minhtos.remindrx.domain

import java.time.DayOfWeek
import java.time.LocalDate

enum class StartDay { TODAY, TOMORROW }

/** Form fields a label scan can prefill. */
enum class LabelField { NAME, STRENGTH, DOSE, FREQUENCY, MEAL, QUANTITY, FILL_DATE }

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
    /** What the label scan suggested, kept so the UI can mark fields that still hold the label's value. Null for manual entry. */
    val label: ParsedLabel? = null,
) {
    /** True while the field still holds a non-blank value read from the label (an edit by the patient clears the mark). */
    fun fromLabel(field: LabelField): Boolean {
        val l = label ?: return false
        return when (field) {
            LabelField.NAME -> l.name.isNotBlank() && name == l.name
            LabelField.STRENGTH -> l.strength.isNotBlank() && strength == l.strength
            LabelField.DOSE -> l.doseText.isNotBlank() && doseText == l.doseText
            LabelField.FREQUENCY -> l.frequency != null && frequency == l.frequency
            LabelField.MEAL -> l.mealRelation != MealRelation.NONE && mealRelation == l.mealRelation
            LabelField.QUANTITY -> l.quantity != null && quantity == l.quantity.toString()
            LabelField.FILL_DATE -> l.fillDate != null && fillDate == l.fillDate
        }
    }

    val labelFields: List<LabelField> get() = LabelField.entries.filter { fromLabel(it) }

    /** The scan could not tell how often; shown until the patient picks. Never defaulted. */
    val frequencyUnreadable: Boolean get() = label != null && label.frequency == null && frequency == null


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
        const val FREQUENCY_UNREADABLE_NOTICE =
            "We could not read how often to take this. For your safety, we will not guess. " +
                "Choose how often from your label or your pharmacist's instructions."

        /**
         * Prefill from a label scan. Pure: nothing is saved or scheduled until the patient reaches the confirm
         * screen and taps Confirm. An unreadable frequency stays null, so the form cannot continue until it is picked.
         */
        fun fromLabel(parsed: ParsedLabel, anchors: Anchors): EntryDraft {
            var draft = EntryDraft(
                name = parsed.name,
                strength = parsed.strength,
                doseText = parsed.doseText,
                mealRelation = parsed.mealRelation,
                quantity = parsed.quantity?.toString().orEmpty(),
                fillDate = parsed.fillDate,
                label = parsed,
            )
            parsed.frequency?.let { draft = draft.withFrequency(it, anchors) }
            val hinted = when (parsed.timeHint) {
                TimeHint.BEDTIME -> anchors.bedtime
                TimeHint.EVENING -> anchors.dinner
                else -> null
            }
            if (hinted != null && parsed.frequency == FrequencyKind.ONCE_DAILY) draft = draft.copy(times = listOf(hinted), timesEdited = true)
            return draft
        }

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
