package com.minhtos.remindrx.domain

import org.junit.Test

/**
 * The doxycycline bottle from the Pixel 6a runs, as sanitized OCR (patient "DOE, JOHN", placeholder Rx and address).
 * Frame texts are fragmentary on purpose, like the device reads: the live name parser alone yields "Ne Mono".
 * The sig reads TWICE daily here (the original fixture's "DAILY" was a dropped modifier; see ScanMerger).
 */
class RotateScanEndToEndTest {
    private val frames = listOf(
        "Walmart\nPharmacy\nRx 0000000\nDOE, JOHN\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nCYCLINE MONO 100MG CAP\nQTY 28 Discard After 08/28/2027",
        "DOE, JOHN\nTAKE 1 CAPSULE BY MOUTH\nTWICE DAILY WITH FOOD\nDOXYCYCLINE MONO 100MG CAP\nQty 28",
        "345 MAIN ST, SPRINGFIELD,\nNE MONO 100MG\nWITH FOOD",
        "TAKE 1 CAPSULE TWICE DAILY WITH\nFOOD\nCYCLINE MONO 100MG\nQty 28",
        "ICAPSULE BY MOUTH\nTWICE DAILY\nDOXYCYCLINE MONO 100MG CAP\nQTY 28",
    )

    // The stitched strip read once: also fragmentary, and its sig line is split by a seam.
    private val panorama = "Walmart\nDOE, JOHN\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY\nWITH FOOD\nCYCLINE MONO 100MG CAP\nQty 28\nDiscard After 08/28/2027"

    private fun consensus(): ScanConsensus = ScanConsensus().also { c -> frames.forEach { c.add(it) } }

    @Test fun `live name alone is the shattered fragment`() {
        val r = consensus().result()
        assertTrue(r.parsed.name.contains("Mono"), r.parsed.name)
        assertTrue(!r.parsed.name.contains("Monohydrate", ignoreCase = true), "the live parse alone never reaches the full name")
    }

    @Test fun `both channels plus the drug match give the merged result`() {
        val c = consensus()
        val result = c.result()
        val merged = RotateScan.combine(RealDrugs.matcher, result, c.frameFragments(), c.frameTexts, panorama)
        println("E2E match: ${merged.match.confidence} share=${"%.3f".format(merged.match.voteShare)} score=${"%.3f".format(merged.match.score)} margin=${"%.3f".format(merged.match.margin)} runnerUp=${merged.match.runnerUp?.name} ${merged.match.runnerUp?.strengthText}")

        assertEquals("Doxycycline Monohydrate", merged.name.value)
        assertEquals(FieldStatus.CLEAN, merged.name.status)
        assertTrue(merged.nameFromMatch)
        assertEquals("100 mg", merged.strength.value)
        assertEquals(FieldStatus.CLEAN, merged.strength.status)
        assertEquals("capsule", merged.form.value)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, merged.frequency.tier)
        assertEquals(MealRelation.WITH_FOOD, merged.mealRelation.value)
        assertEquals(28, merged.quantity.value)
        assertEquals("1 capsule", merged.doseText.value)
        assertTrue(merged.disputed.isEmpty(), "disputed: ${merged.disputed}")

        val draft = EntryDraft.fromMerged(merged, Anchors())
        assertEquals("Doxycycline Monohydrate", draft.name)
        assertEquals("100 mg", draft.strength)
        assertEquals("capsule", draft.form)
        assertEquals(FrequencyKind.TWICE_DAILY, draft.frequency)
        assertEquals(MealRelation.WITH_FOOD, draft.mealRelation)
        assertEquals("28", draft.quantity)
        assertTrue(draft.canContinue)
    }

    @Test fun `evidence lines are the sanitized OCR lines and carry no patient line`() {
        val c = consensus()
        val merged = RotateScan.combine(RealDrugs.matcher, c.result(), c.frameFragments(), c.frameTexts, panorama)
        val shown = merged.fields.values.flatMap { it.lines }
        assertTrue(shown.isNotEmpty())
        assertTrue(shown.none { it.contains("DOE", ignoreCase = true) && !it.contains("DOXY", ignoreCase = true) })
        assertTrue(merged.strength.lines.any { it.contains("MONO 100MG") })
    }

    @Test fun `live channel alone still matches the drug`() {
        val c = consensus()
        val merged = RotateScan.combine(RealDrugs.matcher, c.result(), c.frameFragments(), c.frameTexts, null)
        assertEquals("Doxycycline Monohydrate", merged.name.value)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(listOf(ScanSource.LIVE_SCAN), merged.frequency.sources)
    }

    @Test fun `panorama alone still matches the drug`() {
        val merged = RotateScan.combine(RealDrugs.matcher, null, emptyList(), emptyList(), panorama)
        assertEquals("Doxycycline Monohydrate", merged.name.value)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(listOf(ScanSource.LABEL_SCAN), merged.frequency.sources)
    }

    // Re-based: a dropped "twice" on the live channel used to dispute against the panorama's TWICE. The live read is now a
    // weaker (bare) tier, so the panorama's explicit count wins cleanly instead of asking the patient to arbitrate.
    @Test fun `a dropped twice on one channel is outvoted by the explicit count on the other, not a silent once`() {
        val c = ScanConsensus().also { s -> frames.map { it.replace("TWICE ", "") }.forEach { s.add(it) } }
        val merged = RotateScan.combine(RealDrugs.matcher, c.result(), c.frameFragments(), c.frameTexts, panorama)
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, merged.frequency.tier)
        assertEquals(listOf(ScanSource.LABEL_SCAN), merged.frequency.sources)
        assertTrue(EntryDraft.fromMerged(merged, Anchors()).canContinue)
    }

    @Test fun `both channels dropping twice is flagged for a closer look`() {
        val dropped = { t: String -> t.replace("TWICE ", "") }
        val c = ScanConsensus().also { s -> frames.map(dropped).forEach { s.add(it) } }
        val merged = RotateScan.combine(RealDrugs.matcher, c.result(), c.frameFragments(), c.frameTexts, dropped(panorama))
        assertEquals(FrequencyKind.ONCE_DAILY, merged.frequency.value)
        assertEquals(FieldStatus.FLAGGED, merged.frequency.status)
        assertEquals(FieldFlag.NEEDS_CLOSER_LOOK, merged.frequency.flag)
    }
}
