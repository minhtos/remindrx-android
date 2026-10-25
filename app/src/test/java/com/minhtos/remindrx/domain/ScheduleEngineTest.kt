package com.minhtos.remindrx.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleEngineTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val anchors = Anchors()
    private val monday = LocalDate.of(2026, 10, 26) // a Monday

    private fun dir(f: FrequencyKind, rel: MealRelation = MealRelation.NONE, start: LocalDate = monday, dow: DayOfWeek? = null) =
        Directions(frequency = f, mealRelation = rel, dayOfWeek = dow, boundsStart = start)

    private fun at(date: LocalDate, minute: Int): Instant =
        ZonedDateTime.of(date, java.time.LocalTime.of(minute / 60, minute % 60), zone).toInstant()

    private fun dayStart(date: LocalDate) = date.atStartOfDay(zone).toInstant()

    // ---- anchor mapping ----

    @Test fun defaultAnchorsMatchSpec() {
        assertEquals(7 * 60, anchors.wake)
        assertEquals(8 * 60, anchors.breakfast)
        assertEquals(12 * 60 + 30, anchors.lunch)
        assertEquals(18 * 60, anchors.dinner)
        assertEquals(22 * 60 + 30, anchors.bedtime)
    }

    @Test fun onceDailyIsBreakfast() =
        assertEquals(listOf(480), anchors.suggest(FrequencyKind.ONCE_DAILY, MealRelation.NONE))

    @Test fun twiceDailyIsBreakfastAndDinner() =
        assertEquals(listOf(480, 1080), anchors.suggest(FrequencyKind.TWICE_DAILY, MealRelation.NONE))

    @Test fun threeTimesIsMeals() =
        assertEquals(listOf(480, 750, 1080), anchors.suggest(FrequencyKind.THREE_TIMES_DAILY, MealRelation.NONE))

    @Test fun fourTimesUnrelatedToMealsStartsAtWakeEndsAtBedtime() =
        assertEquals(listOf(420, 750, 1080, 1350), anchors.suggest(FrequencyKind.FOUR_TIMES_DAILY, MealRelation.NONE))

    @Test fun fourTimesWithMealsUsesBreakfastAndKeepsBedtimeUnshifted() =
        assertEquals(
            listOf(510, 780, 1110, 1350),
            anchors.suggest(FrequencyKind.FOUR_TIMES_DAILY, MealRelation.AFTER_MEAL),
        )

    @Test fun beforeMealShiftsThirtyMinutesEarlier() =
        assertEquals(listOf(450, 1050), anchors.suggest(FrequencyKind.TWICE_DAILY, MealRelation.BEFORE_MEAL))

    @Test fun withFoodDoesNotShift() =
        assertEquals(listOf(480, 1080), anchors.suggest(FrequencyKind.TWICE_DAILY, MealRelation.WITH_FOOD))

    @Test fun customAnchorsAreUsed() {
        val a = Anchors(breakfast = 6 * 60 + 15)
        assertEquals(listOf(375), a.suggest(FrequencyKind.ONCE_DAILY, MealRelation.NONE))
    }

    @Test fun confirmedTimesOverrideAnchors() {
        val d = dir(FrequencyKind.TWICE_DAILY).copy(timesOfDay = listOf(1200, 540))
        assertEquals(listOf(540, 1200), ScheduleEngine.timesOfDay(d, anchors))
    }

    @Test fun emptyTimesFallBackToAnchors() =
        assertEquals(listOf(480, 1080), ScheduleEngine.timesOfDay(dir(FrequencyKind.TWICE_DAILY), anchors))

    // ---- daily frequencies over a day ----

    @Test fun bidProducesTwoDosesOnADay() {
        val doses = ScheduleEngine.dosesOn(dir(FrequencyKind.TWICE_DAILY), anchors, zone, monday)
        assertEquals(listOf(at(monday, 480), at(monday, 1080)), doses)
    }

    @Test fun qidProducesFourDosesOnADay() {
        val doses = ScheduleEngine.dosesOn(dir(FrequencyKind.FOUR_TIMES_DAILY), anchors, zone, monday)
        assertEquals(4, doses.size)
    }

    // ---- weekly ----

    @Test fun weeklyOnlyFallsOnChosenWeekday() {
        val d = dir(FrequencyKind.ONCE_WEEKLY, dow = DayOfWeek.WEDNESDAY)
        val doses = ScheduleEngine.dosesBetween(d, anchors, zone, dayStart(monday), dayStart(monday.plusDays(14)))
        assertEquals(listOf(at(monday.plusDays(2), 480), at(monday.plusDays(9), 480)), doses)
        assertTrue(doses.all { it.atZone(zone).dayOfWeek == DayOfWeek.WEDNESDAY })
    }

    @Test fun weeklyWindowOfSevenDaysHasExactlyOneDose() {
        val d = dir(FrequencyKind.ONCE_WEEKLY, dow = DayOfWeek.SUNDAY)
        assertEquals(1, ScheduleEngine.rollingWindow(d, anchors, zone, dayStart(monday)).size)
    }

    @Test fun weeklyStartingMidWeekWaitsForTheWeekday() {
        val d = dir(FrequencyKind.ONCE_WEEKLY, start = monday.plusDays(3), dow = DayOfWeek.MONDAY) // start Thu
        // Start is Thursday: the week-one Monday is skipped; the 7-day window from Monday has no dose yet.
        assertTrue(ScheduleEngine.rollingWindow(d, anchors, zone, dayStart(monday)).isEmpty())
        val doses = ScheduleEngine.dosesBetween(d, anchors, zone, dayStart(monday), dayStart(monday.plusDays(14)))
        assertEquals(listOf(at(monday.plusDays(7), 480)), doses)
    }

    // ---- every other day ----

    @Test fun qodParityFollowsStoredStartDate() {
        val d = dir(FrequencyKind.EVERY_OTHER_DAY)
        val days = (0L..6L).map { monday.plusDays(it) }
        val withDose = days.filter { ScheduleEngine.isDoseDay(d, it) }
        assertEquals(listOf(0L, 2L, 4L, 6L).map { monday.plusDays(it) }, withDose)
    }

    @Test fun qodParityHoldsWhenWindowStartsOnAnOffDay() {
        val d = dir(FrequencyKind.EVERY_OTHER_DAY)
        // Window begins on day 1 (an off day) and must still hit days 2, 4, 6.
        val doses = ScheduleEngine.rollingWindow(d, anchors, zone, dayStart(monday.plusDays(1)))
        assertEquals(listOf(2L, 4L, 6L).map { at(monday.plusDays(it), 480) }, doses)
    }

    @Test fun qodParityHoldsAfterManyWeeks() {
        val d = dir(FrequencyKind.EVERY_OTHER_DAY)
        assertTrue(ScheduleEngine.isDoseDay(d, monday.plusDays(100)))
        assertFalse(ScheduleEngine.isDoseDay(d, monday.plusDays(101)))
    }

    @Test fun qodStartingTomorrowHasNoDoseToday() {
        val d = dir(FrequencyKind.EVERY_OTHER_DAY, start = monday.plusDays(1))
        assertTrue(ScheduleEngine.dosesOn(d, anchors, zone, monday).isEmpty())
        assertEquals(1, ScheduleEngine.dosesOn(d, anchors, zone, monday.plusDays(1)).size)
        assertTrue(ScheduleEngine.dosesOn(d, anchors, zone, monday.plusDays(2)).isEmpty())
    }

    // ---- window boundaries ----

    @Test fun rollingWindowIsSevenDaysOfOnceDailyDoses() {
        val doses = ScheduleEngine.rollingWindow(dir(FrequencyKind.ONCE_DAILY), anchors, zone, dayStart(monday))
        assertEquals(7, doses.size)
        assertEquals(at(monday, 480), doses.first())
        assertEquals(at(monday.plusDays(6), 480), doses.last())
    }

    @Test fun windowStartIsInclusive() {
        val start = at(monday, 480)
        val doses = ScheduleEngine.rollingWindow(dir(FrequencyKind.ONCE_DAILY), anchors, zone, start)
        assertEquals(start, doses.first())
    }

    @Test fun windowEndIsExclusive() {
        val start = at(monday, 480)
        val doses = ScheduleEngine.rollingWindow(dir(FrequencyKind.ONCE_DAILY), anchors, zone, start)
        // Day 7 at 8:00 is exactly start + 7 days and must be excluded.
        assertEquals(7, doses.size)
        assertEquals(at(monday.plusDays(6), 480), doses.last())
    }

    @Test fun windowStartingAfterTodaysDoseSkipsIt() {
        val start = at(monday, 481)
        val doses = ScheduleEngine.rollingWindow(dir(FrequencyKind.ONCE_DAILY), anchors, zone, start)
        assertEquals(at(monday.plusDays(1), 480), doses.first())
        assertEquals(7, doses.size)
    }

    @Test fun nothingBeforeBoundsStart() {
        val d = dir(FrequencyKind.ONCE_DAILY, start = monday.plusDays(3))
        val doses = ScheduleEngine.rollingWindow(d, anchors, zone, dayStart(monday))
        assertEquals(at(monday.plusDays(3), 480), doses.first())
        assertEquals(4, doses.size)
    }

    @Test fun emptyOrReversedRangeYieldsNothing() {
        val t = dayStart(monday)
        assertTrue(ScheduleEngine.dosesBetween(dir(FrequencyKind.ONCE_DAILY), anchors, zone, t, t).isEmpty())
        assertTrue(ScheduleEngine.dosesBetween(dir(FrequencyKind.ONCE_DAILY), anchors, zone, t.plusSeconds(60), t).isEmpty())
    }

    @Test fun dosesAreSortedAscending() {
        val d = dir(FrequencyKind.THREE_TIMES_DAILY).copy(timesOfDay = listOf(1080, 480, 750))
        val doses = ScheduleEngine.rollingWindow(d, anchors, zone, dayStart(monday))
        assertEquals(doses.sorted(), doses)
        assertEquals(21, doses.size)
    }

    // ---- time zones / DST ----

    @Test fun dstSpringForwardKeepsLocalClockTime() {
        val springDay = LocalDate.of(2026, 3, 8) // US spring forward
        val doses = ScheduleEngine.dosesOn(dir(FrequencyKind.ONCE_DAILY, start = springDay), anchors, zone, springDay)
        assertEquals(8, doses.single().atZone(zone).hour)
    }

    @Test fun dstFallBackDayStillHasOneDosePerSlot() {
        val fallDay = LocalDate.of(2026, 11, 1)
        val doses = ScheduleEngine.dosesOn(dir(FrequencyKind.TWICE_DAILY, start = fallDay), anchors, zone, fallDay)
        assertEquals(2, doses.size)
    }

    @Test fun dstWindowSpansTwentyFiveHourDayWithoutLosingADose() {
        val start = LocalDate.of(2026, 10, 31)
        val doses = ScheduleEngine.rollingWindow(dir(FrequencyKind.ONCE_DAILY, start = start), anchors, zone, dayStart(start))
        assertEquals(7, doses.size)
        assertTrue(doses.all { it.atZone(zone).hour == 8 })
    }

    @Test fun timeZoneChangesLocalMeaning() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val d = dir(FrequencyKind.ONCE_DAILY)
        val a = ScheduleEngine.dosesOn(d, anchors, zone, monday).single()
        val b = ScheduleEngine.dosesOn(d, anchors, tokyo, monday).single()
        assertTrue(a != b)
        assertEquals(8, b.atZone(tokyo).hour)
    }

    // ---- dose state ----

    private val doseAt = at(monday, 480)

    @Test fun beforeDoseIsUpcoming() =
        assertEquals(DoseState.UPCOMING, DoseStateResolver.resolve(doseAt, doseAt.minusSeconds(60), emptyList()))

    @Test fun justAfterDoseStillUpcomingUntilMissedWindow() =
        assertEquals(DoseState.UPCOMING, DoseStateResolver.resolve(doseAt, doseAt.plusSeconds(3600), emptyList()))

    @Test fun unansweredAfterTwoHoursIsMissed() =
        assertEquals(DoseState.MISSED, DoseStateResolver.resolve(doseAt, doseAt.plusSeconds(7200), emptyList()))

    @Test fun takenAndSkippedStick() {
        val later = doseAt.plusSeconds(86400)
        assertEquals(DoseState.TAKEN, DoseStateResolver.resolve(doseAt, later, listOf(RecordedEvent(DoseStatus.TAKEN, doseAt.plusSeconds(10)))))
        assertEquals(DoseState.SKIPPED, DoseStateResolver.resolve(doseAt, later, listOf(RecordedEvent(DoseStatus.SKIPPED, doseAt.plusSeconds(10)))))
    }

    @Test fun snoozedThenTakenIsTaken() {
        val events = listOf(
            RecordedEvent(DoseStatus.SNOOZED, doseAt.plusSeconds(10)),
            RecordedEvent(DoseStatus.TAKEN, doseAt.plusSeconds(900)),
        )
        assertEquals(DoseState.TAKEN, DoseStateResolver.resolve(doseAt, doseAt.plusSeconds(1000), events))
    }

    @Test fun snoozedShowsSnoozedThenMissed() {
        val events = listOf(RecordedEvent(DoseStatus.SNOOZED, doseAt.plusSeconds(10)))
        assertEquals(DoseState.SNOOZED, DoseStateResolver.resolve(doseAt, doseAt.plusSeconds(600), events))
        assertEquals(DoseState.MISSED, DoseStateResolver.resolve(doseAt, doseAt.plusSeconds(7300), events))
    }
}
