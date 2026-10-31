package com.minhtos.remindrx.domain

import org.junit.Test

/** Multi-component strengths ("28-0.8MG", "10/25MG"): asset shape, parser, name-zone anchor, matcher comparison, distinctiveness. */
class MultiComponentTest {
    private fun comps(vararg c: Pair<Double, String>) = c.map { StrengthComponent(it.first, it.second) }

    private fun entry(name: String, vararg c: Pair<Double, String>, form: String = "tablet", brands: List<String> = emptyList()) =
        DrugEntry(name, brands, c[0].first, c[0].second, form, listOf("9" + name.hashCode()), comps(*c))

    private fun parse(text: String) = LabelParser.parse(text)

    // ---- asset shape ----------------------------------------------------------------------------

    @Test fun `the asset parser reads k as the component list and falls back to s and u`() {
        val db = DrugDatabase.parse(
            """[{"n":"Lisinopril and Hydrochlorothiazide","b":[],"s":10,"u":"mg","f":"tablet","c":["1"],"k":[[10,"mg"],[12.5,"mg"]]},
                {"n":"Lisinopril","b":[],"s":10,"u":"mg","f":"tablet","c":["2"]}]""",
        )
        assertEquals(comps(10.0 to "mg", 12.5 to "mg"), db.entries[0].components)
        assertEquals("10-12.5 mg", db.entries[0].strengthText)
        assertEquals(comps(10.0 to "mg"), db.entries[1].components)
        assertEquals("10 mg", db.entries[1].strengthText)
        assertEquals("10.0mg", db.entries[1].strengthKey, "a single strength keeps its pre-components identity")
    }

    @Test fun `mixed-unit components show each unit`() {
        assertEquals("5 mg-100 mcg", entry("Combo", 5.0 to "mg", 100.0 to "mcg").strengthText)
    }

    // ---- parser ---------------------------------------------------------------------------------

    @Test fun `multi-component strengths keep every component and the label's own separators`() {
        assertEquals("28-0.8 mg", parse("L VITAMINS 28-0.8MG TABS").strength)
        assertEquals("10/25 mg", parse("LISINOPRIL-HCTZ 10/25MG TAB").strength)
        assertEquals("10-25 mg", parse("LISINOPRIL-HCTZ 10-25 MG TAB").strength)
        assertEquals("10/25 mg", parse("LISINOPRIL-HCTZ 10 / 25 mg TAB").strength)
        assertEquals("20/12.5 mg", parse("LISINOPRIL-HCTZ 20/12.5MG").strength)
    }

    @Test fun `single-component strengths are unchanged`() {
        assertEquals("100 mg", parse("DOXYCYCLINE MONO 100MG CAP").strength)
        assertEquals("0.8 mg", parse("FOLIC ACID 0.8 MG").strength)
        assertEquals("50 mcg", parse("LEVOTHYROXINE 50MCG").strength)
    }

    @Test fun `a multi-component strength with an OCR confusable is blank - the last component never stands alone`() {
        assertEquals("", parse("L VITAMINS 28-O.8MG TABS").strength)
        assertEquals("", parse("LISINOPRIL-HCTZ 1O/25MG").strength)
    }

    @Test fun `the name-zone anchor treats a multi-component strength like a single one`() {
        val c = NameZoneExtractor.candidates("L VITAMINS 28-0.8MG TABS").single()
        assertEquals("VITAMINS", c.name)
        assertEquals("28-0.8 mg", c.strength)
        assertEquals("tablet", c.form)
        val wrapped = NameZoneExtractor.candidates("PRENATAL VITAMINS\n28-0.8MG TABS").single()
        assertEquals("PRENATAL VITAMINS", wrapped.name)
        assertEquals("28-0.8 mg", wrapped.strength)
        assertEquals("LISINOPRIL HCTZ", NameZoneExtractor.candidates("LISINOPRIL HCTZ 10/25MG TAB").single().name)
        assertEquals("10/25 mg", NameZoneExtractor.candidates("LISINOPRIL HCTZ 10/25MG TAB").single().strength)
    }

