package com.minhtos.remindrx.domain

/**
 * Compare-after merge for a Rotate session. The session's locked state is primary; today's final pass (consensus
 * result + panorama parse + final match, merged by [ScanMerger]) is only the CHECK read set against it:
 * - lock present, check agrees or is absent: the locked value with the lock's own flags;
 * - lock present, check disagrees on a safety field (drug identity, strength, frequency, dose, quantity): DISPUTED,
 *   both values labeled by origin ("From your scan" vs the check's source);
 * - lock absent: the check value with today's flags.
 * The name follows one ladder (see [name]). Meal relation, time hint and form disagreements stay notes, not disputes.
 * Pure Kotlin.
 */
object LockedMerge {
    fun merge(
        locked: LockedState,
        consensus: ChannelRead?,
        panorama: ChannelRead?,
        match: DrugMatch,
        panoramaStatus: PanoramaStatus = if (panorama != null) PanoramaStatus.PRESENT else PanoramaStatus.NO_FRAMES_ACCEPTED,
    ): MergedScan {
        val check = ScanMerger.merge(consensus, panorama, match, panoramaStatus)
        val named = name(locked.snapshot, match, check.name)

        val strength = overlay(locked.strength, check.strength, safety = true, same = ScanMerger::sameStrength).let { s ->
            named.entry?.let { againstEntry(s, it, named.source) } ?: s
        }
        val strengthAgrees = strength.value != null && strength.status != FieldStatus.DISPUTED
        val form = overlay(locked.form, check.form, safety = false, same = { a, b -> a.equals(b, ignoreCase = true) }, note = { "The label scan read a different form." })
            .let { f ->
                val entry = named.entry
                if (f.status == FieldStatus.MISSING && entry != null && strengthAgrees && !named.formAmbiguous) {
                    MergedField(entry.form, FieldStatus.CLEAN, listOf(named.source))
                } else f
            }
        return check.copy(
            name = named.field,
            strength = strength,
            form = form,
            frequency = frequency(locked.frequency ?: locked.provisionalFrequency, check.frequency),
            doseText = overlay(locked.doseText, check.doseText, safety = true, same = { a, b -> a.equals(b, ignoreCase = true) })
                // Varying per-anchor amounts in the check read outrank any single amount the session locked earlier.
                .let { d -> if (check.doseText.flag == FieldFlag.NEEDS_CLOSER_LOOK) check.doseText else d },
            mealRelation = overlay(
                locked.mealRelation, check.mealRelation, safety = false, same = { a, b -> a == b },
                note = { "The label scan read this as ${Summary.mealLabel(it).lowercase()}." },
            ),
            timeHint = overlay(locked.timeHint, check.timeHint, safety = false, same = { a, b -> a == b }, note = { "The label scan read a different time of day." }),
            quantity = ScanMerger.lattice(overlay(locked.quantity, check.quantity, safety = true, same = { a, b -> a == b })),
        )
    }

    // ---- name ladder --------------------------------------------------------------------------

    private class Named(val field: MergedField<String>, val entry: DrugEntry?, val source: ScanSource, val formAmbiguous: Boolean)

    private fun identity(e: DrugEntry) = DrugMatcher.tokens(e.name).joinToString(" ") + "|" + e.strengthKey

    private fun sourceOf(m: DrugMatch) = if (m.source == MatchSource.NDC_ANCHOR) ScanSource.NDC_ANCHOR else ScanSource.DRUG_MATCH

    /**
     * The only name policy.
     * 1. Locked CONFIDENT snapshot: its drug, CLEAN. (A final CONFIDENT match for a different drug is an identity
     *    disagreement: DISPUTED, both names shown.)
     * 2. Locked leader-only snapshot: a final CONFIDENT match for the same drug upgrades to CLEAN; for a different
     *    drug it is DISPUTED; otherwise the leader's canonical name, FLAGGED, source [BEST_MATCH_LABEL].
     * 3. No snapshot: the check read's name (final match per today's rules, else the zone-fragment fallback, flagged).
     */
    private fun name(snap: MatchSnapshot?, final: DrugMatch, check: MergedField<String>): Named {
        val finalEntry = final.entry?.takeIf { final.confidence == MatchConfidence.CONFIDENT }
        if (snap == null) {
            return Named(check, finalEntry, sourceOf(final), final.formAmbiguous)
        }
        val mine = snap.entry
        val lines = check.lines
        fun dispute(): Named {
            val theirs = finalEntry!!
            val field = MergedField<String>(
                null, FieldStatus.DISPUTED, lines = lines,
                candidates = listOf(Candidate(mine.displayName, ScanSource.LOCKED, listOf(mine.displayName)), Candidate(theirs.displayName, sourceOf(final), listOf(theirs.displayName))),
            )
            return Named(field, null, ScanSource.DRUG_MATCH, false)
        }
        if (finalEntry != null && identity(finalEntry) != identity(mine)) return dispute()
        if (snap.confident) {
            val source = if (snap.source == MatchSource.NDC_ANCHOR) ScanSource.NDC_ANCHOR else ScanSource.DRUG_MATCH
            return Named(MergedField(mine.displayName, FieldStatus.CLEAN, listOf(source), lines), mine, source, snap.formAmbiguous)
        }
        if (finalEntry != null) {
            return Named(MergedField(finalEntry.displayName, FieldStatus.CLEAN, listOf(sourceOf(final)), lines), finalEntry, sourceOf(final), final.formAmbiguous)
        }
        return Named(MergedField(mine.displayName, FieldStatus.FLAGGED, listOf(ScanSource.BEST_MATCH), lines, FieldFlag.CHECK_CAREFULLY), null, ScanSource.BEST_MATCH, false)
    }

