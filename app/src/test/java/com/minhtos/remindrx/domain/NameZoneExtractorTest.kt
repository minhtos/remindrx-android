package com.minhtos.remindrx.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Name-zone rules, plus the device-test-#1 regression (sanitized: placeholder patient, Rx and phone numbers). */
class NameZoneExtractorTest {
    private fun names(text: String) = NameZoneExtractor.candidates(text).map { it.name }

    // ---- zone rules ---------------------------------------------------------------------------

    @Test fun `name is the letters before the strength with its strength and form`() {
        val c = NameZoneExtractor.candidates("DOXYCYCLINE MONO 100MG CAP").single()
        assertEquals(NameCandidate("DOXYCYCLINE MONO", "100 mg", "capsule"), c)
    }

    @Test fun `strength opening its line reads the line above`() {
        assertEquals(listOf("METFORMIN"), names("METFORMIN\n500 MG TABLET"))
        assertEquals(listOf("CYCLINE MONO"), names("CYCLINE MONO\n0 100MG CAP ZYD"))
    }

    @Test fun `line above is not read when the strength line has its own name or the line above is furniture or a strength line`() {
        assertEquals(listOf("LISINOPRIL"), names("DOE, JOHN\nLISINOPRIL 10 MG"))
        assertEquals(emptyList<String>(), names("Rx 0000000\n500 MG TABLET"))
        assertEquals(listOf("METFORMIN"), names("METFORMIN 500 MG\n250 MG"))
    }

    @Test fun `merged line pollution is decontaminated`() {
        assertEquals(listOf("DOXYCYCLINE MONO"), names("BY MOUTH TWICE DAILY DOXYCYCLINE MONO 100MG CAP"))
        assertEquals(listOf("DOXYCYCLINE MONO"), names("DOXYCYCLINE MONO WITH FOOD EVERY MORNING 100MG CAP"))
    }

    @Test fun `a line left with no name abstains`() {
        assertEquals(emptyList<String>(), names("MOUTH TWICE 100MG"))
        assertEquals(emptyList<String>(), names("TAKE 1 TABLET BY MOUTH 500 MG"))
        // Letters existed before the strength, so the line above (the patient name) is NOT pulled in.
        assertEquals(emptyList<String>(), names("DOE, JOHN\nBY MOUTH TWICE 100MG"))
    }

    @Test fun `furniture lines are never candidates`() {
        for (line in listOf(
            "CALL 555-123-4567 FOR 100MG REFILLS", "(555) 123-4567 PHARMACY 100MG", "FILLED 08/28/2027 METFORMIN 500MG",
            "Rx 0000000 METFORMIN 500MG", "QTY 28 METFORMIN 500MG", "DISCARD AFTER 08/28/27 500MG", "WALMART PHARMACY 500MG",
            "KEEP OUT OF REACH 500MG", "DO NOT POUR DOWN SINK OR DRAIN 500MG", "SHAKE WELL 250MG", "WARNING MAY CAUSE DROWSINESS 5MG",
            "EXPIRES 2027 METFORMIN 500MG",
        )) assertEquals(line, emptyList<String>(), names(line))
    }

    @Test fun `sig lines without a strength are not anchors`() {
        assertEquals(emptyList<String>(), names("TAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nMOUTH TWICE"))
    }

    @Test fun `best name is the most frequent then the longest`() {
        assertEquals("CYCLINE MONO", NameZoneExtractor.bestName("CYCLINE MONO 100MG\nDOXYCYCLINE MONO 100MG\nCYCLINE MONO 100MG"))
        assertEquals("DOXYCYCLINE MONO", NameZoneExtractor.bestName("CYCLINE MONO 100MG\nDOXYCYCLINE MONO 100MG"))
        assertEquals(null, NameZoneExtractor.bestName("TAKE 1 TABLET DAILY"))
    }

    // ---- bare-number anchor (unit-split strength) ---------------------------------------------

    private fun names(text: String, known: String?) = NameZoneExtractor.candidates(text, known).map { it.name }

    @Test fun `bare number equal to the known strength anchors the line`() {
        val c = NameZoneExtractor.candidates("OXYCYCLINE MONO 100", "100 mg").single()
        assertEquals(NameCandidate("OXYCYCLINE MONO", "100 mg", null), c)
    }

