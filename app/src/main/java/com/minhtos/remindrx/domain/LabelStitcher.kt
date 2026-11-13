package com.minhtos.remindrx.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A grayscale image: [pixels] holds values 0..255, row-major with [stride] ints per row. */
class Gray(val width: Int, val height: Int, val pixels: IntArray, val stride: Int = width) {
    init { require(width > 0 && height > 0 && pixels.size >= stride * (height - 1) + width) }

    operator fun get(x: Int, y: Int): Int = pixels[y * stride + x]

    /** Box-downscale by an integer [factor]; edge remainders are dropped. */
    fun down(factor: Int): Gray {
        if (factor == 1) return this
        val w = max(1, width / factor)
        val h = max(1, height / factor)
        val out = IntArray(w * h)
        val area = factor * factor
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (j in 0 until factor) {
                val row = (y * factor + j) * stride + x * factor
                for (i in 0 until factor) s += pixels[row + i]
            }
            out[y * w + x] = s / area
        }
        return Gray(w, h, out)
    }

    fun crop(x0: Int, x1: Int): Gray {
        val w = x1 - x0
        val out = IntArray(w * height)
        for (y in 0 until height) System.arraycopy(pixels, y * stride + x0, out, y * w, w)
        return Gray(w, height, out)
    }

    fun mirrored(): Gray {
        val out = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) out[y * width + x] = pixels[y * stride + (width - 1 - x)]
        return Gray(width, height, out)
    }
}

/** Tunable gates. Defaults are the values chosen after tuning against the synthetic tests (see LabelStitcherTest). */
data class StitchConfig(
    val correlationThreshold: Double = 0.55,
    val minDxFraction: Double = 0.02,
    val maxDxFraction: Double = 0.35,
    val searchDxFraction: Double = 0.40,
    val maxDyFraction: Double = 0.05,
    /** Before the baseline exists only total mush (mean absolute horizontal gradient, 0..255 scale) is rejected. */
    val preBaselineFloor: Double = 0.3,
    /** The session sharpness baseline is the median score of this many evaluated frames, then frozen. */
    val baselineFrames: Int = 5,
    /** After the baseline exists, a frame scoring below this fraction of it is rejected as blur. */
    val relativeSharpness: Double = 0.5,
    val wrapMinWidthFactor: Double = 1.25,
    val wrapRegionFraction: Double = 0.35,
    /** A wrap match must overlap at least this fraction of the frame width. */
    val wrapMinOverlapFraction: Double = 0.20,
    /** Stricter than [correlationThreshold]: the wrap search is wider and its overlap partial, so chance matches are likelier. */
    val wrapCorrelationThreshold: Double = 0.70,
    val maxWidthFactor: Double = 6.0,
    val maxElapsedMs: Long = 60_000,
)

enum class StitchState { COLLECTING, COMPLETE, PARTIAL }

enum class FrameOutcome { ACCEPTED, REJECTED_GATE, REJECTED_BLUR, WRAPPED, IGNORED }

/** Result of one motion search: candidate(x, y) ≈ reference(x + dx, y + dy), with NCC [score]. */
data class Motion(val dx: Int, val dy: Int, val score: Double)

/**
 * Stitches a rotating label into one flat grayscale strip from a stream of same-sized grayscale frames.
 *
 * The no-distortion contract: a frame that fails ANY gate (sharpness, correlation, direction, |dx| range,
 * |dy| tolerance, vertical drift) leaves the panorama and the reference frame exactly as they were.
 * Pure Kotlin over [Gray] so it is testable off-device; an Android adapter converts camera frames.
 *
 * Convention: when the label moves, new content enters at the "leading" side. If the first accepted motion
 * shows content entering on the left, frames are mirrored internally so the panorama always grows rightward,
 * and [panorama] mirrors it back.
 */
class LabelStitcher(private val config: StitchConfig = StitchConfig()) {
    var state = StitchState.COLLECTING; private set
    var accepted = 0; private set
    var rejectedGate = 0; private set
    var rejectedBlur = 0; private set

    private val earlyScores = ArrayList<Double>()

    /** Frozen session sharpness baseline; null until [StitchConfig.baselineFrames] frames have been evaluated. */
    var baseline: Double? = null; private set

    private var frameW = 0
    private var frameH = 0
    private var anchor: Gray? = null
    private var mirror = false
    private var directionSet = false
    private var buf: IntArray? = null
    private var cap = 0
    private var panoW = 0
    private var yOff = 0
    private var startMs = -1L

    val width: Int get() = panoW

    /** True once the patient may tap Done (panorama at least [StitchConfig.wrapMinWidthFactor] frames wide). */
    val canFinish: Boolean get() = frameW > 0 && panoW >= config.wrapMinWidthFactor * frameW

