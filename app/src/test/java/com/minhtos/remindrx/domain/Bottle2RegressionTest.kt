package com.minhtos.remindrx.domain

import org.junit.Test

/**
 * Device bottle #2 (Kelsey Pharmacy, 2026-10-30), sanitized: prenatal vitamins "28-0.8 mg" read frequency, amount and form
 * but the name fell back to a "Vitamins" fragment, a strength component was dropped, and "#100" quantity came home empty.
 *
 * The shipped asset holds no prenatal vitamins (the NDC Directory files them under "unapproved drug other", which the
 * generator excludes; no 28 mg / 0.8 mg product exists there), so these tests run against the real asset PLUS one
 * synthetic Prenatal Vitamins [28 mg, 0.8 mg] entry. They prove the pipeline; they do not prove the asset covers the bottle.
 */
class Bottle2RegressionTest {
    private val prenatal = DrugEntry(
        "Prenatal Vitamins", emptyList(), 28.0, "mg", "tablet", listOf("99999001"),
        listOf(StrengthComponent(28.0, "mg"), StrengthComponent(0.8, "mg")),
    )
    private val matcher by lazy { DrugMatcher(DrugDatabase(RealDrugs.db.entries + prenatal)) }

    private val sig = "TAKE ONE TABLET BY MOUTH ONCE DAILY"
    private val fragmentFrames = listOf(
        "L VITAMINS 28-0.8MG TABS\n#100\n$sig",
        "Kelsey Pharmacy\n(555) 555-0100\nL VITAMINS 28-0.8MG TABS\n#100",
        "$sig\nDOE, JANE",
        "VITAMINS 28-0.8MG TABS\n#100\nDISCARD AFTER 08/28/27",
    )
    private val fullNameFrames = listOf(
        "PRENATAL VITAMINS 28-0.8MG TABS\n#100\n$sig",
        "Kelsey Pharmacy\nPRENATAL VITAMINS 28-0.8MG TABS\n#100",
        "$sig\nDOE, JANE",
        "PRENATAL VITAMINS 28-0.8MG\n#100\nDISCARD AFTER 08/28/27",
    )

    private fun session(frames: List<String>) = LiveSession(matcher).also { it.frames(frames + frames + frames + frames) }

    @Test fun `fragment name still reaches Prenatal Vitamins as a flagged or better match with both components, quantity and QD`() {
        val s = session(fragmentFrames)
        val merged = s.done(null)
        println("BOTTLE2 fragment: name=${merged.name.value} ${merged.name.status} ${merged.name.sources} match=${merged.match.confidence} agg=${"%.3f".format(merged.match.score)} margin=${"%.3f".format(merged.match.margin)}")
        assertEquals("Prenatal Vitamins", merged.name.value)
        assertTrue(merged.name.status == FieldStatus.FLAGGED || merged.name.status == FieldStatus.CLEAN, "leader-flagged at minimum: ${merged.name.status}")
        if (merged.name.status == FieldStatus.FLAGGED) assertEquals(FieldFlag.CHECK_CAREFULLY, merged.name.flag)
        assertEquals("28-0.8 mg", merged.strength.value, "both components, the label's own string")
        assertEquals(100, merged.quantity.value)
        assertEquals(FrequencyKind.ONCE_DAILY, merged.frequency.value)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, merged.frequency.tier)
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
        assertTrue(merged.disputed.isEmpty(), merged.disputed.toString())
    }

    @Test fun `a lone VITAMINS fragment alone is never crowned over the asset without its strength`() {
        val m = matcher.matchFragments(listOf("VITAMINS", "L VITAMINS"))
        println("BOTTLE2 vitamins-only no strength: ${m.confidence} leader=${m.leader?.name} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)}")
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `the full name with both components matches at the strongest tier`() {
        val s = session(fullNameFrames)
        val merged = s.done(null)
        println("BOTTLE2 full-name: name=${merged.name.value} ${merged.name.status} ${merged.name.sources} match=${merged.match.confidence} agg=${"%.3f".format(merged.match.score)} margin=${"%.3f".format(merged.match.margin)} snapshot=${s.locks.state().snapshot?.tier}")
        assertEquals(MatchConfidence.CONFIDENT, merged.match.confidence, "exact name tokens + exact component set: share, margin and aggregate all clear their gates")
        assertEquals("Prenatal Vitamins", merged.name.value)
        assertEquals(FieldStatus.CLEAN, merged.name.status)
        assertEquals("28-0.8 mg", merged.strength.value)
        assertEquals(100, merged.quantity.value)
        assertEquals(FrequencyKind.ONCE_DAILY, merged.frequency.value)
        assertTrue(merged.disputed.isEmpty(), merged.disputed.toString())
    }

    @Test fun `a frame that read only the 0_8 component still votes for the prenatal entry`() {
        val frames = listOf("PRENATAL VITAMINS 0.8MG TABS\n#100\n$sig", "PRENATAL VITAMINS 0.8MG TABS", "$sig")
        val m = DrugMatcher.sourceOf(frames[0]).let { matcher.match(listOf(it), "28-0.8 mg") }
        assertEquals("Prenatal Vitamins", m.leader?.name)
        val partial = matcher.match(listOf(DrugMatcher.sourceOf(frames[1])))
        assertEquals("Prenatal Vitamins", partial.leader?.name, "the sighting's own 0.8 mg strength keeps the entry, at reduced weight")
    }
}
