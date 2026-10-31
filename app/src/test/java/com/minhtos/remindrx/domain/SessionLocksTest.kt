package com.minhtos.remindrx.domain

import org.junit.Test

class SessionLocksTest {
    private val full = ParsedLabel(
        name = "Examplamine", strength = "50 mg", doseText = "1 capsule",
        frequency = FrequencyKind.TWICE_DAILY, frequencyEvidence = FrequencyEvidence.EXPLICIT_COUNT,
        mealRelation = MealRelation.WITH_FOOD, timeHint = TimeHint.MORNING, quantity = 30,
    )

    /** Feeds [parsed] to a window-3 consensus and the locks, one frame at a time, like the live session. */
    private class Session(window: Int = 3) {
        val consensus = ScanConsensus(window)
        val locks = SessionLocks()
        fun frame(parsed: ParsedLabel, text: String = "frame") {
            consensus.add(text, parsed)
            locks.observe(consensus.result())
        }
    }

    // ---- field locks --------------------------------------------------------------------------

    @Test fun `a field locks the first time the consensus marks it stable`() {
        val s = Session()
        s.frame(full); s.frame(full)
        assertNull(s.locks.state().strength, "two frames of a window-3 consensus are not stable yet")
        s.frame(full)
        val st = s.locks.state()
        assertEquals("50 mg", st.strength?.value)
        assertEquals("1 capsule", st.doseText?.value)
        assertEquals(FrequencyKind.TWICE_DAILY, st.frequency?.value)
        assertEquals(MealRelation.WITH_FOOD, st.mealRelation?.value)
        assertEquals(TimeHint.MORNING, st.timeHint?.value)
        assertEquals(30, st.quantity?.value)
    }

    @Test fun `a locked field never drifts when the consensus later changes`() {
        val s = Session()
        repeat(3) { s.frame(full) }
        val drift = full.copy(strength = "500 mg", doseText = "2 capsules", frequency = FrequencyKind.ONCE_DAILY, quantity = 60, mealRelation = MealRelation.NONE)
        repeat(12) { s.frame(drift) }
        assertEquals("500 mg", s.consensus.result().parsed.strength, "the consensus itself did move")
        val st = s.locks.state()
        assertEquals("50 mg", st.strength?.value)
        assertEquals("1 capsule", st.doseText?.value)
        assertEquals(FrequencyKind.TWICE_DAILY, st.frequency?.value)
        assertEquals(30, st.quantity?.value)
        assertEquals(MealRelation.WITH_FOOD, st.mealRelation?.value)
    }

    @Test fun `fields lock independently as each becomes stable`() {
        val s = Session()
        s.frame(ParsedLabel(strength = "50 mg"))
        s.frame(ParsedLabel(strength = "50 mg", quantity = 30))
        s.frame(ParsedLabel(strength = "50 mg", quantity = 30))
        assertEquals("50 mg", s.locks.state().strength?.value)
        assertNull(s.locks.state().quantity, "quantity has only two stable frames")
        s.frame(ParsedLabel(strength = "50 mg", quantity = 30))
        assertEquals(30, s.locks.state().quantity?.value)
    }

    // Re-based: a bare-"daily" frequency used to LOCK (carrying its tier). It is now provisional and never locks.
    @Test fun `a bare-daily frequency stays provisional with its tier and never locks`() {
        val s = Session()
        val bare = ParsedLabel(frequency = FrequencyKind.ONCE_DAILY, frequencyEvidence = FrequencyEvidence.BARE_DAILY)
        repeat(6) { s.frame(bare) }
        assertNull(s.locks.state().frequency, "stable for twice the window, still not locked")
        val provisional = s.locks.state().provisionalFrequency
        assertEquals(FrequencyKind.ONCE_DAILY, provisional?.value)
        assertEquals(FrequencyEvidence.BARE_DAILY, provisional?.tier)
    }

    @Test fun `a frequency with no recorded tier is provisional as bare`() {
        val s = Session()
        repeat(3) { s.frame(ParsedLabel(frequency = FrequencyKind.ONCE_DAILY)) }
        assertNull(s.locks.state().frequency)
        assertEquals(FrequencyEvidence.BARE_DAILY, s.locks.state().provisionalFrequency?.tier)
    }

