package com.minhtos.remindrx.domain

import org.junit.Test

class DrugMatcherTest {
    private val matcher get() = RealDrugs.matcher

    private fun report(label: String, m: DrugMatch) =
        println("MATCHER $label: ${m.confidence} ${m.entry?.name} ${m.entry?.strengthText} share=${"%.3f".format(m.voteShare)} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)} runnerUp=${m.runnerUp?.name} ${m.runnerUp?.strengthText}")

    private val monoCloud = listOf("DOXYCYCLINE MONO 100MG CAP", "NE MONO 100MG", "CYCLINE MONO", "MON")
    private val hyclCloud = listOf("DOXYCYCLINE HYCL 100MG CAP", "CYCLINE HYCLATE", "HYCL")

    // ---- real asset sanity --------------------------------------------------------------------

    private fun has(name: String, strength: Double, unit: String, form: String) =
        RealDrugs.db.entries.any { it.name.equals(name, true) && it.strength == strength && it.unit == unit && it.formClass == form }

    @Test fun `real asset has the known outpatient meds`() {
        assertTrue(has("Doxycycline Monohydrate", 100.0, "mg", "capsule"), "doxycycline monohydrate 100 mg capsule")
        assertTrue(has("Doxycycline Hyclate", 100.0, "mg", "capsule"), "doxycycline hyclate 100 mg capsule")
        assertTrue(has("Levothyroxine Sodium", 50.0, "mcg", "tablet"), "levothyroxine 50 mcg tablet")
        assertTrue(has("Lisinopril", 10.0, "mg", "tablet"), "lisinopril 10 mg tablet")
        assertTrue(RealDrugs.db.entries.any { it.name.startsWith("Metformin", true) && it.strength == 500.0 && it.unit == "mg" && it.formClass == "tablet" }, "metformin 500 mg tablet")
        assertTrue(has("Amoxicillin", 500.0, "mg", "capsule"), "amoxicillin 500 mg capsule")
    }

    @Test fun `real asset is a sane size and every entry is well formed`() {
        val n = RealDrugs.db.entries.size
        assertTrue(n in 2000..40000, "entries=$n")
        // NDC-derived entries carry NDCs and a strength; the hand-curated overlay (no NDCs) is checked on its own below.
        val (overlay, ndc) = RealDrugs.db.entries.partition { it.ndcs.isEmpty() }
        assertTrue(ndc.all { it.name.isNotBlank() && it.strength > 0 && it.unit.isNotBlank() })
        assertEquals(OVERLAY_NAMES, overlay.map { it.name to it.formClass }.sortedBy { it.first + it.second })
    }

    @Test fun `prenatal vitamins and multivitamin resolve from the shipped asset`() {
        val prenatal = RealDrugs.db.entries.filter { it.name == "Prenatal Vitamins" }
        assertEquals(listOf("capsule", "tablet"), prenatal.map { it.formClass }.sorted())
        assertTrue(prenatal.all { it.components.map { c -> c.value to c.unit } == listOf(28.0 to "mg", 0.8 to "mg") && it.strengthText == "28-0.8 mg" })
        val multi = RealDrugs.db.entries.filter { it.name == "Multivitamin" }
        assertEquals(listOf("capsule", "tablet"), multi.map { it.formClass }.sorted())
        assertTrue(multi.all { it.components.isEmpty() && it.strengthText.isEmpty() })
        assertEquals("Prenatal Vitamins", matcher.matchFragments(listOf("PRENATAL VITAMINS"), "28-0.8 mg").entry?.name)
    }

    private val OVERLAY_NAMES = listOf("Multivitamin" to "capsule", "Multivitamin" to "tablet", "Prenatal Vitamins" to "capsule", "Prenatal Vitamins" to "tablet")

    // ---- fragment clouds ----------------------------------------------------------------------