    @Test fun `parseComponents reads single and multi strengths`() {
        assertEquals(comps(100.0 to "mg"), DrugMatcher.parseComponents("100 mg"))
        assertEquals(comps(28.0 to "mg", 0.8 to "mg"), DrugMatcher.parseComponents("28-0.8 mg"))
        assertEquals(comps(10.0 to "mg", 25.0 to "mg"), DrugMatcher.parseComponents("10/25MG"))
        assertNull(DrugMatcher.parseComponents("10 mg/25"))
        assertNull(DrugMatcher.parseComponents("28-O.8 mg"))
        assertNull(DrugMatcher.parseStrength("28-0.8 mg"), "parseStrength stays single-component")
    }

    // ---- matcher: component sets ----------------------------------------------------------------

    private val prenatal = entry("Prenatal Vitamins", 28.0 to "mg", 0.8 to "mg")
    private val db = DrugDatabase(listOf(prenatal, entry("Folic Acid", 0.8 to "mg"), entry("Iron", 28.0 to "mg"), entry("Lisinopril", 10.0 to "mg")))
    private val matcher = DrugMatcher(db)

    @Test fun `equal components vote at full weight and a subset sighting votes at reduced weight without pruning`() {
        val full = matcher.matchFragments(listOf("PRENATAL VITAMINS"), "28-0.8 mg")
        assertEquals(MatchConfidence.CONFIDENT, full.confidence)
        assertEquals("Prenatal Vitamins", full.entry?.name)
        // Frame saw only the 0.8 part: candidates are Prenatal (subset) and Folic Acid (exact); prenatal still leads on the name.
        val part = matcher.matchFragments(listOf("PRENATAL VITAMINS"), "0.8 mg")
        assertEquals("Prenatal Vitamins", part.leader?.name, "a partial sighting is not pruned")
        assertTrue(part.score < full.score, "partial ${part.score} < full ${full.score}")
        assertTrue(Math.abs(part.score - full.score * 0.85) < 1e-9, "reduced by the subset factor: ${part.score} vs ${full.score}")
    }

    @Test fun `a frame component the entry lacks contradicts and prunes it`() {
        val m = matcher.matchFragments(listOf("PRENATAL VITAMINS"), "28-5 mg")
        assertEquals(MatchConfidence.NONE, m.confidence)
        assertNull(m.leader, "28 and 5 together match no entry")
        val wrongPair = matcher.matchFragments(listOf("PRENATAL VITAMINS"), "28-0.4 mg")
        assertNull(wrongPair.leader, "0.4 is not a prenatal component")
        // A single frame component the entry lacks prunes too.
        assertNull(matcher.matchFragments(listOf("PRENATAL VITAMINS"), "10 mg").leader?.takeIf { it.name == "Prenatal Vitamins" })
    }

    @Test fun `a multi-component frame never matches a single-component entry`() {
        val m = matcher.matchFragments(listOf("FOLIC ACID"), "28-0.8 mg")
        assertNull(m.leader?.takeIf { it.name == "Folic Acid" })
    }

    // ---- matcher: token distinctiveness ---------------------------------------------------------

    private val vitaminDb = DrugDatabase(
        listOf(
            entry("Prenatal Vitamins", 28.0 to "mg", 0.8 to "mg"),
            entry("Multivitamins With Fluoride", 0.25 to "mg", 60.0 to "mg"),
            entry("Vitamins B Complex", 50.0 to "mg", 1.0 to "mg"),
            entry("Vitamins Retinol Cholecalciferol", 5000.0 to "iu", 400.0 to "iu"),
            entry("Chewable Vitamins Iron", 15.0 to "mg", 10.0 to "mg"),
            entry("Senior Vitamins", 20.0 to "mg", 2.0 to "mg"),
            entry("Lisinopril", 10.0 to "mg"), entry("Metformin", 500.0 to "mg"), entry("Atorvastatin", 20.0 to "mg"),
        ),
    )
    private val vitaminMatcher = DrugMatcher(vitaminDb)

