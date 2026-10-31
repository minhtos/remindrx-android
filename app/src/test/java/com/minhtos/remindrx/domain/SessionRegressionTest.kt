package com.minhtos.remindrx.domain

import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Device-test-#3 regression (sanitized, supersedes the parked merge-time Fix-2 test): the live layer converges, then Done
 * used to recompute the name from scratch and lose it ("Ono" / "Mono"). Progressively fed through the session machinery,
 * the locks carry the session's own best state into the Done merge.
 */
class SessionRegressionTest {
    // Fragment shapes of the filmed Rotate run: split name lines, curved-label fragments, sig lines, furniture.
    private val frames = listOf(
        "Walmart\nPharmacy\n(555) 555-0100\nRx 0000000\nDOE, JOHN\nOXYCYCLINE MONO 100\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD",
        "ONO 100MG CAP ZYD\nKEEP OUT OF REACH OF CHILDREN",
        "TAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nE MONO 100MG CAP\nQty 28",
        "OXYCYCLINE MONO 100\nDISCARD AFTER 08/28/27",
        "ONO 100MG CAP ZYD\nTWICE DAILY",
        "DOE, JOHN\nDO NOT POUR DOWN SINK OR DRAIN\n(555) 555-0100",
    )
    private val cycle = frames + frames + frames + frames // 24 frames: well past the 10-frame stability window

    private fun session() = LiveSession().also { it.frames(cycle) }

    @Test fun `the live layer converges and locks while Done recompute alone would not name the drug`() {
        val s = session()
        val st = s.locks.state()
        assertEquals("100 mg", st.strength?.value)
        assertEquals(FrequencyKind.TWICE_DAILY, st.frequency?.value)
        val snap = st.snapshot
        assertNotNull(snap, "a leader snapshot was locked during the live cadence")
        println("SESSION lock-time snapshot: tier=${snap!!.tier} aggregate=${"%.3f".format(snap.aggregate)} share=${"%.3f".format(snap.share)} margin=${"%.3f".format(snap.margin)} entry=${snap.entry.displayName}")
        assertEquals("Doxycycline Monohydrate", snap.entry.displayName)
        // Without the locks, the same final pass lacks the name (the failure Minh filmed).
        val r = s.consensus.result()
        val recompute = RotateScan.combine(RealDrugs.matcher, r, s.consensus.frameFragments("100 mg"), s.consensus.frameTexts, null)
        println("SESSION recompute-only name: ${recompute.name.value} ${recompute.name.status} aggregate=${"%.3f".format(recompute.match.score)} ${recompute.match.confidence}")
        assertNotEquals("Doxycycline Monohydrate", recompute.name.value)
    }

    @Test fun `Done with no panorama names the locked leader flagged - never Ono or Mono`() {
        val merged = session().done(null)
        assertEquals("Doxycycline Monohydrate", merged.name.value)
        assertNotEquals("Ono", merged.name.value)
        assertNotEquals("Mono", merged.name.value)
        assertEquals(FieldStatus.FLAGGED, merged.name.status)
        assertEquals(FieldFlag.CHECK_CAREFULLY, merged.name.flag)
        assertEquals(listOf(ScanSource.BEST_MATCH), merged.name.sources)
        // The other locked fields come through from the scan.
        assertEquals("100 mg", merged.strength.value)
        assertEquals(FrequencyKind.TWICE_DAILY, merged.frequency.value)
        assertEquals(FieldStatus.CLEAN, merged.frequency.status)
        assertTrue(merged.disputed.isEmpty(), merged.disputed.toString())
    }

    @Test fun `Done where the panorama read agrees keeps the drug and is clean or tier-consistent`() {
        val panorama = "Walmart\nDOE, JOHN\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nDOXYCYCLINE MONOHYDRATE 100 MG CAP\nQty 28\nDiscard After 08/28/2027"
        val merged = session().done(panorama)
        assertEquals("Doxycycline Monohydrate", merged.name.value)
        println("SESSION with panorama: ${merged.name.status} ${merged.name.sources} final=${merged.match.confidence} aggregate=${"%.3f".format(merged.match.score)}")
        // Tier-consistent: CLEAN only when the final match was confident for the same drug, else flagged like the no-panorama case.
        if (merged.match.confidence == MatchConfidence.CONFIDENT) assertEquals(FieldStatus.CLEAN, merged.name.status)
        else assertEquals(FieldStatus.FLAGGED, merged.name.status)
        assertEquals("100 mg", merged.strength.value)
        assertTrue(merged.disputed.isEmpty(), merged.disputed.toString())
    }

    @Test fun `an all-sub-floor fragment session locks no leader and the fragment fallback still applies`() {
        val junk = listOf("XQZVW 100MG CAP\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY", "QQJX 100MG CAP\nQty 28", "XQZVW 100MG\nTWICE DAILY")
        val s = LiveSession()
        s.frames(junk + junk + junk + junk)
        assertNull(s.locks.state().snapshot, "no leader scored above the vote floor")
        val merged = s.done(null)
        assertEquals(FieldStatus.FLAGGED, merged.name.status)
        assertEquals(FieldFlag.CHECK_CAREFULLY, merged.name.flag)
        assertTrue(ScanSource.BEST_MATCH !in merged.name.sources && ScanSource.DRUG_MATCH !in merged.name.sources, merged.name.sources.toString())
        assertTrue(!merged.name.value.isNullOrBlank(), "the parsed fragment name stays as today")
    }

    @Test fun `a wrong-drug fragment cloud at the same strength locks that drug's leader - locks are honest`() {
        val wrong = listOf(
            "MINOCYCLINE 100MG CAP\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD", "MINOCYCLINE 100 MG\nQty 28", "NOCYCLINE 100MG CAP\nTWICE DAILY",
        )
        val s = LiveSession()
        s.frames(wrong + wrong + wrong + wrong)
        val snap = s.locks.state().snapshot
        assertNotNull(snap)
        assertTrue(snap!!.entry.displayName.contains("Minocycline", ignoreCase = true), snap.entry.displayName)
        val merged = s.done(null)
        assertTrue(merged.name.value!!.contains("Minocycline", ignoreCase = true), merged.name.value)
        // The guard against a wrong lock is the check read: LockedMergeTest covers a final confident match for another drug.
    }
}