    /** A settled strength against the drug-list entry that named the drug: the existing strength-vs-match dispute. */
    private fun againstEntry(strength: MergedField<String>, entry: DrugEntry, source: ScanSource): MergedField<String> {
        val value = strength.value ?: return strength
        if (strength.status == FieldStatus.DISPUTED || ScanMerger.sameStrength(value, entry.strengthText)) return strength
        return MergedField(
            null, FieldStatus.DISPUTED, lines = strength.lines,
            candidates = listOf(Candidate(value, strength.sources.firstOrNull() ?: ScanSource.LOCKED, strength.lines), Candidate(entry.strengthText, source, listOf(entry.displayName))),
        )
    }

    // ---- field overlay ------------------------------------------------------------------------

    private const val MAX_LINES = 4

    private fun checkOrigin(f: MergedField<*>) = if (ScanSource.LABEL_SCAN in f.sources) ScanSource.LABEL_SCAN else ScanSource.CHECK

    private fun <T> settleClean(lock: FieldLock<T>, check: MergedField<T>?): MergedField<T> =
        MergedField(lock.value, FieldStatus.CLEAN, sourcesOf(check), linesOf(lock, check))

    private fun sourcesOf(check: MergedField<*>?) =
        listOf(ScanSource.LOCKED) + listOfNotNull(ScanSource.LABEL_SCAN.takeIf { check != null && it in check.sources })

    private fun linesOf(lock: FieldLock<*>, check: MergedField<*>?) = (lock.lines + check?.lines.orEmpty()).distinct().take(MAX_LINES)

    /** Frequency keeps the existing tier rule: the stronger evidence of the two reads decides whether "daily" still asks for a look. */
    private fun settleFrequency(lock: FieldLock<FrequencyKind>, check: MergedField<FrequencyKind>?): MergedField<FrequencyKind> {
        val tier = maxOf(lock.tier ?: FrequencyEvidence.BARE_DAILY, check?.tier ?: FrequencyEvidence.NONE)
        return ScanMerger.single(lock.value, tier, sourcesOf(check), linesOf(lock, check))
    }

    /**
     * Frequency resolves by (value, tier) across the lock (or provisional bare reading) and the check read: the stronger
     * tier wins cleanly even when the values differ; the same tier with different values is DISPUTED; the same value
     * keeps the tier rule above, so a bare reading still asks for a closer look.
     */
    private fun frequency(lock: FieldLock<FrequencyKind>?, check: MergedField<FrequencyKind>): MergedField<FrequencyKind> {
        val theirs = check.value
        if (lock != null && theirs != null && check.status != FieldStatus.DISPUTED && lock.value != theirs) {
            val mine = lock.tier ?: FrequencyEvidence.BARE_DAILY
            val other = check.tier ?: FrequencyEvidence.BARE_DAILY
            if (other > mine) return ScanMerger.single(theirs, other, listOf(checkOrigin(check)), check.lines)
            if (mine > other) return ScanMerger.single(lock.value, mine, listOf(ScanSource.LOCKED), lock.lines)
        }
        return overlay(lock, check, safety = true, same = { a, b -> a == b }, settle = ::settleFrequency)
    }

    /**
     * Sets the check's merged field against the lock. [settle] builds the locked-value result when the check agrees
     * or has nothing. [safety] fields dispute on disagreement; the others keep the lock with a [note].
     */
    private fun <T> overlay(
        lock: FieldLock<T>?,
        check: MergedField<T>,
        safety: Boolean,
        same: (T, T) -> Boolean,
        note: (T) -> String = { "The label scan read a different value." },
        settle: (FieldLock<T>, MergedField<T>?) -> MergedField<T> = ::settleClean,
    ): MergedField<T> {
        if (lock == null) return check
        val mine = Candidate(lock.value, ScanSource.LOCKED, lock.lines.take(MAX_LINES), lock.tier)
        fun disputed(theirs: List<Candidate<T>>) = MergedField(
            null, FieldStatus.DISPUTED, lines = linesOf(lock, check), candidates = listOf(mine) + theirs,
        )
        if (check.status == FieldStatus.DISPUTED) {
            // The check's own two reads disagree; whichever of them differs from the lock stands against it.
            val against = check.candidates.filter { !same(lock.value, it.value) }
            if (against.isNotEmpty()) {
                return disputed(against.map { it.copy(source = if (it.source == ScanSource.LIVE_SCAN) ScanSource.CHECK else it.source) })
            }
            return settle(lock, null)
        }
        val theirs = check.value ?: return settle(lock, null)
        if (same(lock.value, theirs)) return settle(lock, check)
        if (safety) return disputed(listOf(Candidate(theirs, checkOrigin(check), check.lines.take(MAX_LINES), check.tier)))
        return MergedField(lock.value, FieldStatus.FLAGGED, listOf(ScanSource.LOCKED), linesOf(lock, check), FieldFlag.CHANNELS_DIFFER, note(theirs))
    }
}
