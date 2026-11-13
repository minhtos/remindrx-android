package com.minhtos.remindrx.domain

/**
 * Glue for one Rotate scan session: both channels' OCR goes through the drug matcher once, then the merger.
 * Pure Kotlin so the end-to-end path is unit-testable without a camera.
 */
object RotateScan {
    /**
     * [consensus] and its per-frame inputs from the live channel ([frameSources] = each frame's name-zone candidates);
     * [panoramaText] is the single tiled OCR read of the stitched strip.
     */
    fun match(
        matcher: DrugMatcher,
        consensus: ConsensusResult?,
        frameSources: List<DrugMatcher.Source>,
        frameTexts: List<String>,
        panoramaText: String?,
    ): DrugMatch {
        val panorama = panoramaText?.takeIf { it.isNotBlank() }?.let { LabelParser.parse(it) }
        val c = consensus?.parsed?.strength.orEmpty()
        val p = panorama?.strength.orEmpty()
        // Two different strengths: do not let either prune the candidates; the merger will mark the dispute.
        val strength = when {
            c.isNotBlank() && p.isNotBlank() && !c.equals(p, ignoreCase = true) -> null
            else -> c.ifBlank { p }.ifBlank { null }
        }
        val zoneForms = (frameTexts + listOfNotNull(panoramaText)).flatMap { NameZoneExtractor.candidates(it, strength) }.mapNotNull { it.form }
        val formHint = DrugMatcher.formHintOf(consensus?.parsed?.doseText.orEmpty(), panorama?.doseText.orEmpty())
            ?: DrugMatcher.formHintOf(*zoneForms.toTypedArray())
        val sources = frameSources +
            listOfNotNull(panoramaText?.takeIf { it.isNotBlank() }?.let { DrugMatcher.sourceOf(it, DrugMatcher.PANORAMA_WEIGHT, strength) })
        return matcher.match(sources, strength, formHint, frameTexts + listOfNotNull(panoramaText))
    }

    /** [panoramaStatus] is the stitcher's reason when it produced no strip; null derives it from whether [panoramaText] exists. */
    fun combine(
        matcher: DrugMatcher,
        consensus: ConsensusResult?,
        frameSources: List<DrugMatcher.Source>,
        frameTexts: List<String>,
        panoramaText: String?,
        panoramaStatus: PanoramaStatus? = null,
        locked: LockedState = LockedState.EMPTY,
    ): MergedScan {
        val drug = match(matcher, consensus, frameSources, frameTexts, panoramaText)
        val hasText = !panoramaText.isNullOrBlank()
        // The final pass is only the CHECK read: the session's locked state is merged against it.
        return LockedMerge.merge(
            locked,
            consensus?.takeIf { it.acceptedFrames > 0 }?.let { ChannelRead.of(it) },
            panoramaText?.takeIf { it.isNotBlank() }?.let { ChannelRead.ofText(it) },
            drug,
            when {
                hasText -> PanoramaStatus.PRESENT
                panoramaStatus == PanoramaStatus.PRESENT -> PanoramaStatus.STRIP_UNREADABLE
                else -> panoramaStatus ?: PanoramaStatus.NO_FRAMES_ACCEPTED
            },
        )
    }
}
