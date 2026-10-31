package com.minhtos.remindrx.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic labels only: invented drug names and patients, never real PHI. Cases ported from the iOS LabelInterpreterTests. */
class LabelParserTest {
    private fun sig(s: String) = LabelParser.parse("DRUGNAME 10 MG\n$s")
    private fun freq(s: String) = sig(s).frequency

    // ---- full labels and layouts ----

    @Test
    fun fullLabel() {
        val p = LabelParser.parse(
            """
            SAMPLE PHARMACY
            JANE ROE
            FAKEMET HCL 500 MG TABLET
            TAKE 1 TABLET BY MOUTH TWICE DAILY WITH MEALS
            QTY: 60  REFILLS: 3
            DATE FILLED: 09/15/2026
            """.trimIndent(),
        )
        assertEquals("Fakemet Hcl", p.name)
        assertEquals("500 mg", p.strength)
        assertEquals("1 tablet", p.doseText)
        assertEquals(FrequencyKind.TWICE_DAILY, p.frequency)
        assertEquals(MealRelation.WITH_FOOD, p.mealRelation)
        assertEquals(60, p.quantity)
        assertEquals(LocalDate.of(2026, 9, 15), p.fillDate)
    }

    @Test
    fun sigWrappedAcrossLines() {
        val p = LabelParser.parse("ZETAPRIL 20 MG\nTAKE 2 TABLETS BY MOUTH\nONCE DAILY IN THE\nEVENING\nQTY 30")
        assertEquals("2 tablets", p.doseText)
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertEquals(TimeHint.EVENING, p.timeHint)
        assertEquals(30, p.quantity)
    }

    @Test
    fun strengthOnItsOwnLineTakesNameFromLineAbove() {
        val p = LabelParser.parse("Rx# 000123\nQUILLORAN\n25 MG CAPSULE\nTake 1 capsule daily")
        assertEquals("Quilloran", p.name)
        assertEquals("25 mg", p.strength)
        assertEquals("1 capsule", p.doseText)
    }

    @Test
    fun nameThatStartsLikeALabelKeywordIsStillAName() {
        assertEquals("Telmoxan", LabelParser.parse("TELMOXAN 40 MG\nTake 1 tablet daily").name)
    }

    @Test
    fun noSigLineFallsBackToWholeText() {
        assertEquals(FrequencyKind.TWICE_DAILY, LabelParser.parse("DRUGNAME 10 MG\ntwice daily").frequency)
    }

    // ---- frequency: supported ----

    @Test fun onceDaily() = assertEquals(FrequencyKind.ONCE_DAILY, freq("Take 1 tablet by mouth once daily"))
    @Test fun everyMorning() = assertEquals(FrequencyKind.ONCE_DAILY, freq("Take 1 tablet every morning"))
    @Test fun qd() = assertEquals(FrequencyKind.ONCE_DAILY, freq("Take 1 tablet QD"))
    @Test fun bid() = assertEquals(FrequencyKind.TWICE_DAILY, freq("Take 1 tablet BID"))
    @Test fun dottedBid() = assertEquals(FrequencyKind.TWICE_DAILY, freq("Take 1 tablet b.i.d."))
    @Test fun twiceADay() = assertEquals(FrequencyKind.TWICE_DAILY, freq("Take 1 tablet twice a day"))
    @Test fun tid() = assertEquals(FrequencyKind.THREE_TIMES_DAILY, freq("Take 1 tablet TID"))
    @Test fun threeTimesADay() = assertEquals(FrequencyKind.THREE_TIMES_DAILY, freq("Take 1 tablet 3 times a day"))
    @Test fun threeTimesWord() = assertEquals(FrequencyKind.THREE_TIMES_DAILY, freq("Take 1 tablet three times daily"))
    @Test fun qid() = assertEquals(FrequencyKind.FOUR_TIMES_DAILY, freq("Take 1 tablet q.i.d. after meals"))
    @Test fun fourTimesDaily() = assertEquals(FrequencyKind.FOUR_TIMES_DAILY, freq("Take 1 tablet 4 times daily"))
    @Test fun atBedtimeIsOnceDailyWithHint() {
        val p = sig("Take 1 tablet at bedtime")
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertEquals(TimeHint.BEDTIME, p.timeHint)
    }

