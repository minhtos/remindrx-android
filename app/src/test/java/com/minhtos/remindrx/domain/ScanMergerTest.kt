package com.minhtos.remindrx.domain

import java.time.LocalDate
import org.junit.Test

class ScanMergerTest {
    private val doxyMono = DrugEntry("DOXYCYCLINE MONOHYDRATE", emptyList(), 100.0, "mg", "capsule", listOf("12345678"))
    private val confident = DrugMatch(MatchConfidence.CONFIDENT, doxyMono, MatchSource.VOTE, voteShare = 0.9, margin = 0.3, leader = doxyMono)
    private val anchored = confident.copy(source = MatchSource.NDC_ANCHOR)
    private val none = DrugMatch.NONE

    private fun read(
        name: String = "",
        strength: String = "",
        dose: String = "",
        freq: FrequencyKind? = null,
        tier: FrequencyEvidence = FrequencyEvidence.NONE,
        meal: MealRelation = MealRelation.NONE,
        hint: TimeHint? = null,
        qty: Int? = null,
        lines: List<String> = emptyList(),
    ) = ChannelRead(
        ParsedLabel(name = name, strength = strength, doseText = dose, frequency = freq, frequencyEvidence = tier, mealRelation = meal, timeHint = hint, quantity = qty),
        LabelParser.SupportingLines(lines, lines, lines),
    )

    private val twiceExplicit = read(freq = FrequencyKind.TWICE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT)

    // ---- frequency ----------------------------------------------------------------------------

    @Test fun `clean agreement on an explicit count`() {
        val m = ScanMerger.merge(twiceExplicit, twiceExplicit, none)
        assertEquals(FrequencyKind.TWICE_DAILY, m.frequency.value)
        assertEquals(FieldStatus.CLEAN, m.frequency.status)
        assertNull(m.frequency.flag)
        assertEquals(listOf(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN), m.frequency.sources)
    }