    @Test fun `bare number that is not the known strength anchors nothing`() {
        assertEquals(emptyList<String>(), names("OXYCYCLINE MONO 100", "50 mg"))
        assertEquals(emptyList<String>(), names("OXYCYCLINE MONO 100\nMG CAP", "50 mg"))
    }

    @Test fun `with unknown strength the next line opening with a unit or form anchors`() {
        assertEquals(listOf("OXYCYCLINE MONO"), names("OXYCYCLINE MONO 100\nMG CAP ZYD", null))
        assertEquals(listOf("OXYCYCLINE MONO"), names("OXYCYCLINE MONO 100\nCAP", null))
        assertEquals(emptyList<String>(), names("OXYCYCLINE MONO 100\nZYD LABS", null))
        assertEquals(emptyList<String>(), names("OXYCYCLINE MONO 100", null))
    }

    @Test fun `a quantity or date fragment is not an anchor`() {
        assertEquals(emptyList<String>(), names("DOXYCYCLINE MONO 28", "100 mg"))
        assertEquals(emptyList<String>(), names("SUPPLY OF 28\nZYD LABS", "100 mg"))
        assertEquals(emptyList<String>(), names("SUPPLY OF 28", "100 mg"))
        assertEquals(emptyList<String>(), names("QTY 28\nMG CAP", null))
    }

    @Test fun `bare-number lines keep the cleaning and furniture rules`() {
        assertEquals(listOf("OXYCYCLINE MONO"), names("BY MOUTH TWICE DAILY OXYCYCLINE MONO 100", "100 mg"))
        assertEquals(emptyList<String>(), names("MOUTH TWICE 100", "100 mg"))
        assertEquals(emptyList<String>(), names("WALMART PHARMACY 100", "100 mg"))
        assertEquals(emptyList<String>(), names("100", "100 mg"))
    }

    // ---- unit-split regression: device-test-#3 shapes (sanitized) -----------------------------

    private val splitFrames = listOf(
        "Walmart\nPharmacy\n(555) 555-0100\nRx 0000000\nDOE, JOHN\nOXYCYCLINE MONO 100\nTAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD",
        "ONO 100MG CAP ZYD\nKEEP OUT OF REACH OF CHILDREN",
        "TAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nE MONO 100MG CAP\nQty 28",
        "OXYCYCLINE MONO 100\nDISCARD AFTER 08/28/27",
        "ONO 100MG CAP ZYD\nTWICE DAILY",
        "DOE, JOHN\nDO NOT POUR DOWN SINK OR DRAIN\n(555) 555-0100",
    )

    @Test fun `unit-split name line makes the drug the matcher's leader once the strength is threaded through`() {
        val c = ScanConsensus().also { s -> splitFrames.forEach { s.add(it) } }
        val result = c.result()
        assertEquals("100 mg", result.parsed.strength)
        val m = RotateScan.match(RealDrugs.matcher, result, c.frameFragments(result.parsed.strength), c.frameTexts, null)
        assertEquals("Doxycycline Monohydrate", m.leader?.displayName)
    }

    // ---- device-test-#1 regression (sanitized) ------------------------------------------------

    private val deviceFrames = listOf(
        "Walmart\nPharmacy\n(555) 555-0100\nRx 0000000\nDOE, JOHN\nBY MOUTH TWICE DAILY WITH FOOD\nCYCLINE E MONO 100MG\nDO NOT POUR DOWN SINK OR DRAIN\n08/28/2027",
        "MOUTH TWICE\n0 100MG CAP ZYD\nKEEP OUT OF REACH OF CHILDREN",
        "TAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nDOXYCYCLINE MONO 100MG CAP\nQty 28",
        "MOUTH TWICE\nDISCARD AFTER 08/28/27\nQty 28",
        "CYCLINE E MONO 100MG\nTWICE DAILY",
        "DOE, JOHN\nDO NOT POUR DOWN SINK OR DRAIN\n(555) 555-0100",
    )

