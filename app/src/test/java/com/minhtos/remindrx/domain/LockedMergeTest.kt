package com.minhtos.remindrx.domain

import org.junit.Test

/** The compare-after matrix: locked state (primary) merged against the final pass (the check read). */
class LockedMergeTest {
    private val doxy = DrugEntry("DOXYCYCLINE MONOHYDRATE", emptyList(), 100.0, "mg", "capsule", listOf("1"))
    private val mino = DrugEntry("MINOCYCLINE HYDROCHLORIDE", emptyList(), 100.0, "mg", "capsule", listOf("2"))
    private val doxy50 = DrugEntry("DOXYCYCLINE MONOHYDRATE", emptyList(), 50.0, "mg", "capsule", listOf("3"))

    private fun confident(e: DrugEntry, source: MatchSource = MatchSource.VOTE) =
        DrugMatch(MatchConfidence.CONFIDENT, e, source, voteShare = 0.9, margin = 0.3, score = 0.8, leader = e)

    private fun leaderOnly(e: DrugEntry) = DrugMatch(MatchConfidence.NONE, voteShare = 0.9, margin = 0.2, score = 0.5, leader = e)

    private fun snap(e: DrugEntry, tier: SnapshotTier, source: MatchSource? = null) =
        MatchSnapshot(e, tier, aggregate = if (tier == SnapshotTier.CONFIDENT) 0.75 else 0.5, share = 0.9, margin = 0.2, source = source)

    private fun read(
        name: String = "", strength: String = "", dose: String = "", freq: FrequencyKind? = null,
        tier: FrequencyEvidence = FrequencyEvidence.NONE, meal: MealRelation = MealRelation.NONE, hint: TimeHint? = null, qty: Int? = null,
        lines: List<String> = emptyList(),
    ) = ChannelRead(
        ParsedLabel(name = name, strength = strength, doseText = dose, frequency = freq, frequencyEvidence = tier, mealRelation = meal, timeHint = hint, quantity = qty),
        LabelParser.SupportingLines(lines, lines, lines),
    )

    private fun merge(locked: LockedState, consensus: ChannelRead? = null, panorama: ChannelRead? = null, match: DrugMatch = DrugMatch.NONE) =
        LockedMerge.merge(locked, consensus, panorama, match)

    // ---- agreement / absence ------------------------------------------------------------------

    @Test fun `check agrees with the lock - the locked value is clean`() {
        val locked = LockedState(strength = FieldLock("100 mg", listOf("100 MG")), doseText = FieldLock("1 capsule"), quantity = FieldLock(28))
        val m = merge(locked, read(strength = "100 mg", dose = "1 CAPSULE", qty = 28), read(strength = "100 mg", dose = "1 capsule", qty = 28))
        assertEquals("100 mg", m.strength.value)
        assertEquals(FieldStatus.CLEAN, m.strength.status)
        assertEquals(listOf(ScanSource.LOCKED, ScanSource.LABEL_SCAN), m.strength.sources)
        assertEquals("1 capsule", m.doseText.value)
        assertEquals(FieldStatus.CLEAN, m.doseText.status)
        assertEquals(28, m.quantity.value)
        assertEquals(FieldStatus.CLEAN, m.quantity.status)
    }

    @Test fun `the locked value wins over a drifted spelling it equals and keeps the lock's own text`() {
        val locked = LockedState(doseText = FieldLock("1 capsule"))
        val m = merge(locked, read(dose = "1 CAPSULE"))
        assertEquals("1 capsule", m.doseText.value)
    }

