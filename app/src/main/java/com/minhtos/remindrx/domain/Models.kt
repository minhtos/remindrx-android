package com.minhtos.remindrx.domain

import java.time.DayOfWeek
import java.time.LocalDate

/** Pure domain types. No Android dependencies; the Room entities in `data/` map onto these. */

enum class FrequencyKind { ONCE_DAILY, TWICE_DAILY, THREE_TIMES_DAILY, FOUR_TIMES_DAILY, ONCE_WEEKLY, EVERY_OTHER_DAY }

enum class MealRelation { NONE, BEFORE_MEAL, WITH_FOOD, AFTER_MEAL }

/** FHIR MedicationRequest.status subset: only ACTIVE requests schedule alarms. */
enum class RequestStatus { DRAFT, ACTIVE, STOPPED }

/** FHIR MedicationAdministration outcome. MISSED is derived for display, never written by a receiver. */
enum class DoseStatus { TAKEN, SNOOZED, SKIPPED, MISSED }

/** Minutes after midnight for the five daily anchors (iOS `MealTimes`; bedtime default is 22:30 here). */
data class Anchors(
    val wake: Int = 7 * 60,
    val breakfast: Int = 8 * 60,
    val lunch: Int = 12 * 60 + 30,
    val dinner: Int = 18 * 60,
    val bedtime: Int = 22 * 60 + 30,
) {
    companion object {
        const val BEFORE_MEAL_OFFSET = -30
        const val AFTER_MEAL_OFFSET = 30
    }

    /**
     * Suggested dose times (minutes after midnight, sorted) for a frequency and meal relation.
     * Meal-anchored times shift 30 minutes for before/after a meal; wake and bedtime never shift.
     */
    fun suggest(frequency: FrequencyKind, relation: MealRelation): List<Int> {
        val offset = when (relation) {
            MealRelation.BEFORE_MEAL -> BEFORE_MEAL_OFFSET
            MealRelation.AFTER_MEAL -> AFTER_MEAL_OFFSET
            MealRelation.NONE, MealRelation.WITH_FOOD -> 0
        }
        val b = breakfast + offset
        val l = lunch + offset
        val d = dinner + offset
        return when (frequency) {
            FrequencyKind.ONCE_DAILY, FrequencyKind.ONCE_WEEKLY, FrequencyKind.EVERY_OTHER_DAY -> listOf(b)
            FrequencyKind.TWICE_DAILY -> listOf(b, d)
            FrequencyKind.THREE_TIMES_DAILY -> listOf(b, l, d)
            // Unrelated to meals the first dose is wake-up; tied to meals it is breakfast.
            FrequencyKind.FOUR_TIMES_DAILY ->
                listOf(if (relation == MealRelation.NONE) wake else b, l, d, bedtime)
        }.map { it.coerceIn(0, 24 * 60 - 1) }.distinct().sorted()
    }
}

/**
 * Mirrors MedicationRequest.dosageInstruction (timing + text). [timesOfDay] are the times the patient
 * confirmed; when empty the engine derives them from the anchors.
 * [boundsStart] is the timing.repeat.boundsPeriod.start date, and the parity anchor for every-other-day.
 */
data class Directions(
    val frequency: FrequencyKind,
    val mealRelation: MealRelation = MealRelation.NONE,
    val timesOfDay: List<Int> = emptyList(),
    val dayOfWeek: DayOfWeek? = null,
    val boundsStart: LocalDate,
    val doseText: String? = null,
)
