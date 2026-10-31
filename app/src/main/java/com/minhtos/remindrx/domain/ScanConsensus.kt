package com.minhtos.remindrx.domain

import java.time.LocalDate

/** The parsed fields that vote across streamed frames. */
enum class ConsensusField { NAME, STRENGTH, DOSE_TEXT, FREQUENCY, MEAL_RELATION, QUANTITY, FILL_DATE, TIME_HINT }

/** Winner's standing for one field: [votes] of [frames] accepted frames. Zero votes = no winner yet. */
data class FieldVote(val votes: Int, val frames: Int, val stable: Boolean)

data class ConsensusResult(
    val parsed: ParsedLabel,
    val fields: Map<ConsensusField, FieldVote>,
    val acceptedFrames: Int,
    /** Full OCR text of the accepted frame that agreed with the consensus on the most fields. */
    val bestFrameText: String?,
    /** [LabelParser.supportingLines] of the best frame, for the evidence view. */
    val supporting: LabelParser.SupportingLines = LabelParser.SupportingLines.EMPTY,
) {
    fun vote(field: ConsensusField): FieldVote = fields.getValue(field)

    /** Every core field has a winner that held for the whole stability window. */
    val coreStable: Boolean get() = CORE.all { vote(it).stable }

    companion object {
        val CORE = listOf(ConsensusField.NAME, ConsensusField.STRENGTH, ConsensusField.FREQUENCY, ConsensusField.DOSE_TEXT)
    }
}

/**
 * Per-field mode voting over the parses of successive accepted OCR frames. Pure Kotlin, not thread-safe.
 * Null/blank values and a NONE meal relation are "no evidence" and never vote. Ties go to the tied value
 * seen most recently. Frequency is the exception: only frames at the strongest evidence tier vote on its value.
 * It only combines what [LabelParser] produced, so it never invents a value.
 */
class ScanConsensus(private val stabilityWindow: Int = STABILITY_WINDOW) {
    private class Frame(val text: String, val parsed: ParsedLabel)

    private val frames = mutableListOf<Frame>()
    private val streaks = mutableMapOf<ConsensusField, Pair<Any?, Int>>()
    private var best: Frame? = null

    val acceptedFrames: Int get() = frames.size

    /** Raw OCR text of every accepted frame, in order (NDC search for the drug matcher). */
    val frameTexts: List<String> get() = frames.map { it.text }

    /**
     * Per accepted frame, its name-zone candidates as a drug-matcher source (a frame without a name zone abstains).
     * [knownStrength] is the label's parsed strength; it lets a unit-split name line ("NAME 100") anchor.
     */
    fun frameFragments(knownStrength: String? = null): List<DrugMatcher.Source> =
        frames.map { DrugMatcher.sourceOf(it.text, knownStrength = knownStrength) }

    /** Adds one accepted frame. The caller drops blank-text frames; [parsed] defaults to the unchanged parser. */
    fun add(text: String, parsed: ParsedLabel = LabelParser.parse(text)) {
        frames += Frame(text, parsed)
        ConsensusField.entries.forEach { field ->
            val key = winner(field)?.first
            val (prev, n) = streaks[field] ?: (null to 0)
            streaks[field] = key to if (n > 0 && key == prev) n + 1 else 1
        }
        best = pickBest()
    }

    fun result(): ConsensusResult {
        val winners = ConsensusField.entries.associateWith { winner(it) }
        fun <T> win(f: ConsensusField): T? {
            @Suppress("UNCHECKED_CAST")
            return winners.getValue(f)?.first as T?
        }
        // Different amounts at different anchors in ANY accepted frame: never flatten to a single amount.
        val doseVaries = frames.any { it.parsed.doseVaries }
        val parsed = ParsedLabel(
            name = surfaceName(winners.getValue(ConsensusField.NAME)?.first as String?),
            strength = win<String>(ConsensusField.STRENGTH).orEmpty(),
            doseText = if (doseVaries) "" else win<String>(ConsensusField.DOSE_TEXT).orEmpty(),
            doseVaries = doseVaries,
            frequency = win(ConsensusField.FREQUENCY),
            frequencyEvidence = winningEvidence(win<FrequencyKind>(ConsensusField.FREQUENCY)),
            mealRelation = win<MealRelation>(ConsensusField.MEAL_RELATION) ?: MealRelation.NONE,
            timeHint = win(ConsensusField.TIME_HINT),
            quantity = win(ConsensusField.QUANTITY),
            fillDate = win<LocalDate>(ConsensusField.FILL_DATE),
        )
        val fields = ConsensusField.entries.associateWith { f ->
            val w = winners.getValue(f)
            FieldVote(w?.second ?: 0, frames.size, w != null && (streaks[f]?.second ?: 0) >= stabilityWindow)
        }
        return ConsensusResult(parsed, fields, frames.size, best?.text, best?.let { LabelParser.supportingLines(it.text) } ?: LabelParser.SupportingLines.EMPTY)
    }