    @Test fun `a VITAMINS-only cloud does not crown a random vitamin entry`() {
        val m = vitaminMatcher.matchFragments(listOf("VITAMINS", "VITAMINS TABS", "L VITAMINS"))
        assertEquals(MatchConfidence.NONE, m.confidence, "score=${m.score} margin=${m.margin}")
        assertNull(m.entry)
    }

    @Test fun `a rare token outweighs a generic one for the same entry`() {
        val rare = vitaminMatcher.matchFragments(listOf("PRENATAL"))
        val generic = vitaminMatcher.matchFragments(listOf("VITAMINS"))
        println("DISTINCT PRENATAL score=${"%.3f".format(rare.score)} margin=${"%.3f".format(rare.margin)}  VITAMINS score=${"%.3f".format(generic.score)} margin=${"%.3f".format(generic.margin)}")
        assertEquals("Prenatal Vitamins", rare.leader?.name)
        assertEquals(MatchConfidence.CONFIDENT, rare.confidence, "PRENATAL alone names the entry")
        assertTrue(rare.score > generic.score, "rare ${rare.score} > generic ${generic.score}")
    }

    // ---- real asset -----------------------------------------------------------------------------

    @Test fun `the shipped asset resolves a fixed-dose combination by its components`() {
        val lisinopHctz = RealDrugs.db.entries.filter { it.name.equals("Lisinopril and Hydrochlorothiazide", true) && it.formClass == "tablet" }
        assertTrue(lisinopHctz.any { it.components == comps(10.0 to "mg", 12.5 to "mg") }, "10/12.5 present")
        assertTrue(lisinopHctz.any { e -> e.components.toSet() == comps(20.0 to "mg", 25.0 to "mg").toSet() }, "20/25 present")
        val abbreviated = RealDrugs.matcher.matchFragments(listOf("LISINOPRIL HCTZ"), "20/12.5 mg")
        println("ASSET lisinopril-hctz abbreviated: ${abbreviated.confidence} leader=${abbreviated.leader?.name} ${abbreviated.leader?.strengthText} runnerUp=${abbreviated.runnerUp?.name} score=${"%.3f".format(abbreviated.score)} margin=${"%.3f".format(abbreviated.margin)}")
        val m = RealDrugs.matcher.matchFragments(listOf("LISINOPRIL AND HYDROCHLOROTHIAZIDE", "LISINOPRIL HYDROCHLOROTHIAZIDE"), "20/12.5 mg")
        println("ASSET lisinopril-hctz 20/12.5: ${m.confidence} ${m.entry?.name} ${m.entry?.strengthText} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)}")
        assertEquals(MatchConfidence.CONFIDENT, m.confidence)
        assertEquals("lisinopril and hydrochlorothiazide", m.entry?.name?.lowercase()?.removeSuffix(" tablets"))
        assertEquals(setOf(20.0, 12.5), m.entry!!.components.map { it.value }.toSet())
        // Component order is not significant: the label may print either.
        val swapped = RealDrugs.matcher.matchFragments(listOf("LISINOPRIL AND HYDROCHLOROTHIAZIDE"), "12.5-20 mg")
        assertEquals(setOf(20.0, 12.5), swapped.leader!!.components.map { it.value }.toSet())
    }

    @Test fun `single-strength drugs keep resolving beside their combinations`() {
        val m = RealDrugs.matcher.matchFragments(listOf("LISINOPRIL 10 MG TABLET", "LISINOPRIL 10MG"), "10 mg")
        assertEquals("lisinopril", m.entry?.name?.lowercase())
    }

    @Test fun `a VITAMINS-only cloud against the real asset crowns nothing`() {
        val m = RealDrugs.matcher.matchFragments(listOf("VITAMINS", "L VITAMINS"))
        println("ASSET vitamins-only: ${m.confidence} leader=${m.leader?.name} score=${"%.3f".format(m.score)} margin=${"%.3f".format(m.margin)}")
        assertEquals(MatchConfidence.NONE, m.confidence)
    }
}
