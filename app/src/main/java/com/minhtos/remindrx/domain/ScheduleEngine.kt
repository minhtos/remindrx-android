package com.minhtos.remindrx.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** Pure scheduling logic: directions + anchors + a time range in, dose instants out. */
object ScheduleEngine {
    const val WINDOW_DAYS = 7L

    /** Dose times of day, sorted: the patient's confirmed times, else derived from the anchors. */
    fun timesOfDay(directions: Directions, anchors: Anchors): List<Int> =
        directions.timesOfDay.ifEmpty { anchors.suggest(directions.frequency, directions.mealRelation) }
            .distinct().sorted()

    /** Whether any dose falls on [date]. Nothing before [Directions.boundsStart]. */
    fun isDoseDay(directions: Directions, date: LocalDate): Boolean {
        if (date.isBefore(directions.boundsStart)) return false
        return when (directions.frequency) {
            FrequencyKind.ONCE_WEEKLY -> date.dayOfWeek == directions.dayOfWeek
            FrequencyKind.EVERY_OTHER_DAY -> ChronoUnit.DAYS.between(directions.boundsStart, date) % 2 == 0L
            else -> true
        }
    }

    /** Dose instants in the half-open range [from, to), ascending. */
    fun dosesBetween(
        directions: Directions,
        anchors: Anchors,
        zone: ZoneId,
        from: Instant,
        to: Instant,
    ): List<Instant> {
        if (!from.isBefore(to)) return emptyList()
        val times = timesOfDay(directions, anchors)
        val first = from.atZone(zone).toLocalDate().minusDays(1)
        val last = to.atZone(zone).toLocalDate().plusDays(1)
        val out = ArrayList<Instant>()
        var date = first
        while (!date.isAfter(last)) {
            if (isDoseDay(directions, date)) {
                for (minute in times) {
                    val at = ZonedDateTime.of(date, LocalTime.of(minute / 60, minute % 60), zone).toInstant()
                    if (!at.isBefore(from) && at.isBefore(to)) out += at
                }
            }
            date = date.plusDays(1)
        }
        return out.sorted()
    }

    /** The rolling window the alarm layer keeps scheduled: [start, start + 7 calendar days). */
    fun rollingWindow(directions: Directions, anchors: Anchors, zone: ZoneId, start: Instant): List<Instant> =
        dosesBetween(directions, anchors, zone, start, start.atZone(zone).plusDays(WINDOW_DAYS).toInstant())

    /** Doses on one local calendar day. */
    fun dosesOn(directions: Directions, anchors: Anchors, zone: ZoneId, date: LocalDate): List<Instant> =
        dosesBetween(
            directions, anchors, zone,
            date.atStartOfDay(zone).toInstant(),
            date.plusDays(1).atStartOfDay(zone).toInstant(),
        )
}

/** A dose's display state, from its recorded events. */
enum class DoseState { UPCOMING, TAKEN, SNOOZED, SKIPPED, MISSED }

data class RecordedEvent(val status: DoseStatus, val actedAt: Instant)

object DoseStateResolver {
    /** An unanswered dose becomes MISSED this long after its scheduled time. */
    val MISSED_AFTER: Duration = Duration.ofHours(2)

    fun resolve(doseAt: Instant, now: Instant, events: List<RecordedEvent>): DoseState {
        val latest = events.maxByOrNull { it.actedAt }
        return when (latest?.status) {
            DoseStatus.TAKEN -> DoseState.TAKEN
            DoseStatus.SKIPPED -> DoseState.SKIPPED
            DoseStatus.MISSED -> DoseState.MISSED
            DoseStatus.SNOOZED ->
                if (now >= doseAt.plus(MISSED_AFTER)) DoseState.MISSED else DoseState.SNOOZED
            null -> if (now >= doseAt.plus(MISSED_AFTER)) DoseState.MISSED else DoseState.UPCOMING
        }
    }
}
