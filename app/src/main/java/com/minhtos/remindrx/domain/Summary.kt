package com.minhtos.remindrx.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Patient-facing wording for directions. Shared by the confirm screen, medication detail and notifications. */
object Summary {
    fun clock(minute: Int, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("h:mm a", locale).format(LocalTime.of(minute / 60, minute % 60))

    fun frequencyLabel(f: FrequencyKind): String = when (f) {
        FrequencyKind.ONCE_DAILY -> "Once daily"
        FrequencyKind.TWICE_DAILY -> "Twice daily"
        FrequencyKind.THREE_TIMES_DAILY -> "Three times daily"
        FrequencyKind.FOUR_TIMES_DAILY -> "Four times daily"
        FrequencyKind.ONCE_WEEKLY -> "Once weekly"
        FrequencyKind.EVERY_OTHER_DAY -> "Every other day"
    }

    fun mealLabel(m: MealRelation): String = when (m) {
        MealRelation.NONE -> "No meal relation"
        MealRelation.BEFORE_MEAL -> "Before a meal"
        MealRelation.WITH_FOOD -> "With food"
        MealRelation.AFTER_MEAL -> "After a meal"
    }

    fun weekday(d: DayOfWeek, locale: Locale = Locale.getDefault()): String = d.getDisplayName(TextStyle.FULL, locale)

    /** Which days the doses fall on, relative to [today]. */
    fun days(d: Directions, today: LocalDate, locale: Locale = Locale.getDefault()): String = when (d.frequency) {
        FrequencyKind.ONCE_WEEKLY -> "Every ${d.dayOfWeek?.let { weekday(it, locale) }}"
        FrequencyKind.EVERY_OTHER_DAY -> {
            val start = when (d.boundsStart) {
                today -> "today"
                today.plusDays(1) -> "tomorrow"
                else -> DateTimeFormatter.ofPattern("MMM d", locale).format(d.boundsStart)
            }
            "Every other day, starting $start"
        }
        else -> "Every day"
    }

    fun times(d: Directions, anchors: Anchors, locale: Locale = Locale.getDefault()): String =
        ScheduleEngine.timesOfDay(d, anchors).joinToString(", ") { clock(it, locale) }

    /** "Metoprolol 50 mg — take 1 tablet"; never invents a dose amount the patient did not enter. */
    fun notificationText(med: MedicationInfo, d: Directions): String {
        val action = d.doseText?.let { "take $it" } ?: "time for your dose"
        return "${med.displayName} — $action"
    }
}