    @Test fun `mono cloud at 100 mg is doxycycline monohydrate`() {
        val m = matcher.matchFragments(monoCloud, "100 mg")
        report("mono/100", m)
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("doxycycline monohydrate", m.entry!!.name.lowercase())
        assertEquals("100 mg", m.entry!!.strengthText)
        assertEquals(MatchSource.VOTE, m.source)
        assertTrue(m.voteShare >= DrugMatcher.MIN_SHARE)
    }

    @Test fun `form hint picks the capsule entry and without one the form is ambiguous`() {
        val withHint = matcher.matchFragments(monoCloud, "100 mg", DrugMatcher.formHintOf(monoCloud.joinToString(" ")))
        assertEquals("capsule", withHint.entry!!.formClass)
        assertFalse(withHint.formAmbiguous)
        val without = matcher.matchFragments(monoCloud, "100 mg")
        assertEquals("doxycycline monohydrate", without.entry!!.name.lowercase())
        assertTrue(without.formAmbiguous, "capsule and tablet both exist for monohydrate 100 mg")
    }

    @Test fun `MONO fragments never crown hyclate`() {
        val m = matcher.matchFragments(monoCloud, "100 mg")
        assertFalse(m.entry!!.name.contains("hyclate", ignoreCase = true))
        // Even without a strength the hyclate entries must not win.
        val open = matcher.matchFragments(listOf("DOXYCYCLINE MONO 100MG CAP", "CYCLINE MONO", "NE MONO"))
        report("mono/open", open)
        assertFalse(open.entry?.name.orEmpty().contains("hyclate", ignoreCase = true))
    }

    @Test fun `HYCL fragments crown hyclate`() {
        val m = matcher.matchFragments(hyclCloud, "100 mg")
        report("hycl/100", m)
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("doxycycline hyclate", m.entry!!.name.lowercase())
    }

    @Test fun `strength pruning keeps a 100 mg entry from winning at 50 mg`() {
        val m = matcher.matchFragments(monoCloud, "50 mg")
        report("mono/50", m)
        assertTrue(m.entry == null || m.entry!!.strength == 50.0, "winner ${m.entry}")
        assertTrue(m.leader == null || m.leader!!.strength == 50.0)
    }

    @Test fun `unrelated fragments give no match`() {
        val m = matcher.matchFragments(listOf("WALMART PHARMACY", "DOE, JOHN", "345 MAIN ST SPRINGFIELD", "TAKE 1 CAPSULE"))
        report("unrelated", m)
        assertEquals(MatchConfidence.NONE, m.confidence)
        assertNull(m.entry)
    }