    /**
     * The session's frequency tier: the strongest evidence tier any accepted frame offers (EXPLICIT_COUNT > ANCHORED_DAILY
     * > BARE_DAILY). Only frames at this tier vote on the frequency value, so a few explicit "twice" frames outweigh any
     * number of bare "daily" frames (a dropped "twice" looks exactly like a bare "daily").
     */
    private fun sessionFrequencyTier(): FrequencyEvidence =
        frames.maxOfOrNull { ScanMerger.tierOf(it.parsed) } ?: FrequencyEvidence.NONE

    private fun winningEvidence(winner: FrequencyKind?): FrequencyEvidence =
        if (winner == null) FrequencyEvidence.NONE else sessionFrequencyTier()

    /** The field's vote key for one frame: null when the frame offers no evidence. */
    private fun key(field: ConsensusField, p: ParsedLabel): Any? = when (field) {
        ConsensusField.NAME -> p.name.normalizeName().ifEmpty { null }
        ConsensusField.STRENGTH -> p.strength.trim().ifEmpty { null }
        ConsensusField.DOSE_TEXT -> p.doseText.trim().ifEmpty { null }
        ConsensusField.FREQUENCY -> p.frequency
        ConsensusField.MEAL_RELATION -> p.mealRelation.takeIf { it != MealRelation.NONE }
        ConsensusField.QUANTITY -> p.quantity
        ConsensusField.FILL_DATE -> p.fillDate
        ConsensusField.TIME_HINT -> p.timeHint
    }

    /** Winning key and its vote count; ties go to the key whose latest occurrence is most recent. */
    private fun winner(field: ConsensusField): Pair<Any, Int>? {
        val counts = HashMap<Any, Int>()
        val last = HashMap<Any, Int>()
        val topTier = if (field == ConsensusField.FREQUENCY) sessionFrequencyTier() else null
        frames.forEachIndexed { i, f ->
            if (topTier != null && ScanMerger.tierOf(f.parsed) < topTier) return@forEachIndexed
            key(field, f.parsed)?.let { counts[it] = (counts[it] ?: 0) + 1; last[it] = i }
        }
        val top = counts.maxWithOrNull(compareBy({ it.value }, { last.getValue(it.key) })) ?: return null
        return top.key to top.value
    }

    /** Most frequent original spelling of the winning normalized name; ties to the most recent. */
    private fun surfaceName(normalized: String?): String {
        if (normalized == null) return ""
        val forms = frames.map { it.parsed.name.trim() }.filter { it.normalizeName() == normalized }
        val counts = forms.groupingBy { it }.eachCount()
        return counts.maxWithOrNull(compareBy({ it.value }, { forms.lastIndexOf(it.key) }))?.key.orEmpty()
    }

    private fun pickBest(): Frame? {
        val winners = ConsensusField.entries.associateWith { winner(it)?.first }
        // maxByOrNull returns the first maximum, so scan newest-first to break ties toward the latest frame.
        return frames.asReversed().maxByOrNull { f ->
            ConsensusField.entries.count { field -> winners.getValue(field)?.let { it == key(field, f.parsed) } == true }
        }
    }

    private fun String.normalizeName() = trim().lowercase().replace(Regex("\\s+"), " ")

    companion object {
        const val STABILITY_WINDOW = 10
    }
}
