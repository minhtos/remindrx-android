package com.minhtos.remindrx.domain

import java.time.LocalDate

enum class FieldStatus { CLEAN, FLAGGED, DISPUTED, MISSING }

/**
 * Why a field is not clean. CHECK_CAREFULLY: a name read from the label, not matched to the drug list.
 * NEEDS_CLOSER_LOOK: the value rests on a bare "daily", or the dose varies between anchors. CHANNELS_DIFFER: the two reads disagree on a non-safety field.
 */
enum class FieldFlag { CHECK_CAREFULLY, NEEDS_CLOSER_LOOK, CHANNELS_DIFFER }

/**
 * Where a value came from. LIVE_SCAN = streaming consensus; LABEL_SCAN = the stitched panorama read;
 * LOCKED = a value the scan session locked in; CHECK = the final re-read of the whole scan, set against a lock;
 * BEST_MATCH = the session's best drug-list leader, which was never confident enough to settle the name.
 */
enum class ScanSource { DRUG_MATCH, NDC_ANCHOR, LIVE_SCAN, LABEL_SCAN, LOCKED, CHECK, BEST_MATCH }

const val BEST_MATCH_LABEL = "Best match from your label scan — check carefully"

/** One side of a dispute, shown to the patient as a tappable choice. [tier] is set for frequency candidates. */
data class Candidate<T>(val value: T, val source: ScanSource, val lines: List<String> = emptyList(), val tier: FrequencyEvidence? = null)

/** A merged value with the status, provenance and OCR lines the confirm screen shows. [value] is null for DISPUTED and MISSING. */
data class MergedField<T>(
    val value: T?,
    val status: FieldStatus,
    val sources: List<ScanSource> = emptyList(),
    val lines: List<String> = emptyList(),
    val flag: FieldFlag? = null,
    val note: String? = null,
    /** Both sides of a DISPUTED field; empty otherwise. */
    val candidates: List<Candidate<T>> = emptyList(),
    /** Frequency only: the evidence tier of the value that won. */
    val tier: FrequencyEvidence? = null,
) {
    companion object {
        fun <T> missing() = MergedField<T>(null, FieldStatus.MISSING)
    }
}

/** What one channel (live consensus or the panorama read) contributes to the merge. */
class ChannelRead(val parsed: ParsedLabel, val supporting: LabelParser.SupportingLines) {
    companion object {
        fun of(r: ConsensusResult) = ChannelRead(r.parsed, r.supporting)
        fun ofText(text: String) = ChannelRead(LabelParser.parse(text), LabelParser.supportingLines(text))
    }
}

/**
 * Whether the stitched label strip took part in a merge, and if not why. STRIP_UNREADABLE: a strip existed but OCR
 * found no text in it.
 */
enum class PanoramaStatus {
    PRESENT, NO_FRAMES_ACCEPTED, STRIP_TOO_SHORT, STRIP_UNREADABLE;

    companion object {
        /** From the stitcher at Done: [hasStrip] = a usable panorama was handed over. */
        fun of(acceptedStripFrames: Int, hasStrip: Boolean) = when {
            hasStrip -> PRESENT
            acceptedStripFrames == 0 -> NO_FRAMES_ACCEPTED
            else -> STRIP_TOO_SHORT
        }
    }
}

