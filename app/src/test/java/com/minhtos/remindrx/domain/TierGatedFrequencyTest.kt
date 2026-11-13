package com.minhtos.remindrx.domain

import org.junit.Test

/**
 * M3 tier-gated frequency: the strongest evidence tier decides the value, only EXPLICIT/ANCHORED wins lock, compare-after
 * resolves by (value, tier); plus the enumerated-anchor sigs ("once in the morning and once in the evening" = BID).
 */
class TierGatedFrequencyTest {
    private fun parse(sig: String) = LabelParser.parse("DRUGNAME 10 MG\n$sig")

    // The filmed doxycycline label prints "TAKE 1 CAPSULE BY MOUTH TWICE" / "DAILY WITH FOOD" on two lines: most frames
    // see only the second line (bare daily), a few see the first (explicit twice).
    private val bare = "DOXYCYCLINE MONOHYDRATE 100 MG\nDAILY WITH FOOD"
    private val explicitTwice = "DOXYCYCLINE MONOHYDRATE 100 MG\nTAKE 1 CAPSULE BY MOUTH TWICE"

    private fun session(vararg frames: String) = LiveSession().also { s -> frames.forEach(s::frame) }

    // ---- session tier: rotation regression ----------------------------------------------------

    @Test fun `rotation sequence - bare frames, two explicit twice frames mid-sequence, more bare - BID won by tier`() {
        val s = LiveSession()
        repeat(12) { s.frame(bare) }
        // Twelve bare frames (more than the stability window): QD is displayed but provisional, never locked.
        assertNull(s.locks.state().frequency, "bare never locks")
        assertEquals(FrequencyKind.ONCE_DAILY, s.locks.state().provisionalFrequency?.value)
        repeat(2) { s.frame(explicitTwice) }
        repeat(12) { s.frame(bare) }

        val parsed = s.consensus.result().parsed
        assertEquals(FrequencyKind.TWICE_DAILY, parsed.frequency, "two explicit frames outweigh 24 bare frames")
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, parsed.frequencyEvidence)
        val lock = s.locks.state().frequency
        assertEquals(FrequencyKind.TWICE_DAILY, lock?.value)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, lock?.tier)
        assertNull(s.locks.state().provisionalFrequency)

        val merged = s.done()
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, merged.frequency.tier)
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
    }

    @Test fun `the same explicit frames at the very start or very end win too`() {
        listOf(listOf(explicitTwice, explicitTwice) + List(20) { bare }, List(20) { bare } + listOf(explicitTwice, explicitTwice)).forEach { frames ->
            val c = ScanConsensus().also { s -> frames.forEach { s.add(it) } }
            assertEquals(FrequencyKind.TWICE_DAILY, c.result().parsed.frequency)
            assertEquals(FrequencyEvidence.EXPLICIT_COUNT, c.result().parsed.frequencyEvidence)
        }
    }

    // ---- lock rule ----------------------------------------------------------------------------

    @Test fun `an all-bare session is QD provisional, not locked, and reaches the form with a prominent closer-look warning`() {
        val s = LiveSession()
        repeat(24) { s.frame(bare) }
        assertNull(s.locks.state().frequency, "not locked")
        assertEquals(FrequencyKind.ONCE_DAILY, s.locks.state().provisionalFrequency?.value)
        assertEquals(FrequencyEvidence.BARE_DAILY, s.locks.state().provisionalFrequency?.tier)

        val merged = s.done()
        assertEquals(FrequencyKind.ONCE_DAILY, merged.frequency.value)
        assertEquals(FieldStatus.FLAGGED, merged.frequency.status)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, merged.frequency.flag)
        assertEquals(FrequencyEvidence.BARE_DAILY, merged.frequency.tier)

        // Form-bound: the prominent frequency warning is present while the field holds the provisional value, gone once changed.
        val draft = EntryDraft.fromMerged(merged, Anchors())
        assertEquals(ScanMerger.BARE_DAILY_NOTE, draft.frequencyWarning)
        assertNull(draft.withFrequency(FrequencyKind.TWICE_DAILY, Anchors()).frequencyWarning)
    }

    @Test fun `an anchored session locks clean`() {
        val s = LiveSession()
        repeat(14) { s.frame("DOXYCYCLINE MONOHYDRATE 100 MG\nTAKE 1 CAPSULE DAILY AT BEDTIME") }
        val lock = s.locks.state().frequency
        assertEquals(FrequencyKind.ONCE_DAILY, lock?.value)
        assertEquals(FrequencyEvidence.ANCHORED_DAILY, lock?.tier)
        assertNull(s.locks.state().provisionalFrequency)
        val merged = s.done()
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
        assertNull(merged.frequency.flag)
        assertNull(EntryDraft.fromMerged(merged, Anchors()).frequencyWarning)
    }

    @Test fun `a provisional bare winner upgrades by stronger evidence and a lock never drifts`() {
        val s = LiveSession()
        repeat(12) { s.frame(bare) }
        assertNull(s.locks.state().frequency)
        repeat(12) { s.frame(explicitTwice) }
        assertEquals(FrequencyKind.TWICE_DAILY, s.locks.state().frequency?.value)
        repeat(40) { s.frame(bare) }
        assertEquals(FrequencyKind.TWICE_DAILY, s.locks.state().frequency?.value)
    }

    // ---- compare-after: (value, tier) ----------------------------------------------------------

    private fun read(freq: FrequencyKind?, tier: FrequencyEvidence) = ChannelRead(
        ParsedLabel(frequency = freq, frequencyEvidence = tier), LabelParser.SupportingLines(emptyList(), listOf("LINE"), emptyList()),
    )

    private fun lockedMerge(locked: LockedState, check: ChannelRead?) = LockedMerge.merge(locked, check, null, DrugMatch.NONE)

    @Test fun `a stronger check tier beats a weaker lock or provisional value cleanly`() {
        val anchoredQd = LockedState(frequency = FieldLock(FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.ANCHORED_DAILY))
        val m = lockedMerge(anchoredQd, read(FrequencyKind.TWICE_DAILY, FrequencyEvidence.EXPLICIT_COUNT))
        assertEquals(FrequencyKind.TWICE_DAILY, m.frequency.value)
        assertEquals(FieldStatus.CLEAN, m.frequency.status)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, m.frequency.tier)

        val provisional = LockedState(provisionalFrequency = FieldLock(FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY))
        val up = lockedMerge(provisional, read(FrequencyKind.TWICE_DAILY, FrequencyEvidence.EXPLICIT_COUNT))
        assertEquals(FrequencyKind.TWICE_DAILY, up.frequency.value)
        assertEquals(FieldStatus.CLEAN, up.frequency.status)
        assertTrue(up.disputed.isEmpty())
    }

    @Test fun `a stronger lock beats a weaker check read and an equal tier with a different value disputes`() {
        val locked = LockedState(frequency = FieldLock(FrequencyKind.TWICE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT))
        val m = lockedMerge(locked, read(FrequencyKind.ONCE_DAILY, FrequencyEvidence.BARE_DAILY))
        assertEquals(FrequencyKind.TWICE_DAILY, m.frequency.value)
        assertEquals(FieldStatus.CLEAN, m.frequency.status)

        val equal = lockedMerge(locked, read(FrequencyKind.THREE_TIMES_DAILY, FrequencyEvidence.EXPLICIT_COUNT))
        assertEquals(FieldStatus.DISPUTED, equal.frequency.status)
        assertEquals(listOf(LabelField.FREQUENCY), equal.disputed)
    }

    @Test fun `a provisional bare QD against a bare check stays flagged`() {
        val provisional = LockedState(provisionalFrequency = FieldLock(FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY))
        val m = lockedMerge(provisional, read(FrequencyKind.ONCE_DAILY, FrequencyEvidence.BARE_DAILY))
        assertEquals(FieldStatus.FLAGGED, m.frequency.status)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, m.frequency.flag)
        // and a provisional bare QD against nothing at all
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, lockedMerge(provisional, null).frequency.flag)
    }

    @Test fun `channels merge by tier - the stronger channel wins, equal tiers dispute`() {
        val stronger = ScanMerger.merge(read(FrequencyKind.ONCE_DAILY, FrequencyEvidence.BARE_DAILY), read(FrequencyKind.TWICE_DAILY, FrequencyEvidence.EXPLICIT_COUNT), DrugMatch.NONE)
        assertEquals(FrequencyKind.TWICE_DAILY, stronger.frequency.value)
        assertEquals(FieldStatus.CLEAN, stronger.frequency.status)
        val equal = ScanMerger.merge(read(FrequencyKind.ONCE_DAILY, FrequencyEvidence.EXPLICIT_COUNT), read(FrequencyKind.TWICE_DAILY, FrequencyEvidence.EXPLICIT_COUNT), DrugMatch.NONE)
        assertEquals(FieldStatus.DISPUTED, equal.frequency.status)
    }

    // ---- enumerated anchors -------------------------------------------------------------------

    private fun assertEnumerated(sig: String, kind: FrequencyKind) {
        val p = parse(sig)
        assertEquals(kind, p.frequency, sig)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, p.frequencyEvidence, sig)
    }

    @Test fun `enumerated anchors are explicit and the word once per anchor does not downgrade`() {
        assertEnumerated("Take 1 tablet once in the morning and once in the evening", FrequencyKind.TWICE_DAILY)
        assertEnumerated("Take 1 tablet in the morning and 1 tablet in the evening", FrequencyKind.TWICE_DAILY)
        assertEnumerated("Take 1 tablet every morning and evening", FrequencyKind.TWICE_DAILY)
        assertEnumerated("Take 1 tablet with breakfast and dinner", FrequencyKind.TWICE_DAILY)
        assertEnumerated("Take 1 tablet in the morning, at noon and at bedtime", FrequencyKind.THREE_TIMES_DAILY)
        assertEnumerated("Take 1 tablet with breakfast, lunch, dinner and at bedtime", FrequencyKind.FOUR_TIMES_DAILY)
        assertEnumerated("Take 1 tablet twice daily in the morning and evening", FrequencyKind.TWICE_DAILY)
    }

    @Test fun `synonyms of one slot are one anchor`() {
        val p = parse("Take 1 tablet daily in the morning, with breakfast")
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertEquals(FrequencyEvidence.ANCHORED_DAILY, p.frequencyEvidence)
    }

    @Test fun `enumerated anchors on a full label reach the merged scan as clean BID`() {
        val merged = ScanMerger.merge(ChannelRead.ofText("DRUGNAME 10 MG\nTake 1 tablet once in the morning and once in the evening"), null, DrugMatch.NONE)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
        assertEquals("1 tablet", merged.doseText.value)
    }

    // ---- guards -------------------------------------------------------------------------------

    @Test fun `two tablets once daily in the morning stays QD with dose 2`() {
        val p = parse("Take 2 tablets once daily in the morning")
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertEquals("2 tablets", p.doseText)
        assertFalse(p.doseVaries)
    }

    @Test fun `daily at bedtime stays anchored QD, not BID`() {
        val p = parse("Take 1 tablet daily at bedtime")
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertEquals(FrequencyEvidence.ANCHORED_DAILY, p.frequencyEvidence)
        assertEquals(TimeHint.BEDTIME, p.timeHint)
    }

    @Test fun `food and meals create no anchors`() {
        val p = parse("Take 1 tablet twice daily with food")
        assertEquals(FrequencyKind.TWICE_DAILY, p.frequency)
        assertEquals(MealRelation.WITH_FOOD, p.mealRelation)
        assertEquals(0, LabelParser.enumeratedAnchors("take 1 tablet twice daily with food"))
        assertEquals(0, LabelParser.enumeratedAnchors("take 1 tablet with meals"))
        val daily = parse("Take 1 capsule daily with meals")
        assertEquals(FrequencyKind.ONCE_DAILY, daily.frequency)
        assertEquals(FrequencyEvidence.BARE_DAILY, daily.frequencyEvidence)
    }

    @Test fun `an enumerated count that conflicts with a stated count is flagged, never auto-picked`() {
        listOf("Take 1 tablet three times daily, morning and evening", "Take 1 tablet twice daily at breakfast, lunch and dinner").forEach { sig ->
            val p = parse(sig)
            assertNull(p.frequency, sig)
            assertEquals(FrequencyEvidence.NONE, p.frequencyEvidence, sig)
            val draft = EntryDraft.fromLabel(p, Anchors())
            assertTrue(draft.frequencyUnreadable, "the form asks the patient: $sig")
        }
    }

    @Test fun `every other morning and QOD patterns outrank anchor counting`() {
        assertNull(parse("Take 1 tablet every other morning").frequency)
        assertNull(parse("Take 1 tablet every other morning and evening").frequency)
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, parse("Take 1 tablet every other day in the morning and evening").frequency)
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, parse("Take 1 tablet QOD in the morning").frequency)
    }

    @Test fun `anchors joined by or are not an enumeration`() {
        assertNull(parse("Take 1 tablet in the morning or evening").frequency)
        assertEquals(FrequencyKind.ONCE_DAILY, parse("Take 1 tablet once daily with breakfast or dinner").frequency)
    }

    @Test fun `unequal per-anchor doses keep the anchor frequency but flag the dose as varying`() {
        listOf(
            "Take 2 tablets in the morning and 1 tablet in the evening",
            "Take 2 tablets in the morning and 1 in the evening",
            "Take 1 tablet every morning and 2 tablets every evening",
        ).forEach { sig ->
            val p = parse(sig)
            assertEquals(FrequencyKind.TWICE_DAILY, p.frequency, sig)
            assertEquals(FrequencyEvidence.EXPLICIT_COUNT, p.frequencyEvidence, sig)
            assertTrue(p.doseVaries, sig)
            assertEquals("", p.doseText, "never flattened to one amount: $sig")
            val merged = ScanMerger.merge(ChannelRead.ofText("DRUGNAME 10 MG\n$sig"), null, DrugMatch.NONE)
            assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value, sig)
            assertNull(merged.doseText.value, sig)
            assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, merged.doseText.flag, sig)
            assertEquals(ScanMerger.VARYING_DOSE_NOTE, merged.doseText.note, sig)
            assertEquals("", EntryDraft.fromMerged(merged, Anchors()).doseText, sig)
        }
        assertFalse(parse("Take 1 tablet in the morning and 1 tablet in the evening").doseVaries)
        assertEquals("1 tablet", parse("Take 1 tablet in the morning and 1 tablet in the evening").doseText)
    }

    @Test fun `a varying dose seen in any live frame outranks a single amount the session locked from a partial frame`() {
        val s = LiveSession()
        // Partial frames that only see the first half lock "2 tablets"; the full sig appears too.
        repeat(12) { s.frame("DRUGNAME 10 MG\nTake 2 tablets in the morning") }
        assertEquals("2 tablets", s.locks.state().doseText?.value)
        s.frame("DRUGNAME 10 MG\nTake 2 tablets in the morning and 1 tablet in the evening")
        val merged = s.done()
        assertNull(merged.doseText.value)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, merged.doseText.flag)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
    }
}
