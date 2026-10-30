package com.minhtos.remindrx.ocr

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.minhtos.remindrx.domain.FrameOutcome
import com.minhtos.remindrx.domain.LabelStitcher
import com.minhtos.remindrx.domain.StitchState

/** What the live panorama UI shows after each candidate frame. [bitmap] is set only when the panorama grew. */
data class PanoramaProgress(
    val state: StitchState = StitchState.COLLECTING,
    val accepted: Int = 0,
    val rejectedGate: Int = 0,
    val rejectedBlur: Int = 0,
    val width: Int = 0,
    val canFinish: Boolean = false,
    val bitmap: Bitmap? = null,
)

/**
 * Feeds camera luma frames to a [LabelStitcher] at most every [minIntervalMs] (~6/s). Runs on the analysis
 * executor; [onProgress] is delivered on the main thread.
 */
class PanoramaAnalyzer(
    private val stitcher: LabelStitcher,
    private val minIntervalMs: Long = 160,
    private val onProgress: (PanoramaProgress) -> Unit,
) : ImageAnalysis.Analyzer {
    private val main = Handler(Looper.getMainLooper())
    private var lastStart = 0L
    @Volatile private var closed = false

    override fun analyze(image: ImageProxy) {
        try {
            process(image)
        } finally {
            image.close()
        }
    }

    /** Offers the frame to the stitcher if the interval has passed. Does not close [image]; the caller owns it. */
    fun process(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (closed || now - lastStart < minIntervalMs) return
        lastStart = now
        val plane = image.planes[0]
        val gray = LumaFrame.toGray(plane.buffer, plane.rowStride, plane.pixelStride, image.width, image.height, image.imageInfo.rotationDegrees)
        val outcome = try {
            stitcher.offer(gray, now)
        } catch (e: IllegalArgumentException) {
            FrameOutcome.IGNORED // frame size changed mid-scan (rotation); skip it, the panorama is untouched
        }
        publish(grew = outcome == FrameOutcome.ACCEPTED || outcome == FrameOutcome.WRAPPED)
    }

    /** Re-publish current counts, e.g. after the patient taps Done. */
    fun publish(grew: Boolean) {
        val bitmap = if (grew) stitcher.panorama()?.let { PanoramaOcr.render(it) } else null
        val p = PanoramaProgress(
            state = stitcher.state, accepted = stitcher.accepted, rejectedGate = stitcher.rejectedGate,
            rejectedBlur = stitcher.rejectedBlur, width = stitcher.width, canFinish = stitcher.canFinish, bitmap = bitmap,
        )
        main.post { if (!closed) onProgress(p) }
    }

    fun close() { closed = true }
}