    // ---- invariant (b): once weekly and every other day are exactly those, never daily ----

    @Test
    fun onceWeeklyIsWeekly() {
        assertEquals(FrequencyKind.ONCE_WEEKLY, freq("Take 1 tablet by mouth once weekly"))
        assertEquals(FrequencyKind.ONCE_WEEKLY, freq("Take 1 tablet once a week on Monday"))
        assertEquals(FrequencyKind.ONCE_WEEKLY, freq("Take 1 tablet every week"))
        assertEquals(FrequencyKind.ONCE_WEEKLY, freq("Take 1 tablet weekly"))
    }

    @Test
    fun everyOtherDayIsEveryOtherDay() {
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, freq("Take 1 tablet every other day"))
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, freq("Take 1 tablet every 2 days"))
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, freq("Take 1 tablet QOD"))
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, freq("Take 1 tablet on alternate days"))
    }

    @Test
    fun weeklyAndAlternateDayNeverBecomeDaily() {
        val sigs = listOf("once weekly", "every other day", "weekly", "every 2 days", "once a week")
        for (s in sigs) assertTrue(s, freq("Take 1 tablet $s") !in setOf(FrequencyKind.ONCE_DAILY, null))
    }

    // ---- invariant (a): unsupported or unreadable frequency is null, never a daily default ----

    @Test fun unknownIsNull() = assertNull(freq("Take 1 tablet as directed"))
    @Test fun noSigWordsIsNull() = assertNull(freq("Keep refrigerated"))
    @Test fun fiveTimesDailyIsNull() = assertNull(freq("Take 1 tablet 5 times daily"))
    @Test fun fiveTimesWordIsNull() = assertNull(freq("Take 1 tablet five times a day"))
    @Test fun twelveTimesIsNull() = assertNull(freq("Take 1 tablet 12 times daily"))
    @Test fun zeroTimesIsNull() = assertNull(freq("Take 1 tablet 0 times daily"))
    @Test fun hourlyRangeIsNull() = assertNull(freq("Take 1 tablet every 4 to 6 hours"))
    @Test fun hourlyDashRangeIsNull() = assertNull(freq("Take 1 tablet every 4-6 hours"))
    @Test fun everyEightHoursIsNull() = assertNull(freq("Take 1 tablet by mouth every 8 hours"))
    @Test fun q6hIsNull() = assertNull(freq("Take 1 tablet q6h"))
    @Test fun everyTwoHoursIsNull() = assertNull(freq("Take 1 tablet every 2 hours"))
    @Test fun prnIsNull() = assertNull(freq("Take 1 tablet every 6 hours as needed for pain"))
    @Test fun prnWithDailyWordIsNull() = assertNull(freq("Take 1 tablet daily as needed"))
    @Test fun prnAbbreviationIsNull() = assertNull(freq("Take 1 tablet PRN"))
    @Test fun monthlyIsNull() = assertNull(freq("Take 1 tablet by mouth once monthly"))
    @Test fun twiceWeeklyIsNull() = assertNull(freq("Take 1 tablet twice weekly"))
    @Test fun threeTimesAWeekIsNull() = assertNull(freq("Take 1 tablet 3 times a week"))
    @Test fun biweeklyIsNull() = assertNull(freq("Take 1 tablet bi-weekly"))
    @Test fun everyThreeDaysIsNull() = assertNull(freq("Take 1 tablet every 3 days"))
    @Test fun everyOtherWeekIsNull() = assertNull(freq("Take 1 tablet every other week"))
    // Re-based (was: null "don't guess"): morning and evening are two enumerated anchors, which are the count (M3 tiers brief).
    @Test fun morningAndEveningEnumerateTwice() = assertEquals(FrequencyKind.TWICE_DAILY, freq("Take 1 tablet every morning and evening"))
    @Test fun conflictingCountsAreNull() = assertNull(freq("Take 1 tablet twice daily, then three times daily"))
    @Test fun inTheMorningAloneIsNull() = assertNull(freq("Take 1 tablet in the morning"))

    @Test
    fun taperLanguageIsNullNotDaily() {
        assertNull(freq("Take 2 tablets daily for 3 days, then 1 tablet daily"))
        assertNull(freq("Taper: take 1 tablet daily, decrease by 1 tablet every week"))
        assertNull(freq("Take 1 tablet daily until finished, then stop"))
        assertNull(freq("Take 1 tablet daily on day 1, increase on week 2"))
    }

    @Test
    fun unreadableFrequencyLeavesDraftFrequencyUnsetAndBlocksReview() {
        val parsed = LabelParser.parse("DRUGNAME 10 MG\nTake 1 tablet 5 times daily")
        val draft = EntryDraft.fromLabel(parsed, Anchors())
        assertNull(draft.frequency)
        assertEquals("Drugname", draft.name)
        assertEquals("1 tablet", draft.doseText)
        assertTrue(draft.frequencyUnreadable)
        assertFalse(draft.canContinue)
        assertTrue(draft.problems().contains("Choose how often you take it."))
        assertTrue(EntryDraft.FREQUENCY_UNREADABLE_NOTICE.startsWith("We could not read how often to take this. For your safety, we will not guess"))
    }

    // ---- invariant (c): exact-token matching, no substring traps ----

    @Test
    fun substringTrapsDoNotMatch() {
        assertNull(freq("Take 1 tablet bidirectionally"))
        assertNull(freq("Take 1 tablet tidal"))
        assertNull(freq("Take 1 tablet oncemore"))
        assertNull(freq("Take 1 tablet qidx"))
        assertNull(freq("Take 1 tablet dailyish"))
        assertNull(freq("Take 1 tablet 25 times"))
        assertNull(freq("Take 1 tablet xanax"))
        assertNull(freq("Take 1 tablet prne"))
        assertNull(freq("Take 1 tablet weeklyish"))
    }

    @Test
    fun weekdayWordsAreNotWeekly() {
        assertEquals(FrequencyKind.ONCE_DAILY, freq("Take 1 tablet daily on weekdays"))
    }

    @Test
    fun everyDayIsNotConfusedWithEveryOtherDay() {
        assertEquals(FrequencyKind.ONCE_DAILY, freq("Take 1 tablet every day"))
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, freq("Take 1 tablet every other day"))
    }

    // ---- meal relation ----

    @Test fun beforeMeal() = assertEquals(MealRelation.BEFORE_MEAL, sig("Take daily 30 minutes before breakfast").mealRelation)
    @Test fun emptyStomach() = assertEquals(MealRelation.BEFORE_MEAL, sig("Take once daily on an empty stomach").mealRelation)
    @Test fun afterMeal() = assertEquals(MealRelation.AFTER_MEAL, sig("Take twice daily after meals").mealRelation)
    @Test fun withFood() = assertEquals(MealRelation.WITH_FOOD, sig("Take twice daily with food").mealRelation)
    @Test fun withOrWithoutFoodIsNone() = assertEquals(MealRelation.NONE, sig("Take daily with or without food").mealRelation)
    @Test fun withoutFoodIsNone() = assertEquals(MealRelation.NONE, sig("Take daily without food").mealRelation)
    @Test fun noMentionIsNone() = assertEquals(MealRelation.NONE, sig("Take once daily").mealRelation)
    @Test fun conflictingMealWordingIsNone() = assertEquals(MealRelation.NONE, sig("Take twice daily before breakfast and after dinner").mealRelation)

    @Test
    fun timeOfDayWording() {
        assertEquals(TimeHint.MORNING, sig("Take 1 tablet every morning").timeHint)
        assertEquals(TimeHint.EVENING, sig("Take 1 tablet every evening").timeHint)
        assertEquals(TimeHint.EVENING, sig("Take 1 tablet once daily at night").timeHint)
        assertNull(sig("Take 1 tablet twice daily").timeHint)
    }

    // ---- special timing is NOT applied (V2): the parser reads only what the label says ----

    @Test
    fun noSpecialTimingAdjustments() {
        val p = LabelParser.parse("LEVOXAN 50 MCG\nTake 1 tablet once daily")
        assertEquals(FrequencyKind.ONCE_DAILY, p.frequency)
        assertNull(p.timeHint)
        assertEquals(MealRelation.NONE, p.mealRelation)
        val ppi = LabelParser.parse("OMEPRAXOL 20 MG\nTake 1 capsule once daily")
        assertEquals(MealRelation.NONE, ppi.mealRelation)
    }

    // ---- dose amount ----

    @Test fun oneTablet() = assertEquals("1 tablet", sig("Take 1 tablet daily").doseText)
    @Test fun twoTablets() = assertEquals("2 tablets", sig("Take 2 tablets daily").doseText)
    @Test fun halfTablet() = assertEquals("1/2 tablet", sig("Take 1/2 tablet daily").doseText)
    @Test fun oneAndAHalf() = assertEquals("1 1/2 tablets", sig("Take 1 1/2 tablets daily").doseText)
    @Test fun wordAmount() = assertEquals("2 tablets", sig("Take two tablets daily").doseText)
    @Test fun byMouthBetween() = assertEquals("1 tablet", sig("Take by mouth 1 tablet daily").doseText)
    @Test fun parenthetical() = assertEquals("1 tablet", sig("Take one (1) tablet daily").doseText)
    @Test fun tabAbbreviation() = assertEquals("2 tablets", sig("Take 2 tabs daily").doseText)
    @Test fun capsule() = assertEquals("2 capsules", sig("Take 2 capsules daily").doseText)
    @Test fun noAmountIsBlank() = assertEquals("", sig("Take as directed").doseText)

    @Test
    fun ambiguousAmountsAreBlankNeverRepaired() {
        for (bad in listOf("l", "I", "O", "o", "1O", "l0", "2l", "0", "00", "1-2", "1 to 2", "1 or 2", "01")) {
            assertEquals("amount '$bad'", "", sig("Take $bad tablet daily").doseText)
        }
    }

    @Test
    fun differingAmountsAreBlank() {
        assertEquals("", sig("Take 1 tablet in the morning and take 2 tablets at night").doseText)
    }

    // ---- strength and OCR noise ----

    @Test
    fun noisyStrengthIsLeftBlankNotRepaired() {
        for (noisy in listOf("5OO MG", "5O mg", "l0 MG", "I0 mg", "1O MG")) {
            val p = LabelParser.parse("FAKEMET $noisy TABLET\nTake 1 tablet daily")
            assertEquals(noisy, "", p.strength)
            assertEquals(noisy, "Fakemet", p.name)
        }
    }

    @Test
    fun cleanStrengthsAreKept() {
        assertEquals("0.5 mg", LabelParser.parse("FAKEMET 0.5 MG").strength)
        assertEquals("100 mcg", LabelParser.parse("Fakemet 100 MCG").strength)
        assertEquals("10 mg", LabelParser.parse("Fakemet 10mg tablet").strength)
    }

    // ---- quantity and fill date ----

    @Test
    fun quantityFormats() {
        assertEquals(30, LabelParser.parse("DRUGNAME 10 MG\nQty 30").quantity)
        assertEquals(30, LabelParser.parse("DRUGNAME 10 MG\nQTY: 30").quantity)
        assertEquals(30, LabelParser.parse("DRUGNAME 10 MG\nQuantity: 30").quantity)
        assertEquals(90, LabelParser.parse("DRUGNAME 10 MG\nQTY:90 REFILLS 2").quantity)
        assertEquals(30, LabelParser.parse("DRUGNAME 10 MG\nQty:\n30").quantity)
    }

    @Test
    fun noisyOrMissingQuantityIsNull() {
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nQTY: 3O").quantity)
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nQTY: l5").quantity)
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nQTY: 0").quantity)
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nRefills: 3").quantity)
    }

    @Test
    fun fillDateFormats() {
        val expected = LocalDate.of(2026, 9, 15)
        assertEquals(expected, LabelParser.parse("DATE FILLED: 09/15/2026").fillDate)
        assertEquals(expected, LabelParser.parse("Filled: 9/15/26").fillDate)
        assertEquals(expected, LabelParser.parse("Fill Date 09/15/2026").fillDate)
        assertEquals(expected, LabelParser.parse("Date: 2026-09-15").fillDate)
        assertEquals(expected, LabelParser.parse("Filled Sep 15, 2026").fillDate)
        assertEquals(expected, LabelParser.parse("Filled 15 September 2026").fillDate)
        assertEquals(expected, LabelParser.parse("09/15/2026").fillDate)
    }

    @Test
    fun otherDatesAreNotTheFillDate() {
        val p = LabelParser.parse("DOB: 01/02/1950\nDiscard after 09/15/2027\nDATE FILLED: 03/04/2026")
        assertEquals(LocalDate.of(2026, 3, 4), p.fillDate)
        assertNull(LabelParser.parse("DOB: 01/02/1950\nDiscard after 09/15/2027").fillDate)
    }

    @Test
    fun noisyOrImpossibleFillDateIsNull() {
        assertNull(LabelParser.parse("DATE FILLED: 09/l5/2026").fillDate)
        assertNull(LabelParser.parse("DATE FILLED: 13/45/2026").fillDate)
        assertNull(LabelParser.parse("DATE FILLED: 02/30/2026").fillDate)
    }

    // ---- date-shape and future-date guards (2026-10-31, real-device Kelsey label) ----

    private val today = LocalDate.of(2026, 10, 31)
    private val kelseyPartial = """
        KelseyPharmacy
        N
        CAROLINE
        RX#: 0355306 -42
        Your Pharmacists for L
        PATIENT NAME
        04/21/27
        TAKE ONE TABLET BY
        DAY STARTING AT 36 WE
        VALACYCLOVIR HCL 500MG TABS
        Color:BLUE Shape:0BLONG Imp1F
        Discard After:
        No refills left. Please call ahead
        UTION: Federal law prohibits the transf of ha dg
        Disp:04/21/26
    """.trimIndent()

    @Test
    fun kelseyPartialReadsNoQuantityAndPastFillDate() {
        val p = LabelParser.parse(kelseyPartial, today)
        assertNull(p.quantity)
        assertEquals(LocalDate.of(2026, 4, 21), p.fillDate)
    }

    @Test
    fun kelseyFullReadsHashQuantity() {
        // "#100" sits in the name zone (directly below the strength line): hashQuantity's zone rule is unchanged.
        val full = kelseyPartial.replace("TABS\n", "TABS\n#100\n") +
            "\n10701 VINTAGE PRESERVE PKWY, HOUSTON TX 77070\nPHONE: (713) 442-1579"
        val p = LabelParser.parse(full, today)
        assertEquals(100, p.quantity)
        assertEquals(LocalDate.of(2026, 4, 21), p.fillDate)
    }

    @Test
    fun dispDateFragmentNeverBeatsHash() {
        val p = LabelParser.parse("DRUGNAME 10 MG\n#100\nDisp:09/030\nDiscard\n09/15/2027", today)
        assertEquals(100, p.quantity)
        assertNull(p.fillDate)
    }

    @Test
    fun dispDateShapesAreNotCounts() {
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nDisp:04/21/26", today).quantity)
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nDisp:09/030", today).quantity)
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nDisp:04-21-26", today).quantity)
    }

    @Test
    fun standaloneAnchoredIntegersStillRead() {
        assertEquals(28, LabelParser.parse("DRUGNAME 10 MG\nQTY 28", today).quantity)
        assertEquals(30, LabelParser.parse("DRUGNAME 10 MG\nQTY: 30", today).quantity)
        assertEquals(30, LabelParser.parse("DRUGNAME 10 MG\nDisp: 30", today).quantity)
        assertFalse(LabelParser.quantityNeedsLook(47, listOf("Qty 47")))
        assertTrue(LabelParser.quantityNeedsLook(47, listOf("Disp:47/21/26")))
    }

    // ---- # zone extends to the lines directly above/below a Disp line ----

    @Test
    fun hashDirectlyAboveDispReadsWhenNameIsNotAdjacent() {
        val text = "DRUGNAME 10 MG\nPATIENT NAME\nTAKE ONE TABLET BY MOUTH\n#100\nDisp:04/21/26"
        assertEquals(100, LabelParser.parse(text, today).quantity)
    }

    @Test
    fun hashDirectlyBelowDispReads() {
        val text = "DRUGNAME 10 MG\nPATIENT NAME\nTAKE ONE TABLET BY MOUTH\nDisp:04/21/26\n#100"
        assertEquals(100, LabelParser.parse(text, today).quantity)
    }

    @Test
    fun hashTwoLinesFromDispAndOutsideNameZoneIsIgnored() {
        val text = "DRUGNAME 10 MG\nPATIENT NAME\nTAKE ONE TABLET BY MOUTH\n#100\nNO REFILLS LEFT\nDisp:04/21/26"
        assertNull(LabelParser.parse(text, today).quantity)
    }

    @Test
    fun differentHashValuesAcrossNameAndDispZonesAreAmbiguous() {
        val text = "DRUGNAME 10 MG\n#60\nPATIENT NAME\nTAKE ONE TABLET BY MOUTH\n#100\nDisp:04/21/26"
        assertNull(LabelParser.parse(text, today).quantity)
    }

    @Test
    fun rxGovernedHashOnDispAdjacentLineIsRejected() {
        val text = "DRUGNAME 10 MG\nPATIENT NAME\nTAKE ONE TABLET BY MOUTH\nRx: #100\nDisp:04/21/26"
        assertNull(LabelParser.parse(text, today).quantity)
        val governed = "DRUGNAME 10 MG\nPATIENT NAME\nTAKE ONE TABLET BY MOUTH\nRx # 0000100\nDisp:04/21/26"
        assertNull(LabelParser.parse(governed, today).quantity)
    }

    @Test
    fun rxNumberIsNotQuantity() {
        assertNull(LabelParser.parse("RX#: 0355306 -42", today).quantity)
    }

    @Test
    fun onlyFutureDateIsNotFillDate() {
        assertNull(LabelParser.parse("DRUGNAME 10 MG\n04/21/27", today).fillDate)
        assertNull(LabelParser.parse("DRUGNAME 10 MG\nFilled: 04/21/27", today).fillDate)
    }

    // ---- invariant (d): prefill is marked as from the label and changes nothing by itself ----

    @Test
    fun prefillIsMarkedAndEditsClearTheMark() {
        val parsed = LabelParser.parse("FAKEMET 500 MG\nTake 1 tablet twice daily with food\nQty 60")
        val draft = EntryDraft.fromLabel(parsed, Anchors())
        assertEquals(
            listOf(LabelField.NAME, LabelField.STRENGTH, LabelField.DOSE, LabelField.FREQUENCY, LabelField.MEAL, LabelField.QUANTITY),
            draft.labelFields,
        )
        assertFalse(draft.copy(name = "Other").fromLabel(LabelField.NAME))
        assertFalse(draft.withFrequency(FrequencyKind.THREE_TIMES_DAILY, Anchors()).fromLabel(LabelField.FREQUENCY))
        assertTrue(draft.canContinue)
        assertTrue(EntryDraft().labelFields.isEmpty())
    }

    @Test
    fun weeklyPrefillStillNeedsTheDayPicked() {
        val draft = EntryDraft.fromLabel(LabelParser.parse("FAKEMET 5 MG\nTake 1 tablet once weekly"), Anchors())
        assertEquals(FrequencyKind.ONCE_WEEKLY, draft.frequency)
        assertFalse(draft.canContinue)
        val alt = EntryDraft.fromLabel(LabelParser.parse("FAKEMET 5 MG\nTake 1 tablet every other day"), Anchors())
        assertEquals(FrequencyKind.EVERY_OTHER_DAY, alt.frequency)
        assertFalse(alt.canContinue)
    }

    @Test
    fun bedtimeHintPicksTheBedtimeAnchor() {
        val anchors = Anchors()
        val draft = EntryDraft.fromLabel(LabelParser.parse("FAKEMET 5 MG\nTake 1 tablet at bedtime"), anchors)
        assertEquals(listOf(anchors.bedtime), draft.times)
    }
}
