package com.minhtos.remindrx.domain

import org.junit.Test

/** The pharmacy "#100" quantity convention and its guards. */
class HashQuantityTest {
    private fun qty(text: String) = LabelParser.parse(text).quantity

    private val sig = "TAKE ONE TABLET BY MOUTH ONCE DAILY"

    // ---- positives ----------------------------------------------------------------------------

    @Test fun `a hash quantity on the name line qualifies`() {
        assertEquals(100, qty("PRENATAL VITAMINS 28-0.8MG TABS #100\n$sig"))
        assertEquals(30, qty("LISINOPRIL 10MG TAB # 30\n$sig"))
    }

    @Test fun `a hash quantity on the line above or below the name line qualifies`() {
        assertEquals(100, qty("L VITAMINS 28-0.8MG TABS\n#100\n$sig"))
        assertEquals(60, qty("#60\nLISINOPRIL 10MG TAB\n$sig"))
    }

    @Test fun `a hash quantity on a Disp line qualifies anywhere`() {
        assertEquals(90, qty("LISINOPRIL 10MG TAB\n$sig\nREFILLS 2\nSOME OTHER LINE\nDISPENSE AS WRITTEN #90"))
        assertEquals(45, qty("LISINOPRIL 10MG TAB\n$sig\nFILL NOTE\nOTHER\nDisp: #45"))
    }

    @Test fun `the boundary integers 1 and 1000 qualify`() {
        assertEquals(1, qty("LISINOPRIL 10MG TAB #1"))
        assertEquals(1000, qty("LISINOPRIL 10MG TAB #1000"))
    }

    @Test fun `explicit QTY beats a hash quantity`() {
        assertEquals(30, qty("LISINOPRIL 10MG TAB #100\nQTY 30\n$sig"))
        assertEquals(30, qty("QTY: 30\nLISINOPRIL 10MG TAB\n#100"))
        assertEquals(60, qty("LISINOPRIL 10MG TAB #100\nDisp: 60"))
    }

    // ---- guards -------------------------------------------------------------------------------

    @Test fun `a hash in an address or pharmacy line never qualifies even beside the name line`() {
        assertNull(qty("123 MAIN ST #200\nLISINOPRIL 10MG TAB\n$sig"))
        assertNull(qty("LISINOPRIL 10MG TAB\nSUITE #100\n$sig"))
        assertNull(qty("KELSEY PHARMACY #100\nLISINOPRIL 10MG TAB\n$sig"))
        assertNull(qty("LISINOPRIL 10MG TAB\nSPRINGFIELD OH 45501 #100\n$sig"))
    }

    @Test fun `phone fragments never qualify`() {
        assertNull(qty("LISINOPRIL 10MG TAB\n#555-1234\n$sig"))
        assertNull(qty("(555) 555-0100 #100\nLISINOPRIL 10MG TAB"))
        assertNull(qty("LISINOPRIL 10MG TAB\nPH #555.0100\n$sig"))
    }

    @Test fun `alphanumeric codes never qualify`() {
        assertNull(qty("LISINOPRIL 10MG TAB\nICX-0423\n$sig"))
        assertNull(qty("LISINOPRIL 10MG TAB\nLOT ICX-0423 EXP\n$sig"))
        assertNull(qty("LISINOPRIL 10MG TAB\n#ICX0423\n$sig"))
        assertNull(qty("LISINOPRIL 10MG TAB\nA#100\n$sig"))
    }

    @Test fun `out-of-range or long numbers never qualify`() {
        assertNull(qty("LISINOPRIL 10MG TAB #1001"))
        assertNull(qty("LISINOPRIL 10MG TAB #0"))
        assertNull(qty("LISINOPRIL 10MG TAB #1234567"))
    }

    @Test fun `a hash away from the name line and any Disp line does not qualify`() {
        assertNull(qty("LISINOPRIL 10MG TAB\n$sig\nREFILLS 2\n#100"))
        assertNull(qty("#100\nDOE, JOHN\nLISINOPRIL 10MG TAB\n$sig"))
    }

    @Test fun `two different hash values are ambiguous and read as nothing`() {
        assertNull(qty("#30\nLISINOPRIL 10MG TAB #100\n$sig"))
        assertEquals(100, qty("#100\nLISINOPRIL 10MG TAB #100\n$sig"), "the same value twice is one value")
    }

    @Test fun `existing explicit forms are unchanged`() {
        assertEquals(28, qty("DOXYCYCLINE MONO 100MG CAP\nQty 28"))
        assertEquals(30, qty("LISINOPRIL 10MG\nQuantity: 30"))
        assertNull(qty("LISINOPRIL 10MG\nQty 3O"))
    }

    @Test fun `supporting lines show the hash line when it was the source`() {
        val s = LabelParser.supportingLines("L VITAMINS 28-0.8MG TABS\n#100\n$sig")
        assertEquals(listOf("#100"), s.quantity)
    }
}