    @Test fun `unrelated fragments with a strength still give no match`() {
        val m = matcher.matchFragments(listOf("ZZQX WALMART", "JOHN DOE"), "100 mg")
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `a lone ambiguous fragment is not confident`() {
        val m = matcher.matchFragments(listOf("MON"), "100 mg")
        report("lone MON", m)
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `panorama read outvotes noisy frames`() {
        val frames = listOf("NE MONO 100MG", "CYCLINE HYCL", "MON").map { DrugMatcher.Source(listOf(it)) }
        val panorama = DrugMatcher.Source(listOf("DOXYCYCLINE MONOHYDRATE 100 MG CAPSULE"), DrugMatcher.PANORAMA_WEIGHT)
        val m = matcher.match(frames + panorama, "100 mg", "capsule")
        report("pano outvotes", m)
        assertEquals("doxycycline monohydrate", m.entry?.name?.lowercase())
    }

    @Test fun `common single drugs match from a clean fragment`() {
        val lisinopril = matcher.matchFragments(listOf("LISINOPRIL 10 MG TABLET", "LISINOPRIL 10MG"), "10 mg")
        assertEquals("lisinopril", lisinopril.entry?.name?.lowercase())
        val levo = matcher.matchFragments(listOf("LEVOTHYROXINE SODIUM 50 MCG", "LEVOTHYROXINE 50MCG"), "50 mcg")
        assertEquals("levothyroxine sodium", levo.entry?.name?.lowercase())
    }

    // ---- NDC anchor ---------------------------------------------------------------------------

    @Test fun `NDC anchor wins outright when the number is legible`() {
        val db = RealDrugs.db
        // An entry whose first product NDC belongs to exactly one drug identity.
        val target = db.entries.first { e ->
            val key = e.ndcs.first()
            key.length == 8 && db.byNdc.getValue(key).map { db.entries[it] }.map { it.name.lowercase() + it.strength + it.unit }.distinct().size == 1
        }
        val key = target.ndcs.first()
        val text = "WALMART PHARMACY\nNDC ${key.substring(0, 4)}-${key.substring(4)}-01\nJOHN DOE"
        val m = matcher.match(listOf(DrugMatcher.Source(listOf("QQQ ZZZ"))), null, null, listOf(text))
        report("ndc", m)
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals(MatchSource.NDC_ANCHOR, m.source)
        assertEquals(target.name.lowercase(), m.entry!!.name.lowercase())
        assertEquals(target.strength, m.entry!!.strength)
    }

    @Test fun `NDC anchor beats misleading fragments`() {
        val db = RealDrugs.db
        val lisinopril = db.entries.first { it.name.equals("Lisinopril", true) && it.strength == 10.0 && it.formClass == "tablet" }
        val key = lisinopril.ndcs.first { db.byNdc.getValue(it).map { i -> db.entries[i].let { e -> e.name.lowercase() + e.strength + e.unit } }.distinct().size == 1 }
        val a = if (key.length == 9) key.substring(0, 5) else key.substring(0, 4)
        val b = key.substring(a.length)
        val m = matcher.match(listOf(DrugMatcher.Source(listOf("DOXYCYCLINE MONO 100MG"))), "100 mg", null, listOf("NDC $a-$b-02"))
        assertEquals(MatchSource.NDC_ANCHOR, m.source)
        assertEquals("lisinopril", m.entry!!.name.lowercase())
    }

    @Test fun `an NDC that is not in the list is ignored`() {
        val m = matcher.match(listOf(DrugMatcher.Source(listOf("QQQ ZZZ"))), null, null, listOf("NDC 9999-9999-01"))
        assertEquals(MatchConfidence.NONE, m.confidence)
    }

    @Test fun `ndcKeys reads hyphenated and plain NDC forms only`() {
        assertEquals(setOf("00933109"), DrugMatcher.ndcKeys("NDC 0093-3109-01"))
        assertEquals(setOf("500900709"), DrugMatcher.ndcKeys("50090-0709-0"))
        assertTrue(DrugMatcher.ndcKeys("call 800-555-1234").isEmpty())
        assertTrue(DrugMatcher.ndcKeys("Rx 0000000 qty 28").isEmpty())
        assertTrue(DrugMatcher.ndcKeys("NDC: 0093310901").containsAll(listOf("00933109")))
    }

    // ---- helpers ------------------------------------------------------------------------------

    @Test fun `parseStrength and formHint`() {
        assertEquals(100.0 to "mg", DrugMatcher.parseStrength("100 mg"))
        assertEquals(0.5 to "mg", DrugMatcher.parseStrength("0.5mg"))
        assertNull(DrugMatcher.parseStrength("lots"))
        assertEquals("capsule", DrugMatcher.formHintOf("1 capsule"))
        assertEquals("tablet", DrugMatcher.formHintOf("TAKE 2 TABS"))
        assertNull(DrugMatcher.formHintOf("hello"))
        assertEquals(listOf("DOXYCYCLINE MONO"), DrugMatcher.sourceOf("DOXYCYCLINE MONO 100MG CAP\nQty 28").fragments)
    }

    @Test fun `tokenSim rewards prefixes and substrings and rejects noise`() {
        assertTrue(DrugMatcher.tokenSim("mono", "monohydrate") > 0.75)
        assertTrue(DrugMatcher.tokenSim("cycline", "doxycycline") > 0.85)
        assertEquals(0.0, DrugMatcher.tokenSim("mono", "hyclate"))
        assertEquals(0.0, DrugMatcher.tokenSim("mon", "doxycycline"))
        assertTrue(DrugMatcher.tokenSim("doxycyclinel", "doxycycline") > 0.9)
    }
}