data class MergedScan(
    val name: MergedField<String>,
    val strength: MergedField<String>,
    val form: MergedField<String>,
    val frequency: MergedField<FrequencyKind>,
    val doseText: MergedField<String>,
    val mealRelation: MergedField<MealRelation>,
    val timeHint: MergedField<TimeHint>,
    val quantity: MergedField<Int>,
    val fillDate: MergedField<LocalDate>,
    val match: DrugMatch,
    /** Why the label strip did or did not take part; the evidence dialog says it in plain words. */
    val panoramaStatus: PanoramaStatus = PanoramaStatus.PRESENT,
) {
    val fields: Map<LabelField, MergedField<*>>
        get() = mapOf(
            LabelField.NAME to name, LabelField.STRENGTH to strength, LabelField.DOSE to doseText, LabelField.FREQUENCY to frequency,
            LabelField.MEAL to mealRelation, LabelField.QUANTITY to quantity, LabelField.FILL_DATE to fillDate,
        )

    val disputed: List<LabelField> get() = fields.filterValues { it.status == FieldStatus.DISPUTED }.keys.toList()

    /** True when the name came from the drug list rather than raw OCR. */
    val nameFromMatch: Boolean get() = name.sources.any { it == ScanSource.DRUG_MATCH || it == ScanSource.NDC_ANCHOR }

    /** Prefill values; DISPUTED and MISSING fields stay blank/unset so the patient has to choose. */
    fun toParsedLabel() = ParsedLabel(
        name = name.value.orEmpty(),
        strength = strength.value.orEmpty(),
        doseText = doseText.value.orEmpty(),
        frequency = frequency.value,
        frequencyEvidence = if (frequency.value != null) frequency.tier ?: FrequencyEvidence.NONE else FrequencyEvidence.NONE,
        mealRelation = mealRelation.value ?: MealRelation.NONE,
        timeHint = timeHint.value,
        quantity = quantity.value,
        fillDate = fillDate.value,
    )
}

/**
 * Merges the live consensus read, the panorama read and the drug match into one set of fields with status.
 * Pure Kotlin. It only combines what the channels produced: nothing is invented and no frequency is ever defaulted.
 */
object ScanMerger {
    fun merge(
        consensus: ChannelRead?,
        panorama: ChannelRead?,
        match: DrugMatch,
        panoramaStatus: PanoramaStatus = if (panorama != null) PanoramaStatus.PRESENT else PanoramaStatus.NO_FRAMES_ACCEPTED,
    ): MergedScan {
        val c = consensus?.parsed ?: ParsedLabel()
        val p = panorama?.parsed ?: ParsedLabel()
        val cs = consensus?.supporting ?: LabelParser.SupportingLines.EMPTY
        val ps = panorama?.supporting ?: LabelParser.SupportingLines.EMPTY

        val strength = strength(c.strength, p.strength, cs.nameStrength, ps.nameStrength, match)
        val strengthAgrees = strength.status != FieldStatus.DISPUTED
        return MergedScan(
            name = name(c.name, p.name, cs.nameStrength, ps.nameStrength, match),
            strength = strength,
            form = form(c.doseText, p.doseText, match, strength.value != null && strengthAgrees),
            frequency = frequency(c, p, cs.directions, ps.directions),
            doseText = if (c.doseVaries || p.doseVaries) {
                // Never flatten different per-anchor amounts to one: the field stays empty and asks for a closer look.
                MergedField(null, FieldStatus.MISSING, lines = (cs.directions + ps.directions).distinct().take(MAX_LINES), flag = FieldFlag.NEEDS_CLOSER_LOOK, note = VARYING_DOSE_NOTE)
            } else {
                text(c.doseText, p.doseText, cs.directions, ps.directions)
            },
            mealRelation = meal(c.mealRelation, p.mealRelation, cs.directions, ps.directions),
            timeHint = hint(c.timeHint, p.timeHint, cs.directions, ps.directions),
            quantity = quantity(c.quantity, p.quantity, cs.quantity, ps.quantity),
            fillDate = fillDate(c.fillDate, p.fillDate),
            match = match,
            panoramaStatus = panoramaStatus,
        )
    }

    // ---- name / strength / form ---------------------------------------------------------------

    private fun name(c: String, p: String, cLines: List<String>, pLines: List<String>, match: DrugMatch): MergedField<String> {
        val lines = (cLines + pLines).distinct().take(MAX_LINES)
        match.entry?.takeIf { match.confidence == MatchConfidence.CONFIDENT }?.let {
            val source = if (match.source == MatchSource.NDC_ANCHOR) ScanSource.NDC_ANCHOR else ScanSource.DRUG_MATCH
            return MergedField(it.displayName, FieldStatus.CLEAN, listOf(source), lines)
        }
        // No confident match: the more complete parsed name, never settled.
        val fromPanorama = letters(p) > letters(c)
        val best = (if (fromPanorama) p else c).ifBlank { return MergedField.missing() }
        return MergedField(best, FieldStatus.FLAGGED, listOf(if (fromPanorama) ScanSource.LABEL_SCAN else ScanSource.LIVE_SCAN), lines, FieldFlag.CHECK_CAREFULLY)
    }