    @Test fun `device test 1 zones exclude directions and furniture`() {
        val all = deviceFrames.flatMap { names(it) }
        assertTrue(all.isNotEmpty())
        assertTrue(all.toString(), all.all { "MOUTH" !in it && "TWICE" !in it && "DOE" !in it && "POUR" !in it && "WALMART" !in it })
        assertEquals(emptyList<String>(), names(deviceFrames[3]))
        assertEquals(emptyList<String>(), names(deviceFrames[5]))
    }

    @Test fun `device test 1 matcher crowns doxycycline monohydrate`() {
        val m = RealDrugs.matcher.match(deviceFrames.map { DrugMatcher.sourceOf(it) }, "100 mg", "capsule", deviceFrames)
        println("REGRESSION match: ${m.confidence} share=${"%.3f".format(m.voteShare)} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)} runnerUp=${m.runnerUp?.displayName}")
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("Doxycycline Monohydrate", m.entry?.displayName)
    }

    @Test fun `device test 1 parser fallback name is a doxycycline fragment never Mouth Twice`() {
        val whole = LabelParser.parse(deviceFrames.joinToString("\n"))
        assertNotEquals("Mouth Twice", whole.name)
        assertTrue(whole.name, whole.name.lowercase().contains("cycline"))
        assertEquals("100 mg", whole.strength)
        for (frame in deviceFrames) assertNotEquals("Mouth Twice", LabelParser.parse(frame).name)
        // The consensus of the per-frame parses: the same.
        val consensus = ScanConsensus().also { c -> deviceFrames.forEach { c.add(it) } }.result()
        assertTrue(consensus.parsed.name, consensus.parsed.name.lowercase().contains("cycline"))
    }

    // ---- dilution -----------------------------------------------------------------------------

    @Test fun `junk frames abstain and do not dilute three name frames`() {
        val junk = List(20) { i ->
            listOf(
                "TAKE 1 CAPSULE BY MOUTH TWICE DAILY WITH FOOD\nMOUTH TWICE",
                "DOE, JOHN\nDO NOT POUR DOWN SINK OR DRAIN\n(555) 555-0100",
                "Walmart Pharmacy\nRx 0000000 Qty 28\n08/28/2027",
            )[i % 3]
        }
        val nameFrames = listOf("CYCLINE E MONO 100MG", "DOXYCYCLINE MONO 100MG CAP", "0 100MG CAP\nCYCLINE MONO")
        val texts = junk + nameFrames
        val m = RealDrugs.matcher.match(texts.map { DrugMatcher.sourceOf(it) }, "100 mg", "capsule", texts)
        println("DILUTION match: ${m.confidence} share=${"%.3f".format(m.voteShare)} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)}")
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("Doxycycline Monohydrate", m.entry?.displayName)
        assertTrue(junk.all { DrugMatcher.sourceOf(it).fragments.isEmpty() })
    }

    // ---- panorama absence reason --------------------------------------------------------------

    @Test fun `panorama status is derived from the stitcher outcome`() {
        assertEquals(PanoramaStatus.PRESENT, PanoramaStatus.of(12, true))
        assertEquals(PanoramaStatus.NO_FRAMES_ACCEPTED, PanoramaStatus.of(0, false))
        assertEquals(PanoramaStatus.STRIP_TOO_SHORT, PanoramaStatus.of(3, false))
    }

    @Test fun `merge records why no panorama took part`() {
        val frames = deviceFrames.take(3)
        val c = ScanConsensus().also { s -> frames.forEach { s.add(it) } }
        fun status(text: String?, given: PanoramaStatus?) =
            RotateScan.combine(RealDrugs.matcher, c.result(), c.frameFragments(), c.frameTexts, text, given).panoramaStatus
        assertEquals(PanoramaStatus.PRESENT, status("DOXYCYCLINE MONO 100MG CAP", PanoramaStatus.PRESENT))
        assertEquals(PanoramaStatus.STRIP_TOO_SHORT, status(null, PanoramaStatus.STRIP_TOO_SHORT))
        assertEquals(PanoramaStatus.NO_FRAMES_ACCEPTED, status(null, PanoramaStatus.NO_FRAMES_ACCEPTED))
        assertEquals(PanoramaStatus.NO_FRAMES_ACCEPTED, status(null, null))
        assertEquals(PanoramaStatus.STRIP_UNREADABLE, status("  ", PanoramaStatus.PRESENT))
    }
}
