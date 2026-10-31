package com.minhtos.remindrx.domain

/** One locked consensus value with the OCR lines it was read from; [tier] is set for the frequency lock only. */
data class FieldLock<T>(val value: T, val lines: List<String> = emptyList(), val tier: FrequencyEvidence? = null)

/** CONFIDENT outranks LEADER; LEADER is the matcher's top candidate when it was not confident. */
enum class SnapshotTier { LEADER, CONFIDENT }

/** The best drug-match state a scan session has seen: [entry] is the confident entry, or the leader when only a leader existed. */
data class MatchSnapshot(
    val entry: DrugEntry,
    val tier: SnapshotTier,
    val aggregate: Double,
    val share: Double,
    val margin: Double,
    val source: MatchSource? = null,
    val formAmbiguous: Boolean = false,
) {
    val confident: Boolean get() = tier == SnapshotTier.CONFIDENT
}

/** Everything a session has locked so far; immutable, so the UI and the merger read it without coordination. */
data class LockedState(
    val strength: FieldLock<String>? = null,
    val doseText: FieldLock<String>? = null,
    val frequency: FieldLock<FrequencyKind>? = null,
    /** A bare-"daily" winner: displayed, upgradable by stronger evidence, never locked. Null once [frequency] locks. */
    val provisionalFrequency: FieldLock<FrequencyKind>? = null,
    val mealRelation: FieldLock<MealRelation>? = null,
    val timeHint: FieldLock<TimeHint>? = null,
    val quantity: FieldLock<Int>? = null,
    val form: FieldLock<String>? = null,
    val snapshot: MatchSnapshot? = null,
) {
    companion object { val EMPTY = LockedState() }
}

/**
 * Session lock-in. Fed at the live cadence: [observe] after every accepted frame, [offer] with every live drug-match
 * computation. A consensus field locks the first time the consensus marks it stable and never changes afterwards;
 * the frequency locks only on an EXPLICIT_COUNT or ANCHORED_DAILY win, a BARE_DAILY win stays provisional.
 * The match keeps its BEST snapshot: CONFIDENT outranks leader-only, a higher aggregate wins within a tier, an exact
 * tie goes to the later snapshot. Any non-null leader is lockable; the 0.6 aggregate gate lives in the matcher's
 * CONFIDENT call only. One instance per scan session. Pure Kotlin; methods are synchronized because frames and the
 * match loop run on different threads.
 */
class SessionLocks {
    private var state = LockedState()

    @Synchronized fun state(): LockedState = state

    @Synchronized fun observe(result: ConsensusResult) {
        val p = result.parsed
        val s = result.supporting
        fun stable(f: ConsensusField) = result.vote(f).stable
        var next = state
        if (next.strength == null && stable(ConsensusField.STRENGTH) && p.strength.isNotBlank()) {
            next = next.copy(strength = FieldLock(p.strength, s.nameStrength))
        }
        if (next.doseText == null && stable(ConsensusField.DOSE_TEXT) && p.doseText.isNotBlank()) {
            next = next.copy(doseText = FieldLock(p.doseText, s.directions))
            ScanMerger.formOfDose(p.doseText)?.let { next = next.copy(form = FieldLock(it, s.directions)) }
        }
        if (next.frequency == null && p.frequency != null) {
            // The consensus value already comes from the strongest tier present. A frequency with no recorded tier is bare.
            val tier = p.frequencyEvidence.takeIf { it != FrequencyEvidence.NONE } ?: FrequencyEvidence.BARE_DAILY
            val reading = FieldLock(p.frequency, s.directions, tier)
            next = when {
                // Only an explicit count or an anchored daily locks; a bare "daily" never does.
                tier != FrequencyEvidence.BARE_DAILY && stable(ConsensusField.FREQUENCY) -> next.copy(frequency = reading, provisionalFrequency = null)
                // A bare winner is shown and stays upgradable; anything stronger that has not settled yet is simply not provisional.
                tier == FrequencyEvidence.BARE_DAILY -> next.copy(provisionalFrequency = reading)
                else -> next.copy(provisionalFrequency = null)
            }
        }
        if (next.mealRelation == null && stable(ConsensusField.MEAL_RELATION) && p.mealRelation != MealRelation.NONE) {
            next = next.copy(mealRelation = FieldLock(p.mealRelation, s.directions))
        }
        if (next.timeHint == null && stable(ConsensusField.TIME_HINT) && p.timeHint != null) {
            next = next.copy(timeHint = FieldLock(p.timeHint, s.directions))
        }
        if (next.quantity == null && stable(ConsensusField.QUANTITY) && p.quantity != null) {
            next = next.copy(quantity = FieldLock(p.quantity, s.quantity))
        }
        state = next
    }

    @Synchronized fun offer(match: DrugMatch) {
        val leader = match.leader ?: return
        val confident = match.confidence == MatchConfidence.CONFIDENT && match.entry != null
        val offered = MatchSnapshot(
            entry = if (confident) match.entry!! else leader,
            tier = if (confident) SnapshotTier.CONFIDENT else SnapshotTier.LEADER,
            aggregate = match.score, share = match.voteShare, margin = match.margin,
            source = match.source, formAmbiguous = match.formAmbiguous,
        )
        val kept = state.snapshot
        if (kept == null || beats(offered, kept)) state = state.copy(snapshot = offered)
    }

    private fun beats(offered: MatchSnapshot, kept: MatchSnapshot): Boolean = when {
        offered.tier != kept.tier -> offered.tier > kept.tier
        else -> offered.aggregate >= kept.aggregate
    }
}