    /** Offer a candidate frame at time [nowMs]. A non-accepted outcome changes nothing. */
    @Synchronized
    fun offer(frame: Gray, nowMs: Long): FrameOutcome {
        if (state != StitchState.COLLECTING) return FrameOutcome.IGNORED
        if (startMs < 0) startMs = nowMs
        if (nowMs - startMs >= config.maxElapsedMs) { state = StitchState.PARTIAL; return FrameOutcome.IGNORED }
        if (frameW == 0) { frameW = frame.width; frameH = frame.height }
        require(frame.width == frameW && frame.height == frameH) { "frame size changed" }

        val sharp = sharpness(frame)
        val base = baseline
        if (base == null) {
            if (sharp < config.preBaselineFloor) { rejectedBlur++; return FrameOutcome.REJECTED_BLUR }
            // Every frame that clears the mush floor is evaluated, whatever the later gates decide.
            earlyScores.add(sharp)
            if (earlyScores.size >= config.baselineFrames) baseline = earlyScores.sorted()[earlyScores.size / 2]
        } else if (sharp < config.relativeSharpness * base) {
            rejectedBlur++
            return FrameOutcome.REJECTED_BLUR
        }

        val ref = anchor
        if (ref == null) {
            anchor = frame
            accepted++
            return FrameOutcome.ACCEPTED
        }

        // Search both signs so a reversed frame is seen as reversed rather than as a bad match.
        val range = (config.searchDxFraction * frameW).roundToInt()
        val dyMax = (config.maxDyFraction * frameH).roundToInt()
        // Look past the dy tolerance so an out-of-tolerance tilt is measured and rejected, not clamped into range.
        val m = search(ref, frame, -range, range, 2 * dyMax, 0.5) ?: return reject()
        if (m.score < config.correlationThreshold) return reject()
        val absDx = abs(m.dx)
        if (absDx < config.minDxFraction * frameW || absDx > config.maxDxFraction * frameW) return reject()
        if (abs(m.dy) > dyMax) return reject()
        if (directionSet && (m.dx > 0) != !mirror) return reject()
        // Cumulative vertical drift is bounded too: a tilting bottle must not shear the strip.
        if (directionSet && abs(yOff + m.dy) > 2 * dyMax) return reject()

        if (!directionSet) {
            directionSet = true
            mirror = m.dx < 0
            val first = if (mirror) ref.mirrored() else ref
            cap = (config.maxWidthFactor * frameW).toInt() + frameW
            buf = IntArray(cap * frameH)
            writeColumns(first, 0, frameW, 0)
            panoW = frameW
        }
        val cand = if (mirror) frame.mirrored() else frame
        val dx = abs(m.dx)
        // In internal orientation the candidate's left edge sits `dx` right of the anchor's.
        val s0 = panoW - frameW + dx

        val wrapQ = findWrap(cand, s0, yOff + m.dy)
        append(cand, dx, m.dy)
        anchor = frame
        accepted++

        if (wrapQ != null) {
            panoW = min(panoW, s0 - wrapQ)
            state = StitchState.COMPLETE
            return FrameOutcome.WRAPPED
        }
        if (panoW >= config.maxWidthFactor * frameW) state = StitchState.PARTIAL
        return FrameOutcome.ACCEPTED
    }

    /** The patient tapped Done (or the caller gave up): freeze with what exists. */
    @Synchronized
    fun finish() {
        if (state == StitchState.COLLECTING) state = StitchState.PARTIAL
    }

    /** A copy of the current panorama in reading orientation, or null before the first motion is accepted. */
    @Synchronized
    fun panorama(): Gray? {
        val b = buf ?: return null
        val out = Gray(panoW, frameH, IntArray(panoW * frameH))
        for (y in 0 until frameH) System.arraycopy(b, y * cap, out.pixels, y * panoW, panoW)
        return if (mirror) out.mirrored() else out
    }

    // ---- internals ----

    private fun reject(): FrameOutcome { rejectedGate++; return FrameOutcome.REJECTED_GATE }

    /** Sliver = the [dx] columns the candidate reveals past the leading edge, placed with vertical offset. */
    private fun append(cand: Gray, dx: Int, dy: Int) {
        val room = cap - panoW
        val n = min(dx, room)
        yOff += dy
        writeColumns(cand, frameW - dx, frameW - dx + n, panoW)
        panoW += n
    }

    /** Copy candidate columns [c0, c1) to panorama column [to], rows shifted by yOff; uncovered rows repeat the edge row. */
    private fun writeColumns(src: Gray, c0: Int, c1: Int, to: Int) {
        val b = buf!!
        for (y in 0 until frameH) {
            val sy = (y - yOff).coerceIn(0, frameH - 1)
            for (x in c0 until c1) b[y * cap + to + (x - c0)] = src[x, sy]
        }
    }

