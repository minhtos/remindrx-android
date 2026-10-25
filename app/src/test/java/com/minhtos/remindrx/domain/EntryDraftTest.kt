package com.minhtos.remindrx.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryDraftTest {
    private val anchors = Anchors()
    private val today = LocalDate.of(2026, 10, 26)

    @Test fun newDraftHasNoFrequencyAndCannotContinue() {
        val d = EntryDraft(name = "Metoprolol")
        assertNull(d.frequency)
        assertFalse(d.canContinue)
        assertTrue(d.problems().any { it.contains("how often") })
    }

    @Test fun blankNameBlocks() {
        val d = EntryDraft().withFrequency(FrequencyKind.ONCE_DAILY, anchors)
        assertFalse(d.canContinue)
    }

    @Test fun pickingFrequencyDerivesTimes() {
        val d = EntryDraft(name = "A").withFrequency(FrequencyKind.THREE_TIMES_DAILY, anchors)
        assertEquals(listOf(480, 750, 1080), d.times)
        assertTrue(d.canContinue)
    }

    @Test fun weeklyNeedsAWeekday() {
        val d = EntryDraft(name = "A").withFrequency(FrequencyKind.ONCE_WEEKLY, anchors)
        assertFalse(d.canContinue)
        assertTrue(d.copy(weekday = DayOfWeek.FRIDAY).canContinue)
    }

    @Test fun everyOtherDayNeedsAStartChoice() {
        val d = EntryDraft(name = "A").withFrequency(FrequencyKind.EVERY_OTHER_DAY, anchors)
        assertFalse(d.canContinue)
        assertTrue(d.copy(startDay = StartDay.TODAY).canContinue)
    }

    @Test fun switchingFrequencyClearsStaleWeekdayAndStart() {
        val d = EntryDraft(name = "A", weekday = DayOfWeek.FRIDAY, startDay = StartDay.TOMORROW)
            .withFrequency(FrequencyKind.ONCE_DAILY, anchors)
        assertNull(d.weekday)
        assertNull(d.startDay)
    }

    @Test fun mealRelationRederivesUnlessTimesEdited() {
        val base = EntryDraft(name = "A").withFrequency(FrequencyKind.ONCE_DAILY, anchors)
        assertEquals(listOf(450), base.withMealRelation(MealRelation.BEFORE_MEAL, anchors).times)
        val edited = base.withTime(0, 600).withMealRelation(MealRelation.BEFORE_MEAL, anchors)
        assertEquals(listOf(600), edited.times)
    }

    @Test fun duplicateTimesBlock() {
        val d = EntryDraft(name = "A").withFrequency(FrequencyKind.TWICE_DAILY, anchors).withTime(1, 480)
        assertFalse(d.canContinue)
    }

    @Test fun badQuantityBlocksButBlankIsFine() {
        val ok = EntryDraft(name = "A").withFrequency(FrequencyKind.ONCE_DAILY, anchors)
        assertTrue(ok.copy(quantity = "").canContinue)
        assertTrue(ok.copy(quantity = "30").canContinue)
        assertFalse(ok.copy(quantity = "abc").canContinue)
        assertFalse(ok.copy(quantity = "0").canContinue)
    }

    @Test fun qodTomorrowStartsTomorrow() {
        val d = EntryDraft(name = "A", startDay = StartDay.TOMORROW).withFrequency(FrequencyKind.EVERY_OTHER_DAY, anchors)
            .copy(startDay = StartDay.TOMORROW)
        assertEquals(today.plusDays(1), d.toDirections(today).boundsStart)
        assertEquals(today, d.copy(startDay = StartDay.TODAY).toDirections(today).boundsStart)
    }

    @Test fun directionsCarryConfirmedTimesAndDoseText() {
        val d = EntryDraft(name = "A", doseText = " 1 tablet ").withFrequency(FrequencyKind.TWICE_DAILY, anchors)
        val dir = d.toDirections(today)
        assertEquals(listOf(480, 1080), dir.timesOfDay)
        assertEquals("1 tablet", dir.doseText)
    }

    @Test fun editRoundTripPreservesFields() {
        val med = MedicationInfo("Metoprolol", "50 mg", "tablet")
        val dir = Directions(FrequencyKind.EVERY_OTHER_DAY, MealRelation.WITH_FOOD, listOf(500), null, today.plusDays(1), "1 tablet")
        val d = EntryDraft.from(med, dir, DispenseInfo(30.0, today), today)
        assertEquals("Metoprolol", d.name)
        assertEquals(StartDay.TOMORROW, d.startDay)
        assertEquals("30", d.quantity)
        assertEquals(today, d.fillDate)
        assertEquals(dir, d.toDirections(today))
    }

    // ---- wording ----

    @Test fun notificationTextWithDoseText() {
        val med = MedicationInfo("Metoprolol", "50 mg")
        val d = Directions(FrequencyKind.ONCE_DAILY, boundsStart = today, doseText = "1 tablet")
        assertEquals("Metoprolol 50 mg — take 1 tablet", Summary.notificationText(med, d))
    }

    @Test fun notificationTextNeverInventsADose() {
        val d = Directions(FrequencyKind.ONCE_DAILY, boundsStart = today)
        assertEquals("Metoprolol — time for your dose", Summary.notificationText(MedicationInfo("Metoprolol"), d))
    }

    @Test fun daysWording() {
        val us = Locale.US
        assertEquals("Every day", Summary.days(Directions(FrequencyKind.TWICE_DAILY, boundsStart = today), today, us))
        assertEquals(
            "Every Friday",
            Summary.days(Directions(FrequencyKind.ONCE_WEEKLY, dayOfWeek = DayOfWeek.FRIDAY, boundsStart = today), today, us),
        )
        assertEquals(
            "Every other day, starting tomorrow",
            Summary.days(Directions(FrequencyKind.EVERY_OTHER_DAY, boundsStart = today.plusDays(1)), today, us),
        )
    }

    @Test fun clockFormat() {
        assertEquals("12:30 PM", Summary.clock(750, Locale.US))
        assertEquals("10:30 PM", Summary.clock(1350, Locale.US))
    }
}