    @Test fun `bare daily on both channels is prefilled but flagged NEEDS_CLOSER_LOOK`() {
        val bare = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY)
        val m = ScanMerger.merge(bare, bare, none)
        assertEquals(FrequencyKind.ONCE_DAILY, m.frequency.value)
        assertEquals(FieldStatus.FLAGGED, m.frequency.status)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, m.frequency.flag)
        assertEquals(FrequencyEvidence.BARE_DAILY, m.frequency.tier)
    }

    @Test fun `bare on one channel and explicit on the other is clean`() {
        val bare = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY)
        val explicit = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT)
        val m = ScanMerger.merge(bare, explicit, none)
        assertEquals(FieldStatus.CLEAN, m.frequency.status)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, m.frequency.tier)
    }

    @Test fun `anchored daily on both channels is clean`() {
        val anchored = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.ANCHORED_DAILY, hint = TimeHint.BEDTIME)
        val m = ScanMerger.merge(anchored, anchored, none)
        assertEquals(FieldStatus.CLEAN, m.frequency.status)
        assertNull(m.frequency.flag)
        assertEquals(TimeHint.BEDTIME, m.timeHint.value)
    }

    // Re-based: was explicit twice vs ANCHORED once (a dispute). Unequal tiers now resolve by tier; the dispute needs equal tiers.
    @Test fun `explicit twice against explicit once is DISPUTED with both values and tiers`() {
        val explicitOnce = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT, hint = TimeHint.MORNING)
        val m = ScanMerger.merge(twiceExplicit, explicitOnce, none)
        assertEquals(FieldStatus.DISPUTED, m.frequency.status)
        assertNull(m.frequency.value)
        assertEquals(listOf(FrequencyKind.TWICE_DAILY, FrequencyKind.ONCE_DAILY), m.frequency.candidates.map { it.value })
        assertEquals(listOf(FrequencyEvidence.EXPLICIT_COUNT, FrequencyEvidence.EXPLICIT_COUNT), m.frequency.candidates.map { it.tier })
        assertEquals(listOf(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN), m.frequency.candidates.map { it.source })
        assertEquals(listOf(LabelField.FREQUENCY), m.disputed)
    }

    @Test fun `one channel without a frequency uses the other with its tier flag`() {
        val bare = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY)
        val fromPanorama = ScanMerger.merge(read(), bare, none)
        assertEquals(FieldStatus.FLAGGED, fromPanorama.frequency.status)
        assertEquals(listOf(ScanSource.LABEL_SCAN), fromPanorama.frequency.sources)
        val fromLive = ScanMerger.merge(twiceExplicit, read(), none)
        assertEquals(FieldStatus.CLEAN, fromLive.frequency.status)
        assertEquals(listOf(ScanSource.LIVE_SCAN), fromLive.frequency.sources)
    }

    @Test fun `nothing ever defaults a frequency`() {
        val m = ScanMerger.merge(read(), read(), confident)
        assertEquals(FieldStatus.MISSING, m.frequency.status)
        assertNull(m.frequency.value)
        assertNull(m.toParsedLabel().frequency)
        assertNull(ScanMerger.merge(null, null, none).frequency.value)
    }

    // ---- name ---------------------------------------------------------------------------------

    @Test fun `confident match names the drug whatever the fragments said`() {
        val m = ScanMerger.merge(read(name = "Ne Mono"), read(name = "Cycline Mono"), confident)
        assertEquals("Doxycycline Monohydrate", m.name.value)
        assertEquals(FieldStatus.CLEAN, m.name.status)
        assertEquals(listOf(ScanSource.DRUG_MATCH), m.name.sources)
        assertTrue(m.nameFromMatch)
        assertEquals(ScanSource.NDC_ANCHOR, ScanMerger.merge(read(), read(), anchored).name.sources.single())
    }

    @Test fun `without a match the more complete parsed name is used but flagged`() {
        val m = ScanMerger.merge(read(name = "Ne Mono"), read(name = "Doxycycline Mono"), none)
        assertEquals("Doxycycline Mono", m.name.value)
        assertEquals(FieldStatus.FLAGGED, m.name.status)
        assertEquals(FieldFlag.CHECK_CAREFULLY, m.name.flag)
        assertEquals(listOf(ScanSource.LABEL_SCAN), m.name.sources)
        assertFalse(m.nameFromMatch)
        // Ties go to the live consensus.
        assertEquals(listOf(ScanSource.LIVE_SCAN), ScanMerger.merge(read(name = "Abcd"), read(name = "Wxyz"), none).name.sources)
    }

    @Test fun `no name anywhere is MISSING`() {
        assertEquals(FieldStatus.MISSING, ScanMerger.merge(read(), read(), none).name.status)
    }

    @Test fun `a non-confident match never names the drug`() {
        val weak = DrugMatch(MatchConfidence.NONE, voteShare = 0.4, margin = 0.01, leader = doxyMono)
        val m = ScanMerger.merge(read(name = "Ne Mono"), null, weak)
        assertEquals("Ne Mono", m.name.value)
        assertEquals(FieldFlag.CHECK_CAREFULLY, m.name.flag)
    }

    // ---- strength / form ----------------------------------------------------------------------

    @Test fun `strength agreeing across channels and match is clean`() {
        val m = ScanMerger.merge(read(strength = "100 mg"), read(strength = "100 mg"), confident)
        assertEquals("100 mg", m.strength.value)
        assertEquals(FieldStatus.CLEAN, m.strength.status)
    }

    @Test fun `strength dispute between channels carries both values`() {
        val m = ScanMerger.merge(read(strength = "100 mg"), read(strength = "50 mg"), none)
        assertEquals(FieldStatus.DISPUTED, m.strength.status)
        assertEquals(listOf("100 mg", "50 mg"), m.strength.candidates.map { it.value })
    }

    @Test fun `confident match disagreeing on strength is DISPUTED with both values`() {
        val m = ScanMerger.merge(read(strength = "50 mg"), null, confident)
        assertEquals(FieldStatus.DISPUTED, m.strength.status)
        assertEquals(listOf("50 mg", "100 mg"), m.strength.candidates.map { it.value })
        assertEquals(ScanSource.DRUG_MATCH, m.strength.candidates[1].source)
        // And the match does not fill the form while strength is in dispute.
        assertEquals(FieldStatus.MISSING, m.form.status)
    }

    @Test fun `parsed form wins and the match fills a missing form only when strength agrees`() {
        val parsed = ScanMerger.merge(read(strength = "100 mg", dose = "1 tablet"), null, confident)
        assertEquals("tablet", parsed.form.value)
        val filled = ScanMerger.merge(read(strength = "100 mg"), null, confident)
        assertEquals("capsule", filled.form.value)
        assertEquals(listOf(ScanSource.DRUG_MATCH), filled.form.sources)
        val ambiguous = ScanMerger.merge(read(strength = "100 mg"), null, confident.copy(formAmbiguous = true))
        assertEquals(FieldStatus.MISSING, ambiguous.form.status)
        val noStrength = ScanMerger.merge(read(), null, confident)
        assertEquals(FieldStatus.MISSING, noStrength.form.status)
        assertEquals(FieldStatus.MISSING, ScanMerger.merge(read(strength = "100 mg"), null, none).form.status)
    }

    @Test fun `a match never fills a missing strength`() {
        val m = ScanMerger.merge(read(), read(), confident)
        assertEquals(FieldStatus.MISSING, m.strength.status)
    }

    // ---- dose, meal, hint, quantity -----------------------------------------------------------

    @Test fun `dose text dispute`() {
        val m = ScanMerger.merge(read(dose = "1 capsule"), read(dose = "2 capsules"), none)
        assertEquals(FieldStatus.DISPUTED, m.doseText.status)
        assertEquals(listOf("1 capsule", "2 capsules"), m.doseText.candidates.map { it.value })
        assertEquals(FieldStatus.CLEAN, ScanMerger.merge(read(dose = "1 capsule"), read(dose = "1 Capsule"), none).doseText.status)
        assertEquals("2 capsules", ScanMerger.merge(read(), read(dose = "2 capsules"), none).doseText.value)
    }

    @Test fun `meal disagreement keeps consensus and flags a note`() {
        val m = ScanMerger.merge(read(meal = MealRelation.WITH_FOOD), read(meal = MealRelation.BEFORE_MEAL), none)
        assertEquals(MealRelation.WITH_FOOD, m.mealRelation.value)
        assertEquals(FieldStatus.FLAGGED, m.mealRelation.status)
        assertEquals(FieldFlag.CHANNELS_DIFFER, m.mealRelation.flag)
        assertNotNull(m.mealRelation.note)
        assertEquals(MealRelation.WITH_FOOD, ScanMerger.merge(read(), read(meal = MealRelation.WITH_FOOD), none).mealRelation.value)
        assertEquals(FieldStatus.MISSING, ScanMerger.merge(read(), read(), none).mealRelation.status)
    }

    @Test fun `quantity from either channel and a dispute when they differ`() {
        assertEquals(28, ScanMerger.merge(read(), read(qty = 28), none).quantity.value)
        assertEquals(28, ScanMerger.merge(read(qty = 28), read(), none).quantity.value)
        assertEquals(FieldStatus.CLEAN, ScanMerger.merge(read(qty = 28), read(qty = 28), none).quantity.status)
        val d = ScanMerger.merge(read(qty = 28), read(qty = 20), none)
        assertEquals(FieldStatus.DISPUTED, d.quantity.status)
        assertEquals(listOf(28, 20), d.quantity.candidates.map { it.value })
    }

    @Test fun `supporting lines travel with every field`() {
        val m = ScanMerger.merge(read(strength = "100 mg", qty = 28, lines = listOf("CYCLINE MONO 100MG")), null, none)
        assertEquals(listOf("CYCLINE MONO 100MG"), m.strength.lines)
        assertEquals(listOf("CYCLINE MONO 100MG"), m.quantity.lines)
    }

    // ---- into the draft -----------------------------------------------------------------------

    @Test fun `disputed fields stay empty in the draft and block continue until resolved`() {
        // Re-based: the other read is EXPLICIT once (was ANCHORED), so the dispute still arises under tier resolution.
        val anchoredOnce = read(freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT)
        val merged = ScanMerger.merge(twiceExplicit.let { read(name = "X", strength = "100 mg", freq = FrequencyKind.TWICE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT, qty = 28) }, anchoredOnce, confident)
        val anchors = Anchors()
        var draft = EntryDraft.fromMerged(merged, anchors)
        assertNull(draft.frequency)
        assertEquals(listOf(LabelField.FREQUENCY), draft.openDisputes)
        assertFalse(draft.canContinue)
        assertFalse(draft.frequencyUnreadable, "a dispute is not an unreadable label")
        draft = draft.resolve(LabelField.FREQUENCY, FrequencyKind.TWICE_DAILY, anchors)
        assertEquals(FrequencyKind.TWICE_DAILY, draft.frequency)
        assertTrue(draft.openDisputes.isEmpty())
        assertTrue(draft.canContinue)
        assertEquals("Doxycycline Monohydrate", draft.name)
        assertEquals("capsule", draft.form)
    }

    @Test fun `strength dispute resolves by tapping a choice or typing`() {
        val merged = ScanMerger.merge(read(name = "A", strength = "100 mg", freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.EXPLICIT_COUNT), read(strength = "50 mg"), none)
        val draft = EntryDraft.fromMerged(merged, Anchors())
        assertEquals("", draft.strength)
        assertFalse(draft.canContinue)
        assertEquals("50 mg", draft.resolve(LabelField.STRENGTH, "50 mg", Anchors()).strength)
        assertTrue(draft.resolve(LabelField.STRENGTH, "50 mg", Anchors()).canContinue)
        assertTrue(draft.copy(strength = "75 mg").canContinue)
    }

    @Test fun `bare daily draft keeps the frequency prefilled with the flag attached`() {
        val bare = read(name = "A", freq = FrequencyKind.ONCE_DAILY, tier = FrequencyEvidence.BARE_DAILY)
        val draft = EntryDraft.fromMerged(ScanMerger.merge(bare, bare, none), Anchors())
        assertEquals(FrequencyKind.ONCE_DAILY, draft.frequency)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, draft.merged!!.frequency.flag)
        assertTrue(draft.canContinue)
    }

    @Test fun `fill date is kept from the live read and the label scan fills a gap`() {
        val d = LocalDate.of(2026, 9, 15)
        val c = ChannelRead(ParsedLabel(fillDate = d), LabelParser.SupportingLines.EMPTY)
        assertEquals(d, ScanMerger.merge(c, read(), none).fillDate.value)
        assertEquals(d, ScanMerger.merge(read(), c, none).fillDate.value)
    }
}