    /**
     * Loop closure: does the candidate (at internal panorama position [s0]) match the panorama's left region?
     * Returns the candidate's offset q relative to the panorama start (≤ s0 - frameW means a real wrap), or null.
     * The implied label circumference s0 - q must be at least one frame wide, which also rules out the candidate
     * matching its own recent position.
     */
    private fun findWrap(cand: Gray, s0: Int, expectedDy: Int): Int? {
        val reach = s0 + frameW // panorama width once this candidate is appended
        if (reach < config.wrapMinWidthFactor * frameW) return null
        val b = buf!!
        val minOv = max(1, (config.wrapMinOverlapFraction * frameW).roundToInt())
        val qMin = -(frameW - minOv)
        // Implied label circumference s0 - q must be at least wrapMinWidthFactor frames wide.
        val qMax = min((config.wrapRegionFraction * reach).roundToInt(), s0 - (config.wrapMinWidthFactor * frameW).roundToInt())
        if (qMax < qMin) return null
        val regionW = min(panoW, qMax + frameW)
        val region = Gray(regionW, frameH, b, cap)
        val dyMax = (config.maxDyFraction * frameH).roundToInt()
        val m = search(region, cand, qMin, qMax, dyMax, minOv.toDouble() / frameW, expectedDy) ?: return null
        return if (m.score >= config.wrapCorrelationThreshold && m.dx <= qMax && m.dx >= qMin) m.dx else null
    }

    companion object {
        /** Mean absolute horizontal gradient, sampled on every other row. */
        fun sharpness(g: Gray): Double {
            var sum = 0L
            var n = 0L
            var y = 0
            while (y < g.height) {
                val row = y * g.stride
                for (x in 1 until g.width) { sum += abs(g.pixels[row + x] - g.pixels[row + x - 1]); n++ }
                y += 2
            }
            return if (n == 0L) 0.0 else sum.toDouble() / n
        }

        /**
         * NCC between cand(x, y) and ref(x + dx, y + dy) over their overlap, sampling every [ystep]-th row.
         * Returns -Infinity when the overlap is smaller than [minOverlap] columns, 0 for flat (zero-variance) patches.
         */
        fun ncc(ref: Gray, cand: Gray, dx: Int, dy: Int, ystep: Int, minOverlap: Int): Double {
            val x0 = max(0, -dx)
            val x1 = min(cand.width, ref.width - dx)
            val y0 = max(0, -dy)
            val y1 = min(cand.height, ref.height - dy)
            if (x1 - x0 < minOverlap || y1 - y0 < 1) return Double.NEGATIVE_INFINITY
            var n = 0L; var sa = 0L; var sb = 0L; var saa = 0L; var sbb = 0L; var sab = 0L
            var y = y0
            while (y < y1) {
                val ra = (y + dy) * ref.stride + dx
                val rb = y * cand.stride
                for (x in x0 until x1) {
                    val a = ref.pixels[ra + x]
                    val c = cand.pixels[rb + x]
                    sa += a; sb += c; saa += a * a; sbb += c * c; sab += a * c
                }
                n += (x1 - x0)
                y += ystep
            }
            if (n == 0L) return Double.NEGATIVE_INFINITY
            val cov = sab - sa.toDouble() * sb / n
            val va = saa - sa.toDouble() * sa / n
            val vb = sbb - sb.toDouble() * sb / n
            if (va <= 1e-9 || vb <= 1e-9) return 0.0
            return cov / sqrt(va * vb)
        }

        /**
         * Coarse-to-fine NCC search over dx in [dxMin, dxMax] and dy in ±[dyMax]. Three levels (÷4, ÷2, full
         * resolution) keep it cheap enough for ~6 frames/second on a phone. [minOverlapFraction] is of cand width.
         */
        fun search(ref: Gray, cand: Gray, dxMin: Int, dxMax: Int, dyMax: Int, minOverlapFraction: Double, dyCenter: Int = 0): Motion? {
            val minOv = max(1, (minOverlapFraction * cand.width).roundToInt())
            val dyMin = dyCenter - dyMax
            val dyHi = dyCenter + dyMax

            // Best finite NCC over dx in [dx0, dx1], dy in [dy0, dy1] at one resolution level, clamped to the allowed window.
            fun scan(r: Gray, c: Gray, f: Int, dx0: Int, dx1: Int, dy0: Int, dy1: Int, ystep: Int): Motion? {
                var best: Motion? = null
                for (dx in max(dx0, -Math.floorDiv(-dxMin, f))..min(dx1, Math.floorDiv(dxMax, f))) {
                    for (dy in max(dy0, -Math.floorDiv(-dyMin, f))..min(dy1, Math.floorDiv(dyHi, f))) {
                        val s = ncc(r, c, dx, dy, ystep, max(1, minOv / f))
                        if (s.isFinite() && (best == null || s > best.score)) best = Motion(dx, dy, s)
                    }
                }
                return best
            }

            // ÷4 over the whole window, ÷2 around that winner, then full resolution around the ÷2 winner.
            val b4 = scan(ref.down(4), cand.down(4), 4, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2, 1) ?: return null
            val b2 = scan(ref.down(2), cand.down(2), 2, b4.dx * 2 - 2, b4.dx * 2 + 2, b4.dy * 2 - 2, b4.dy * 2 + 2, 1) ?: return null
            return scan(ref, cand, 1, b2.dx * 2 - 1, b2.dx * 2 + 1, b2.dy * 2 - 1, b2.dy * 2 + 1, 2)
        }
    }
}