    @Test fun `locked only - the locked value with its own flags`() {
        val locked = LockedState(
            strength = FieldLock("100 mg"),
            frequency = FieldLock(FrequencyKind.ONCE_DAILY, listOf("TAKE 1 DAILY"), FrequencyEvidence.BARE_DAILY),
            mealRelation = FieldLock(MealRelation.WITH_FOOD), timeHint = FieldLock(TimeHint.BEDTIME), form = FieldLock("capsule"),
        )
        val m = merge(locked)
        assertEquals("100 mg", m.strength.value)
        assertEquals(FieldStatus.CLEAN, m.strength.status)
        assertEquals(listOf(ScanSource.LOCKED), m.strength.sources)
        assertEquals(FrequencyKind.ONCE_DAILY, m.frequency.value)
        assertEquals(FieldStatus.FLAGGED, m.frequency.status)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, m.frequency.flag)
        assertEquals(FrequencyEvidence.BARE_DAILY, m.frequency.tier)
        assertEquals(listOf("TAKE 1 DAILY"), m.frequency.lines)
        assertEquals(MealRelation.WITH_FOOD, m.mealRelation.value)
        assertEquals(TimeHint.BEDTIME, m.timeHint.value)
        assertEquals("capsule", m.form.value)
    }

    @Test fun `check only - the check value with today's flags`() {
        val bare = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY, strength = "50 mg", qty = 30)
        val m = merge(LockedState.EMPTY, bare)
        assertEquals("50 mg", m.strength.value)
        assertEquals(listOf(ScanSource.LIVE_SCAN), m.strength.sources)
        assertEquals(FieldStatus.FLAGGED, m.frequency.status)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, m.frequency.flag)
        assertEquals(30, m.quantity.value)
        // identical to the unlocked merge
        assertEquals(ScanMerger.merge(bare, null, DrugMatch.NONE).fields.mapValues { it.value.status }, m.fields.mapValues { it.value.status })
    }

    @Test fun `a bare-daily lock stays flagged when the check is absent or also bare, and clears when the check states the count`() {
        val lock = LockedState(frequency = FieldLock(FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY))
        val bare = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY)
        assertEquals(FieldStatus.FLAGGED, merge(lock, bare).frequency.status)
        val explicit = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT)
        assertEquals(FieldStatus.CLEAN, merge(lock, explicit).frequency.status)
    }

    // ---- safety-field disagreement ------------------------------------------------------------

    @Test fun `strength disagreement against the panorama is disputed with both origins`() {
        val m = merge(LockedState(strength = FieldLock("100 mg", listOf("100MG"))), null, read(strength = "50 mg", lines = listOf("50 MG")))
        assertEquals(FieldStatus.DISPUTED, m.strength.status)
        assertNull(m.strength.value)
        assertEquals(listOf("100 mg", "50 mg"), m.strength.candidates.map { it.value })
        assertEquals(listOf(ScanSource.LOCKED, ScanSource.LABEL_SCAN), m.strength.candidates.map { it.source })
        assertEquals(listOf(LabelField.STRENGTH), m.disputed)
    }

    // Re-based: the check read used to be ANCHORED against an EXPLICIT lock; unequal tiers now resolve by tier, so the dispute needs equal tiers.
    @Test fun `frequency disagreement at the same tier against the final consensus is disputed with tiers and origins`() {
        val locked = LockedState(frequency = FieldLock(FrequencyKind.TWICE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT))
        val m = merge(locked, read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT))
        assertEquals(FieldStatus.DISPUTED, m.frequency.status)
        assertEquals(listOf(FrequencyKind.TWICE_DAILY, FrequencyKind.ONCE_DAILY), m.frequency.candidates.map { it.value })
        assertEquals(listOf(ScanSource.LOCKED, ScanSource.CHECK), m.frequency.candidates.map { it.source })
        assertEquals(listOf(FrequencyEvidence.EXPLICIT_COUNT, FrequencyEvidence.EXPLICIT_COUNT), m.frequency.candidates.map { it.tier })
    }

    @Test fun `dose and quantity disagreements are disputed`() {
        val locked = LockedState(doseText = FieldLock("1 capsule"), quantity = FieldLock(28))
        val m = merge(locked, read(dose = "2 capsules", qty = 56))
        assertEquals(FieldStatus.DISPUTED, m.doseText.status)
        assertEquals(FieldStatus.DISPUTED, m.quantity.status)
        assertEquals(listOf(ScanSource.LOCKED, ScanSource.CHECK), m.quantity.candidates.map { it.source })
        assertEquals(setOf(LabelField.DOSE, LabelField.QUANTITY), m.disputed.toSet())
    }

    @Test fun `when the check's own reads disagree, the one that differs from the lock stands against it`() {
        val locked = LockedState(strength = FieldLock("100 mg"))
        val m = merge(locked, read(strength = "100 mg"), read(strength = "50 mg"))
        assertEquals(FieldStatus.DISPUTED, m.strength.status)
        assertEquals(listOf("100 mg", "50 mg"), m.strength.candidates.map { it.value })
        assertEquals(listOf(ScanSource.LOCKED, ScanSource.LABEL_SCAN), m.strength.candidates.map { it.source })
    }

    // ---- non-safety disagreement is a note ----------------------------------------------------

    @Test fun `meal time and form disagreements keep the lock with a note instead of a dispute`() {
        val locked = LockedState(mealRelation = FieldLock(MealRelation.WITH_FOOD), timeHint = FieldLock(TimeHint.BEDTIME), form = FieldLock("capsule"))
        val m = merge(locked, read(meal = MealRelation.AFTER_MEAL, hint = TimeHint.MORNING, dose = "1 tablet"))
        assertEquals(MealRelation.WITH_FOOD, m.mealRelation.value)
        assertEquals(FieldStatus.FLAGGED, m.mealRelation.status)
        assertEquals(FieldFlag.CHANNELS_DIFFER, m.mealRelation.flag)
        assertEquals(TimeHint.BEDTIME, m.timeHint.value)
        assertEquals(FieldFlag.CHANNELS_DIFFER, m.timeHint.flag)
        assertEquals("capsule", m.form.value)
        assertTrue(m.disputed.isEmpty())
    }

    // ---- strength / form against the drug that named the drug ---------------------------------

    @Test fun `a locked strength that contradicts the locked confident drug is disputed against the drug list`() {
        val locked = LockedState(strength = FieldLock("50 mg"), snapshot = snap(doxy, SnapshotTier.CONFIDENT, MatchSource.VOTE))
        val m = merge(locked)
        assertEquals(FieldStatus.CLEAN, m.name.status)
        assertEquals(FieldStatus.DISPUTED, m.strength.status)
        assertEquals(listOf("50 mg", "100 mg"), m.strength.candidates.map { it.value })
    }

    @Test fun `a missing form is filled from the locked confident drug when strength agrees`() {
        val locked = LockedState(strength = FieldLock("100 mg"), snapshot = snap(doxy, SnapshotTier.CONFIDENT, MatchSource.VOTE))
        assertEquals("capsule", merge(locked).form.value)
        val ambiguous = locked.copy(snapshot = locked.snapshot!!.copy(formAmbiguous = true))
        assertEquals(FieldStatus.MISSING, merge(ambiguous).form.status)
    }

    // ---- the name ladder ----------------------------------------------------------------------

    @Test fun `ladder 1 - locked confident is clean, the check absent or agreeing`() {
        val locked = LockedState(snapshot = snap(doxy, SnapshotTier.CONFIDENT, MatchSource.VOTE))
        val a = merge(locked, read(name = "Ono"))
        assertEquals("Doxycycline Monohydrate", a.name.value)
        assertEquals(FieldStatus.CLEAN, a.name.status)
        assertEquals(listOf(ScanSource.DRUG_MATCH), a.name.sources)
        assertTrue(a.nameFromMatch)
        val b = merge(locked, read(name = "Ono"), match = confident(doxy))
        assertEquals(FieldStatus.CLEAN, b.name.status)
        val ndc = merge(LockedState(snapshot = snap(doxy, SnapshotTier.CONFIDENT, MatchSource.NDC_ANCHOR)))
        assertEquals(listOf(ScanSource.NDC_ANCHOR), ndc.name.sources)
    }

    @Test fun `ladder 1 - a locked confident drug against a final confident different drug is an identity dispute`() {
        val locked = LockedState(snapshot = snap(doxy, SnapshotTier.CONFIDENT, MatchSource.VOTE))
        val m = merge(locked, match = confident(mino))
        assertEquals(FieldStatus.DISPUTED, m.name.status)
        assertEquals(listOf("Doxycycline Monohydrate", "Minocycline Hydrochloride"), m.name.candidates.map { it.value })
    }

    @Test fun `ladder 2 - locked leader and final confident for the same drug upgrades to clean`() {
        val locked = LockedState(snapshot = snap(doxy, SnapshotTier.LEADER))
        val m = merge(locked, read(name = "Ono"), match = confident(doxy))
        assertEquals("Doxycycline Monohydrate", m.name.value)
        assertEquals(FieldStatus.CLEAN, m.name.status)
        assertNull(m.name.flag)
        assertEquals(listOf(ScanSource.DRUG_MATCH), m.name.sources)
    }

    @Test fun `ladder 2 - locked leader and final confident for a different drug is disputed with both canonical names`() {
        val locked = LockedState(snapshot = snap(doxy, SnapshotTier.LEADER))
        val m = merge(locked, read(name = "Ono"), match = confident(mino))
        assertEquals(FieldStatus.DISPUTED, m.name.status)
        assertNull(m.name.value)
        assertEquals(listOf("Doxycycline Monohydrate", "Minocycline Hydrochloride"), m.name.candidates.map { it.value })
        assertEquals(listOf(ScanSource.LOCKED, ScanSource.DRUG_MATCH), m.name.candidates.map { it.source })
        assertEquals(listOf(LabelField.NAME), m.disputed)
    }

    @Test fun `ladder 2 - the same drug at another strength counts as a different drug`() {
        val locked = LockedState(snapshot = snap(doxy, SnapshotTier.LEADER))
        assertEquals(FieldStatus.DISPUTED, merge(locked, match = confident(doxy50)).name.status)
    }

    @Test fun `ladder 2 - otherwise the locked leader's canonical name, flagged, never the fragment`() {
        val locked = LockedState(snapshot = snap(doxy, SnapshotTier.LEADER))
        for (final in listOf(DrugMatch.NONE, leaderOnly(doxy), leaderOnly(mino))) {
            val m = merge(locked, read(name = "Ono"), read(name = "Mono"), match = final)
            assertEquals("Doxycycline Monohydrate", m.name.value)
            assertEquals(FieldStatus.FLAGGED, m.name.status)
            assertEquals(FieldFlag.CHECK_CAREFULLY, m.name.flag)
            assertEquals(listOf(ScanSource.BEST_MATCH), m.name.sources)
            assertFalse(m.nameFromMatch)
        }
        assertEquals("Best match from your label scan — check carefully", BEST_MATCH_LABEL)
    }

    @Test fun `ladder 3 - no snapshot, the final match then the fragment fallback as today`() {
        val withMatch = merge(LockedState.EMPTY, read(name = "Ono"), match = confident(doxy))
        assertEquals("Doxycycline Monohydrate", withMatch.name.value)
        assertEquals(FieldStatus.CLEAN, withMatch.name.status)
        val fragment = merge(LockedState.EMPTY, read(name = "Ono"), match = leaderOnly(doxy))
        assertEquals("Ono", fragment.name.value)
        assertEquals(FieldStatus.FLAGGED, fragment.name.status)
        assertEquals(listOf(ScanSource.LIVE_SCAN), fragment.name.sources)
        assertEquals(FieldStatus.MISSING, merge(LockedState.EMPTY).name.status)
    }

    // ---- a name dispute blocks Continue like any other ----------------------------------------

    @Test fun `a name dispute leaves the name blank, blocks Continue and resolves by choosing a side`() {
        val locked = LockedState(
            snapshot = snap(doxy, SnapshotTier.LEADER),
            frequency = FieldLock(FrequencyKind.TWICE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT),
        )
        val anchors = Anchors()
        val draft = EntryDraft.fromMerged(merge(locked, match = confident(mino)), anchors)
        assertEquals("", draft.name)
        assertEquals(listOf(LabelField.NAME), draft.openDisputes)
        assertFalse(draft.canContinue)
        val resolved = draft.resolve(LabelField.NAME, "Doxycycline Monohydrate", anchors)
        assertTrue(resolved.openDisputes.isEmpty())
        assertTrue(resolved.canContinue)
    }
}
