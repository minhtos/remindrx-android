package com.minhtos.remindrx.domain

import org.junit.Test

/**
 * Device bottle #2 (Kelsey Pharmacy, 2026-10-30), sanitized: prenatal vitamins "28-0.8 mg" read frequency, amount and form
 * but the name fell back to a "Vitamins" fragment, a strength component was dropped, and "#100" quantity came home empty.
 *
 * The NDC Directory cannot supply this product (prenatals sit under "unapproved drug other"), so the shipped asset carries
 * it from the hand-curated supplement overlay (scripts/supplement_overlay.json, NOT NDC data). These tests run against the
 * SHIPPED asset with no injected entries: they prove the bottle is covered.
 */
class Bottle2RegressionTest {
    private val matcher get() = RealDrugs.matcher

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

    @Test fun `a VITAMINS-only cloud crowns nothing even with the overlay's vitamin entries present`() {
        // The word alone is shared by many names (Vitamin D, B complex, the overlay's synonyms): no strength, no crown.
        val m = matcher.matchFragments(listOf("VITAMINS", "L VITAMINS", "VITAMINS TABS", "VITAMINS"))
        println("BOTTLE2 vitamins-only cloud: ${m.confidence} leader=${m.leader?.name} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)}")
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `the real-asset bottle 2 aggregate is reported and the prenatal entry carries both components`() {
        val s = session(fragmentFrames)
        val snap = s.locks.state().snapshot
        println("BOTTLE2 real-asset snapshot: ${snap?.entry?.label} confident=${snap?.confident} agg=${"%.3f".format(snap?.aggregate ?: -1.0)}")
        assertEquals("Prenatal Vitamins 28-0.8 mg", snap?.entry?.label)
    }

    @Test fun `Multivitamin is strength-unconstrained and a frame strength neither prunes nor satisfies it`() {
        for (strength in listOf(null, "500 mg", "28-0.8 mg")) {
            val m = matcher.matchFragments(listOf("MULTIVITAMIN TABS", "MULTIVITAMIN"), strength)
            assertEquals("Multivitamin", m.leader?.name, "strength=$strength")
        }
        assertEquals("Multivitamin", matcher.matchFragments(listOf("MULTIPLE VITAMINS", "MULTI-VITAMIN"), "400 mcg").leader?.name, "label synonyms resolve it")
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