    private fun letters(s: String) = s.count { it.isLetter() }

    private fun strength(c: String, p: String, cLines: List<String>, pLines: List<String>, match: DrugMatch): MergedField<String> {
        val cv = c.trim().ifEmpty { null }
        val pv = p.trim().ifEmpty { null }
        val lines = (cLines + pLines).distinct().take(MAX_LINES)
        if (cv != null && pv != null && !sameStrength(cv, pv)) {
            return MergedField(
                null, FieldStatus.DISPUTED, lines = lines,
                candidates = listOf(Candidate(cv, ScanSource.LIVE_SCAN, cLines.take(MAX_LINES)), Candidate(pv, ScanSource.LABEL_SCAN, pLines.take(MAX_LINES))),
            )
        }
        // A partial reading ("0.8 mg") never beats the fuller one ("28-0.8 mg"); otherwise the live read wins as before.
        val fuller = (DrugMatcher.parseComponents(pv.orEmpty())?.size ?: 0) > (DrugMatcher.parseComponents(cv.orEmpty())?.size ?: 0)
        val value = (if (fuller) pv else cv) ?: cv ?: pv ?: return MergedField.missing()
        val sources = listOfNotNull(ScanSource.LIVE_SCAN.takeIf { cv != null }, ScanSource.LABEL_SCAN.takeIf { pv != null })
        val matched = match.entry?.takeIf { match.confidence == MatchConfidence.CONFIDENT }
        if (matched != null && !sameStrength(value, matched.strengthText)) {
            val matchSource = if (match.source == MatchSource.NDC_ANCHOR) ScanSource.NDC_ANCHOR else ScanSource.DRUG_MATCH
            return MergedField(
                null, FieldStatus.DISPUTED, lines = lines,
                candidates = listOf(Candidate(value, sources.first(), lines), Candidate(matched.strengthText, matchSource, listOf(matched.displayName))),
            )
        }
        return MergedField(value, FieldStatus.CLEAN, sources, lines)
    }

    internal fun sameStrength(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return true // a class entry with no strength components cannot contradict a read strength
        val pa = DrugMatcher.parseComponents(a)
        val pb = DrugMatcher.parseComponents(b)
        if (pa == null || pb == null) return a.trim().equals(b.trim(), ignoreCase = true)
        // Component sets: equal, or one a partial reading of the other ("0.8 mg" of "28-0.8 mg"), is the same strength.
        return pa.all { x -> pb.any { it.matches(x) } } || pb.all { x -> pa.any { it.matches(x) } }
    }

    /** Parsed form (the dose unit, "1 capsule" -> "capsule") wins; a confident match fills a missing one only if strength agrees. */
    private fun form(cDose: String, pDose: String, match: DrugMatch, strengthAgrees: Boolean): MergedField<String> {
        val parsed = formOfDose(cDose) ?: formOfDose(pDose)
        if (parsed != null) {
            val src = if (formOfDose(cDose) != null) ScanSource.LIVE_SCAN else ScanSource.LABEL_SCAN
            return MergedField(parsed, FieldStatus.CLEAN, listOf(src), listOf(cDose, pDose).filter { it.isNotBlank() }.take(1))
        }
        val entry = match.entry
        if (match.confidence == MatchConfidence.CONFIDENT && entry != null && strengthAgrees && !match.formAmbiguous) {
            val src = if (match.source == MatchSource.NDC_ANCHOR) ScanSource.NDC_ANCHOR else ScanSource.DRUG_MATCH
            return MergedField(entry.form, FieldStatus.CLEAN, listOf(src))
        }
        return MergedField.missing()
    }

