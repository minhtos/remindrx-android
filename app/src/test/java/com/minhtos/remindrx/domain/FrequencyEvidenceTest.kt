package com.minhtos.remindrx.domain

import org.junit.Test

/** Parser evidence tiers: additive, and they never change which frequency the parser returns. */
class FrequencyEvidenceTest {
    private fun parse(sig: String) = LabelParser.parse("DRUGNAME 10 MG\n$sig")

    @Test fun `explicit once and twice`() {
        val once = parse("Take 1 tablet by mouth once daily")
        assertEquals(FrequencyKind.ONCE_DAILY, once.frequency)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, once.frequencyEvidence)
        val oneTime = parse("Take 1 tablet 1 time daily")
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, oneTime.frequencyEvidence)
        val twice = parse("Take 1 tablet twice daily")
        assertEquals(FrequencyKind.TWICE_DAILY, twice.frequency)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, twice.frequencyEvidence)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, parse("Take 1 tablet 2 times daily").frequencyEvidence)
    }

    @Test fun `TID and QID tokens are explicit`() {
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, parse("Take 1 tablet TID").frequencyEvidence)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, parse("Take 1 tablet QID").frequencyEvidence)
        assertEquals(FrequencyEvidence.EXPLICIT_COUNT, parse("Take 1 tablet weekly").frequencyEvidence)
    }

    @Test fun `bare daily with a singular anchor is anchored`() {
        val bedtime = parse("Take 1 tablet daily at bedtime")
        assertEquals(FrequencyKind.ONCE_DAILY, bedtime.frequency)
        assertEquals(FrequencyEvidence.ANCHORED_DAILY, bedtime.frequencyEvidence)
        assertEquals(FrequencyEvidence.ANCHORED_DAILY, parse("Take 1 tablet daily in the morning").frequencyEvidence)
        assertEquals(FrequencyEvidence.ANCHORED_DAILY, parse("Take 1 tablet every night").frequencyEvidence)
    }

    @Test fun `bare daily with no anchor is bare`() {
        val p = parse("Take 1 capsule daily with food")
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertEquals(FrequencyEvidence.BARE_DAILY, p.frequencyEvidence)
    }

    @Test fun `no frequency token stays unset with NONE`() {
        listOf("Take 1 tablet with food", "Take 1 tablet as needed", "Take 1 tablet every 8 hours", "").forEach { sig ->
            val p = parse(sig)
            assertNull(p.frequency, sig)
            assertEquals(FrequencyEvidence.NONE, p.frequencyEvidence, sig)
        }
    }

    @Test fun `tier never changes the frequency the parser returns`() {
        // The same label text parsed before this change gave these values; the tiers are extra evidence only.
        assertEquals(FrequencyKind.TWICE_DAILY, parse("Take 1 tablet twice daily").frequency)
        assertEquals(FrequencyKind.ONCE_DAILY, parse("Take 1 tablet daily").frequency)
        assertNull(parse("Take 1 tablet twice daily and three times daily").frequency)
        assertEquals(FrequencyEvidence.NONE, parse("Take 1 tablet twice daily and three times daily").frequencyEvidence)
    }
}
