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
    /** The combined rotate-scan merge behind [label]: statuses, flags, disputes and evidence lines. Null for photo and manual entry. */
    val merged: MergedScan? = null,
) {
    /**
     * Disputed fields start blank/unset, so a dispute is open exactly while its field is still empty. Tapping a choice,
     * typing a value or picking a frequency all resolve it.
     */
    val openDisputes: List<LabelField>
        get() = merged?.disputed.orEmpty().filter { field ->
            when (field) {
                LabelField.NAME -> name.isBlank()
                LabelField.STRENGTH -> strength.isBlank()
                LabelField.DOSE -> doseText.isBlank()
                LabelField.FREQUENCY -> frequency == null
                LabelField.QUANTITY -> quantity.isBlank()
                else -> false
            }
        }

    /** Applies the patient's pick for a disputed field. [value] is the candidate's value (frequency candidates are [FrequencyKind]). */
    fun resolve(field: LabelField, value: Any, anchors: Anchors): EntryDraft = when (field) {
        LabelField.NAME -> copy(name = value.toString())
        LabelField.STRENGTH -> copy(strength = value.toString())
        LabelField.DOSE -> copy(doseText = value.toString())
        LabelField.QUANTITY -> copy(quantity = value.toString())
        LabelField.FREQUENCY -> withFrequency(value as FrequencyKind, anchors)
        else -> this
    }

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
    val frequencyUnreadable: Boolean
        get() = label != null && label.frequency == null && frequency == null && merged?.frequency?.status != FieldStatus.DISPUTED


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
        if (name.isBlank()) add(if (LabelField.NAME in openDisputes) "Your scan and the final check disagree on the medication name. Choose the one that matches your bottle." else "Enter the medication name.")
        openDisputes.filter { it != LabelField.NAME }.filter { it != LabelField.FREQUENCY }.forEach { add("Your two label reads disagree on ${disputeName(it)}. Choose the one that matches your bottle.") }
        when (frequency) {
            null -> add(if (LabelField.FREQUENCY in openDisputes) "Your two label reads disagree on how often. Choose the one that matches your bottle." else "Choose how often you take it.")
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

    /**
     * The prominent "weak reading" warning for the frequency section: set while the field still holds a value that rests on
     * a bare "daily" (a provisional reading). Once the patient picks something else, it is theirs and the warning goes.
     */
    val frequencyWarning: String?
        get() = merged?.frequency?.takeIf { it.flag == FieldFlag.NEEDS_CLOSER_LOOK && it.value == frequency }
            ?.let { it.note ?: "Check how often on your bottle." }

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

        /** Prefill from the combined rotate scan. Disputed fields stay empty until the patient picks; flags travel in [merged]. */
        fun fromMerged(merged: MergedScan, anchors: Anchors): EntryDraft =
            fromLabel(merged.toParsedLabel(), anchors).copy(form = merged.form.value.orEmpty(), merged = merged)

        fun disputeName(field: LabelField) = when (field) {
            LabelField.STRENGTH -> "the strength"
            LabelField.DOSE -> "the amount each time"
            LabelField.FREQUENCY -> "how often"
            LabelField.QUANTITY -> "the quantity"
            else -> field.name.lowercase()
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