    internal fun formOfDose(dose: String): String? = when {
        dose.contains("capsule", ignoreCase = true) -> "capsule"
        dose.contains("tablet", ignoreCase = true) -> "tablet"
        dose.contains("softgel", ignoreCase = true) -> "softgel"
        else -> null
    }

    // ---- frequency ----------------------------------------------------------------------------

    private fun frequency(c: ParsedLabel, p: ParsedLabel, cLines: List<String>, pLines: List<String>): MergedField<FrequencyKind> {
        val cf = c.frequency
        val pf = p.frequency
        // A frequency with no recorded tier is treated as bare: the weakest, therefore the one that asks for a look.
        val ct = tierOf(c)
        val pt = tierOf(p)
        return when {
            cf == null && pf == null -> MergedField.missing()
            // Different values: the stronger evidence tier wins cleanly; only an equal tier is a dispute.
            cf != null && pf != null && cf != pf && ct > pt -> single(cf, ct, listOf(ScanSource.LIVE_SCAN), cLines)
            cf != null && pf != null && cf != pf && pt > ct -> single(pf, pt, listOf(ScanSource.LABEL_SCAN), pLines)
            cf != null && pf != null && cf != pf -> MergedField(
                null, FieldStatus.DISPUTED, lines = (cLines + pLines).distinct().take(MAX_LINES),
                candidates = listOf(Candidate(cf, ScanSource.LIVE_SCAN, cLines.take(MAX_LINES), ct), Candidate(pf, ScanSource.LABEL_SCAN, pLines.take(MAX_LINES), pt)),
            )
            cf != null && pf != null -> {
                val tier = maxOf(ct, pt)
                single(cf, tier, listOf(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN), (cLines + pLines).distinct().take(MAX_LINES))
            }
            cf != null -> single(cf, ct, listOf(ScanSource.LIVE_SCAN), cLines)
            else -> single(pf!!, pt, listOf(ScanSource.LABEL_SCAN), pLines)
        }
    }

    internal fun tierOf(p: ParsedLabel) = if (p.frequency == null) FrequencyEvidence.NONE else p.frequencyEvidence.takeIf { it != FrequencyEvidence.NONE } ?: FrequencyEvidence.BARE_DAILY

    internal fun single(value: FrequencyKind, tier: FrequencyEvidence, sources: List<ScanSource>, lines: List<String>): MergedField<FrequencyKind> =
        if (tier == FrequencyEvidence.BARE_DAILY) {
            MergedField(value, FieldStatus.FLAGGED, sources, lines, FieldFlag.NEEDS_CLOSER_LOOK, BARE_DAILY_NOTE, tier = tier)
        } else {
            MergedField(value, FieldStatus.CLEAN, sources, lines, tier = tier)
        }

    const val OFF_LATTICE_NOTE = "This count came from a \"#\" mark and is not a usual days' supply. Check the quantity on your bottle."
    const val VARYING_DOSE_NOTE = "The amount differs between the times of day on this label. Enter the amount for each time from your bottle."

    const val BARE_DAILY_NOTE = "Only the word \"daily\" was read. A missing \"twice\" or \"three times\" would look the same, so check how often on your bottle."

    // ---- the rest -----------------------------------------------------------------------------

    private fun text(c: String, p: String, cLines: List<String>, pLines: List<String>): MergedField<String> {
        val cv = c.trim().ifEmpty { null }
        val pv = p.trim().ifEmpty { null }
        val lines = (cLines + pLines).distinct().take(MAX_LINES)
        if (cv != null && pv != null && !cv.equals(pv, ignoreCase = true)) {
            return MergedField(
                null, FieldStatus.DISPUTED, lines = lines,
                candidates = listOf(Candidate(cv, ScanSource.LIVE_SCAN, cLines.take(MAX_LINES)), Candidate(pv, ScanSource.LABEL_SCAN, pLines.take(MAX_LINES))),
            )
        }
        val value = cv ?: pv ?: return MergedField.missing()
        return MergedField(value, FieldStatus.CLEAN, listOfNotNull(ScanSource.LIVE_SCAN.takeIf { cv != null }, ScanSource.LABEL_SCAN.takeIf { pv != null }), lines)
    }