    @Test fun `a lock keeps the supporting lines and form from when it locked`() {
        val s = Session()
        val text = "DOE, JOHN\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY\n100 MG"
        repeat(3) { s.frame(full.copy(strength = "100 mg"), text) }
        val st = s.locks.state()
        assertEquals("capsule", st.form?.value)
        assertTrue(st.frequency!!.lines.any { it.contains("TWICE DAILY") }, st.frequency.toString())
        assertTrue(st.strength!!.lines.any { it.contains("100 MG") }, st.strength.toString())
    }

    @Test fun `a new session starts with nothing locked`() {
        val s = Session()
        repeat(3) { s.frame(full) }
        s.locks.offer(match(CONFIDENT, doxy, 0.8))
        assertNotNull(s.locks.state().snapshot)
        assertEquals(LockedState.EMPTY, SessionLocks().state())
    }

    // ---- match snapshot -----------------------------------------------------------------------

    private val doxy = DrugEntry("DOXYCYCLINE MONOHYDRATE", emptyList(), 100.0, "mg", "capsule", listOf("1"))
    private val other = DrugEntry("MINOCYCLINE", emptyList(), 100.0, "mg", "capsule", listOf("2"))

    private fun match(confident: Boolean, entry: DrugEntry, aggregate: Double, share: Double = 0.7, margin: Double = 0.2) =
        if (confident) DrugMatch(MatchConfidence.CONFIDENT, entry, MatchSource.VOTE, share, margin, aggregate, leader = entry)
        else DrugMatch(MatchConfidence.NONE, null, null, share, margin, aggregate, leader = entry)

    private val CONFIDENT = true
    private val LEADER = false

    @Test fun `a leader-only match is lockable below the confident aggregate gate`() {
        val l = SessionLocks()
        l.offer(match(LEADER, doxy, 0.31))
        val snap = l.state().snapshot!!
        assertEquals(SnapshotTier.LEADER, snap.tier)
        assertEquals(doxy, snap.entry)
        assertEquals(0.31, snap.aggregate)
    }

    @Test fun `no leader offers nothing`() {
        val l = SessionLocks()
        l.offer(DrugMatch.NONE)
        assertNull(l.state().snapshot)
    }

    @Test fun `a weak snapshot upgrades to confident`() {
        val l = SessionLocks()
        l.offer(match(LEADER, doxy, 0.55))
        l.offer(match(CONFIDENT, doxy, 0.62))
        assertEquals(SnapshotTier.CONFIDENT, l.state().snapshot?.tier)
    }

    @Test fun `a confident snapshot is never downgraded by a later leader-only one`() {
        val l = SessionLocks()
        l.offer(match(CONFIDENT, doxy, 0.62))
        l.offer(match(LEADER, other, 0.95))
        val snap = l.state().snapshot!!
        assertEquals(SnapshotTier.CONFIDENT, snap.tier)
        assertEquals(doxy, snap.entry)
    }

    @Test fun `within a tier a higher aggregate wins and a lower one does not`() {
        val l = SessionLocks()
        l.offer(match(LEADER, doxy, 0.40))
        l.offer(match(LEADER, other, 0.50))
        assertEquals(other, l.state().snapshot?.entry)
        l.offer(match(LEADER, doxy, 0.45))
        assertEquals(other, l.state().snapshot?.entry)
        assertEquals(0.50, l.state().snapshot?.aggregate)
    }

    @Test fun `an exact tie goes to the later snapshot`() {
        val l = SessionLocks()
        l.offer(match(CONFIDENT, doxy, 0.70, share = 0.8))
        l.offer(match(CONFIDENT, other, 0.70, share = 0.9))
        assertEquals(other, l.state().snapshot?.entry)
        assertEquals(0.9, l.state().snapshot?.share)
    }

    @Test fun `the snapshot stores entry tier aggregate share margin and source`() {
        val l = SessionLocks()
        l.offer(DrugMatch(MatchConfidence.CONFIDENT, doxy, MatchSource.NDC_ANCHOR, 1.0, 1.0, 1.0, leader = doxy))
        val s = l.state().snapshot!!
        assertEquals(listOf(doxy, SnapshotTier.CONFIDENT, 1.0, 1.0, 1.0, MatchSource.NDC_ANCHOR), listOf(s.entry, s.tier, s.aggregate, s.share, s.margin, s.source))
    }
}
