package com.minhtos.remindrx.domain

import org.junit.Test

/**
 * A strength-unconstrained winner (empty component list; today only the overlay's Multivitamin) can never be pruned by a
 * frame strength, so it may win by sole survival. CONFIDENT therefore also needs full name coverage: the tokens of its
 * supporting fragments cover every canonical-name token under the scorer's fuzzy equality (tokenSim >= JW_FLOOR).
 */
class UnconstrainedCapTest {
    private val matcher get() = RealDrugs.matcher

    private fun show(tag: String, m: DrugMatch) =
        println("CAP $tag: ${m.confidence} leader=${m.leader?.name} share=${"%.3f".format(m.voteShare)} agg=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)}")

    @Test fun `the defect case - lone VITAMINS fragments with a 500 mg frame strength do not crown Multivitamin`() {
        val m = matcher.matchFragments(listOf("VITAMINS", "L VITAMINS", "VITAMINS TABS", "VITAMINS"), "500 mg")
        show("defect", m)
        assertEquals(MatchConfidence.NONE, m.confidence)
        assertEquals(null, m.entry)
        assertEquals("Multivitamin", m.leader?.name, "still the leader, flagged downstream")
    }

    @Test fun `full MULTIVITAMIN coverage with no strength anywhere may be confident`() {
        val m = matcher.matchFragments(listOf("MULTIVITAMIN", "MULTIVITAMIN TABS", "MULTIVITAMIN"))
        show("full", m)
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("Multivitamin", m.entry?.name)
    }

    @Test fun `partial coverage - MULTI alone is not confident`() {
        val m = matcher.matchFragments(listOf("MULTI", "MULTI TABS", "MULTI"))
        show("partial", m)
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `the cap holds through a frame strength too`() {
        val m = matcher.matchFragments(listOf("MULTI", "MULTI"), "500 mg")
        show("partial+strength", m)
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `a constrained sole survivor is unchanged - one strength-pruned entry still crowns confident`() {
        val m = matcher.matchFragments(listOf("DOXYCYCLINE MONOHYDRATE"), "100 mg")
        show("constrained", m)
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("doxycycline monohydrate", m.entry?.name?.lowercase())
    }

    @Test fun `a constrained partial-name sole survivor keeps the pre-cap verdict`() {
        // Prenatal Vitamins has components, so the cap never applies: the name-less "VITAMINS" + 28-0.8 mg case is decided by share/margin/aggregate alone.
        val m = matcher.matchFragments(listOf("VITAMINS", "VITAMINS TABS"), "28-0.8 mg")
        show("constrained-prenatal", m)
        assertEquals("Prenatal Vitamins", m.leader?.name)
    }
}
