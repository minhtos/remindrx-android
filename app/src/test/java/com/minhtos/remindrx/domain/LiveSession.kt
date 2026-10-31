package com.minhtos.remindrx.domain

/**
 * A Rotate session without a camera: frames go into the consensus and the locks one at a time, and the live drug match is
 * offered every [matchEvery] frames (the screen's ~1.2 s match cadence at the device's frame rate).
 */
class LiveSession(private val matcher: DrugMatcher = RealDrugs.matcher, private val matchEvery: Int = 3) {
    val consensus = ScanConsensus()
    val locks = SessionLocks()
    private var frames = 0

    fun frame(text: String) {
        consensus.add(text)
        locks.observe(consensus.result())
        frames++
        if (frames % matchEvery == 0) {
            val r = consensus.result()
            locks.offer(RotateScan.match(matcher, r, consensus.frameFragments(r.parsed.strength.ifBlank { null }), consensus.frameTexts, null))
        }
    }

    fun frames(texts: List<String>) = texts.forEach(::frame)

    /** Done: today's final pass is the check read, merged against the locks. */
    fun done(panoramaText: String? = null): MergedScan {
        val r = consensus.result()
        return RotateScan.combine(
            matcher, r, consensus.frameFragments(r.parsed.strength.ifBlank { null }), consensus.frameTexts, panoramaText,
            locked = locks.state(),
        )
    }
}
