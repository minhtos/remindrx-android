package com.minhtos.remindrx.domain

/**
 * Glue for one Rotate scan session: both channels' OCR goes through the drug matcher once, then the merger.
 * Pure Kotlin so the end-to-end path is unit-testable without a camera.
 */
object RotateScan {
    /** [consensus] and its per-frame inputs from the live channel; [panoramaText] is the single tiled OCR read of the stitched strip. */
    fun match(
        matcher: DrugMatcher,
        consensus: ConsensusResult?,
        frameFragments: List<List<String>>,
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
        val formHint = DrugMatcher.formHintOf(consensus?.parsed?.doseText.orEmpty(), panorama?.doseText.orEmpty())
            ?: DrugMatcher.formHintOf(*frameFragments.flatten().toTypedArray())
        val sources = frameFragments.map { DrugMatcher.Source(it) } +
            listOfNotNull(panoramaText?.takeIf { it.isNotBlank() }?.let { DrugMatcher.Source(DrugMatcher.fragmentsOf(it, panorama?.name.orEmpty()), DrugMatcher.PANORAMA_WEIGHT) })
        return matcher.match(sources, strength, formHint, frameTexts + listOfNotNull(panoramaText))
    }

    fun combine(
        matcher: DrugMatcher,
        consensus: ConsensusResult?,
        frameFragments: List<List<String>>,
        frameTexts: List<String>,
        panoramaText: String?,
    ): MergedScan {
        val drug = match(matcher, consensus, frameFragments, frameTexts, panoramaText)
        return ScanMerger.merge(
            consensus?.takeIf { it.acceptedFrames > 0 }?.let { ChannelRead.of(it) },
            panoramaText?.takeIf { it.isNotBlank() }?.let { ChannelRead.ofText(it) },
            drug,
        )
    }
}