    private fun meal(c: MealRelation, p: MealRelation, cLines: List<String>, pLines: List<String>): MergedField<MealRelation> {
        val lines = (cLines + pLines).distinct().take(MAX_LINES)
        return when {
            c != MealRelation.NONE && p != MealRelation.NONE && c != p ->
                MergedField(c, FieldStatus.FLAGGED, listOf(ScanSource.LIVE_SCAN), lines, FieldFlag.CHANNELS_DIFFER, "The label scan read this as ${Summary.mealLabel(p).lowercase()}.")
            c != MealRelation.NONE -> MergedField(c, FieldStatus.CLEAN, listOfNotNull(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN.takeIf { p == c }), lines)
            p != MealRelation.NONE -> MergedField(p, FieldStatus.CLEAN, listOf(ScanSource.LABEL_SCAN), lines)
            else -> MergedField.missing()
        }
    }

    private fun hint(c: TimeHint?, p: TimeHint?, cLines: List<String>, pLines: List<String>): MergedField<TimeHint> {
        val lines = (cLines + pLines).distinct().take(MAX_LINES)
        return when {
            c != null && p != null && c != p ->
                MergedField(c, FieldStatus.FLAGGED, listOf(ScanSource.LIVE_SCAN), lines, FieldFlag.CHANNELS_DIFFER, "The label scan read a different time of day.")
            c != null -> MergedField(c, FieldStatus.CLEAN, listOfNotNull(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN.takeIf { p == c }), lines)
            p != null -> MergedField(p, FieldStatus.CLEAN, listOf(ScanSource.LABEL_SCAN), lines)
            else -> MergedField.missing()
        }
    }

    private fun quantity(c: Int?, p: Int?, cLines: List<String>, pLines: List<String>): MergedField<Int> =
        lattice(quantityRead(c, p, cLines, pLines))

    /** A settled quantity that rests on the "#" shorthand and sits off the days-supply lattice asks for a closer look. */
    fun lattice(f: MergedField<Int>): MergedField<Int> {
        val v = f.value ?: return f
        if (f.flag != null || !LabelParser.quantityNeedsLook(v, f.lines)) return f
        return f.copy(status = FieldStatus.FLAGGED, flag = FieldFlag.NEEDS_CLOSER_LOOK, note = OFF_LATTICE_NOTE)
    }

    private fun quantityRead(c: Int?, p: Int?, cLines: List<String>, pLines: List<String>): MergedField<Int> {
        val lines = (cLines + pLines).distinct().take(MAX_LINES)
        return when {
            c != null && p != null && c != p -> MergedField(
                null, FieldStatus.DISPUTED, lines = lines,
                candidates = listOf(Candidate(c, ScanSource.LIVE_SCAN, cLines.take(MAX_LINES)), Candidate(p, ScanSource.LABEL_SCAN, pLines.take(MAX_LINES))),
            )
            c != null -> MergedField(c, FieldStatus.CLEAN, listOfNotNull(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN.takeIf { p == c }), lines)
            p != null -> MergedField(p, FieldStatus.CLEAN, listOf(ScanSource.LABEL_SCAN), lines)
            else -> MergedField.missing()
        }
    }

    private fun fillDate(c: LocalDate?, p: LocalDate?): MergedField<LocalDate> = when {
        c != null && p != null && c != p ->
            MergedField(c, FieldStatus.FLAGGED, listOf(ScanSource.LIVE_SCAN), flag = FieldFlag.CHANNELS_DIFFER, note = "The label scan read $p.")
        c != null -> MergedField(c, FieldStatus.CLEAN, listOfNotNull(ScanSource.LIVE_SCAN, ScanSource.LABEL_SCAN.takeIf { p == c }))
        p != null -> MergedField(p, FieldStatus.CLEAN, listOf(ScanSource.LABEL_SCAN))
        else -> MergedField.missing()
    }

    private const val MAX_LINES = 4
}
