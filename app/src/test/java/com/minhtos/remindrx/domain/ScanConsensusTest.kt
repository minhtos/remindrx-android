package com.minhtos.remindrx.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanConsensusTest {
    private fun ScanConsensus.frame(parsed: ParsedLabel, text: String = "frame") = add(text, parsed)

    private val full = ParsedLabel(
        name = "Examplamine", strength = "50 mg", doseText = "1 tablet",
        frequency = FrequencyKind.ONCE_DAILY, mealRelation = MealRelation.WITH_FOOD, quantity = 30,
    )

    @Test fun emptyConsensusIsAllNull() {
        val r = ScanConsensus().result()
        assertEquals(ParsedLabel(), r.parsed)
        assertEquals(0, r.acceptedFrames)
        assertNull(r.bestFrameText)
        assertFalse(r.coreStable)
        assertTrue(r.fields.values.all { it.votes == 0 && !it.stable })
    }

    @Test fun modeWinsPerField() {
        val c = ScanConsensus()
        c.frame(full)
        c.frame(full.copy(strength = "500 mg", quantity = 60))
        c.frame(full)
        val r = c.result()
        assertEquals("50 mg", r.parsed.strength)
        assertEquals(30, r.parsed.quantity)
        assertEquals(2, r.vote(ConsensusField.STRENGTH).votes)
        assertEquals(3, r.vote(ConsensusField.STRENGTH).frames)
    }

    @Test fun noneNeverOutvotesRealMealRelation() {
        val c = ScanConsensus()
        c.frame(full)
        repeat(5) { c.frame(full.copy(mealRelation = MealRelation.NONE)) }
        val r = c.result()
        assertEquals(MealRelation.WITH_FOOD, r.parsed.mealRelation)
        assertEquals(1, r.vote(ConsensusField.MEAL_RELATION).votes)
    }

    @Test fun allNoneStaysNone() {
        val c = ScanConsensus()
        repeat(3) { c.frame(full.copy(mealRelation = MealRelation.NONE)) }
        assertEquals(MealRelation.NONE, c.result().parsed.mealRelation)
        assertEquals(0, c.result().vote(ConsensusField.MEAL_RELATION).votes)
    }

    @Test fun nullFrequenciesAreIgnoredNotCounted() {
        val c = ScanConsensus()
        c.frame(full)
        repeat(4) { c.frame(full.copy(frequency = null)) }
        val r = c.result()
        assertEquals(FrequencyKind.ONCE_DAILY, r.parsed.frequency)
        assertEquals(1, r.vote(ConsensusField.FREQUENCY).votes)
    }

    @Test fun neverFrequencyWhenNoFrameHasOne() {
        val c = ScanConsensus()
        repeat(3) { c.frame(full.copy(frequency = null)) }
        assertNull(c.result().parsed.frequency)
    }

    @Test fun tieGoesToMostRecentFrame() {
        val c = ScanConsensus()
        c.frame(full.copy(strength = "50 mg"))
        c.frame(full.copy(strength = "100 mg"))
        assertEquals("100 mg", c.result().parsed.strength)
        c.frame(full.copy(strength = "50 mg"))
        c.frame(full.copy(strength = "100 mg"))
        c.frame(full.copy(strength = "50 mg"))
        c.frame(full.copy(strength = "100 mg"))
        assertEquals("100 mg", c.result().parsed.strength)
        c.frame(full.copy(strength = "50 mg"))
        // 4 vs 3 now; 50 mg leads outright.
        assertEquals("50 mg", c.result().parsed.strength)
    }

    @Test fun nameVotesOnNormalizedFormAndShowsMostFrequentCasing() {
        val c = ScanConsensus()
        c.frame(full.copy(name = "EXAMPLAMINE"))
        c.frame(full.copy(name = "Examplamine"))
        c.frame(full.copy(name = "examplamine  "))
        c.frame(full.copy(name = "Example   amine"))
        c.frame(full.copy(name = "Examplamine"))
        val r = c.result()
        assertEquals("Examplamine", r.parsed.name)
        assertEquals(4, r.vote(ConsensusField.NAME).votes)
    }

    @Test fun stableOnlyAfterTenConsecutiveAgreeingFrames() {
        val c = ScanConsensus()
        repeat(9) { c.frame(full) }
        assertFalse(c.result().vote(ConsensusField.NAME).stable)
        assertFalse(c.result().coreStable)
        c.frame(full)
        assertTrue(c.result().vote(ConsensusField.NAME).stable)
        assertTrue(c.result().coreStable)
    }

    @Test fun winnerChangeResetsThatFieldsStreakOnly() {
        val c = ScanConsensus()
        repeat(10) { c.frame(full) }
        assertTrue(c.result().vote(ConsensusField.STRENGTH).stable)
        repeat(10) { c.frame(full.copy(strength = "100 mg")) } // 10-10 tie, latest wins: flips on the last frame
        assertEquals("100 mg", c.result().parsed.strength)
        assertFalse(c.result().vote(ConsensusField.STRENGTH).stable)
        assertTrue(c.result().vote(ConsensusField.NAME).stable)
    }

    @Test fun bestFrameTextIsFrameAgreeingOnMostFields() {
        val c = ScanConsensus()
        c.add("good", full)
        c.add("partial", full.copy(strength = "999 mg", quantity = 1))
        c.add("good2", full)
        c.add("partial2", full.copy(name = "Other"))
        assertEquals("good2", c.result().bestFrameText)
    }

    @Test fun bestFrameTieGoesToMostRecent() {
        val c = ScanConsensus()
        c.add("first", full)
        c.add("second", full)
        assertEquals("second", c.result().bestFrameText)
    }

    @Test fun parsesTextThroughRealParserByDefault() {
        val c = ScanConsensus()
        c.add("EXAMPLAMINE 50 MG TABLET\nTake 1 tablet by mouth twice daily with food\nQty: 60")
        val r = c.result()
        assertEquals(FrequencyKind.TWICE_DAILY, r.parsed.frequency)
        assertEquals(MealRelation.WITH_FOOD, r.parsed.mealRelation)
        assertEquals(1, r.acceptedFrames)
    }
}
