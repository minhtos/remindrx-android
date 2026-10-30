package com.minhtos.remindrx.domain

import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Synthetic, off-device proof of the stitcher. The "label" is a deterministic pseudo-random texture with
 * high-contrast bar and block features, circular so a rotation can wrap. No real images, no patient data.
 */
class LabelStitcherTest {
    private val frameW = 240
    private val frameH = 160
    private val margin = 12 // extra label rows so slices can be offset vertically

    private class Lcg(var s: Long) {
        fun next(): Int { s = s * 6364136223846793005L + 1442695040888963407L; return ((s ushr 33) and 0x7fffffff).toInt() }
        fun range(n: Int) = next() % n
    }

    /** Width [w] x height [h] texture: smoothed multi-scale noise plus bars and text-like blocks. */
    private fun label(w: Int, h: Int, seed: Long): Array<IntArray> {
        val rnd = Lcg(seed)
        val px = Array(h) { IntArray(w) }
        for ((scale, amp) in listOf(3 to 70, 8 to 60, 20 to 40)) {
            val gw = w / scale + 2; val gh = h / scale + 2
            val grid = Array(gh) { IntArray(gw) { rnd.range(256) } }
            for (y in 0 until h) for (x in 0 until w) {
                val gx = x / scale; val gy = y / scale
                val fx = (x % scale).toDouble() / scale; val fy = (y % scale).toDouble() / scale
                val top = grid[gy][gx] * (1 - fx) + grid[gy][(gx + 1) % gw] * fx
                val bot = grid[gy + 1][gx] * (1 - fx) + grid[gy + 1][(gx + 1) % gw] * fx
                px[y][x] += ((top * (1 - fy) + bot * fy) * amp / 255).toInt()
            }
        }
        repeat(w / 18) { // vertical bars and text-like blocks
            val x0 = rnd.range(w - 8); val bw = 2 + rnd.range(5); val y0 = rnd.range(h / 2); val bh = h / 4 + rnd.range(h / 2)
            val v = if (rnd.range(2) == 0) 10 else 245
            for (y in y0 until minOf(h, y0 + bh)) for (x in x0 until x0 + bw) px[y][x] = v
        }
        for (y in 0 until h) for (x in 0 until w) px[y][x] = px[y][x].coerceIn(0, 255)
        return px
    }

    private fun slice(l: Array<IntArray>, s: Int, dy: Int = 0, noise: Lcg? = null, circular: Boolean = true): Gray {
        val lw = l[0].size
        val out = IntArray(frameW * frameH)
        for (y in 0 until frameH) for (x in 0 until frameW) {
            val sx = if (circular) Math.floorMod(s + x, lw) else s + x
            var v = l[margin + y + dy][sx]
            if (noise != null) v = (v + noise.range(7) - 3).coerceIn(0, 255)
            out[y * frameW + x] = v
        }
        return Gray(frameW, frameH, out)
    }

    private fun boxBlur(g: Gray, r: Int): Gray {
        val out = IntArray(g.pixels.size)
        for (y in 0 until g.height) for (x in 0 until g.width) {
            var s = 0; var n = 0
            for (j in -r..r) for (i in -r..r) {
                val xx = x + i; val yy = y + j
                if (xx in 0 until g.width && yy in 0 until g.height) { s += g[xx, yy]; n++ }
            }
            out[y * g.width + x] = s / n
        }
        return Gray(g.width, g.height, out)
    }

    private val lw = 1200 // 5 frame widths: inside the 6x cap, so a full wrap is reachable
    private val src = label(lw, frameH + 2 * margin, 42)

    private fun stitcherAfter(vararg offsets: Int, circular: Boolean = true): LabelStitcher {
        val st = LabelStitcher()
        offsets.forEachIndexed { i, s -> st.offer(slice(src, s, circular = circular), i * 150L) }
        return st
    }

    @Test fun shiftEstimationRecoversKnownDx() {
        for (dx in listOf(8, 20, 37, 60, 84)) for (dy in listOf(-5, 0, 6)) {
            val ref = slice(src, 100, dy = 0)
            val cand = slice(src, 100 + dx, dy = dy)
            val m = LabelStitcher.search(ref, cand, -96, 96, 8, 0.5)!!
            assertEquals("dx for true $dx/$dy", dx, m.dx)
            assertEquals("dy for true $dx/$dy", dy, m.dy)
            assertTrue("score ${m.score}", m.score > 0.9)
        }
    }

    @Test fun shiftEstimationSurvivesSensorNoise() {
        val noise = Lcg(7)
        val m = LabelStitcher.search(slice(src, 300, noise = noise), slice(src, 345, noise = noise), -96, 96, 8, 0.5)!!
        assertTrue("dx ${m.dx}", abs(m.dx - 45) <= 1)
        assertTrue("score ${m.score}", m.score > 0.8)
    }

    @Test fun firstFramesAreAcceptedAndGrowPanorama() {
        val st = stitcherAfter(0, 50, 100)
        assertEquals(3, st.accepted)
        assertEquals(frameW + 100, st.width)
        assertEquals(StitchState.COLLECTING, st.state)
    }

    @Test fun rejectsReversedDirectionAndChangesNothing() {
        val st = stitcherAfter(0, 50, 100)
        val before = st.panorama()!!.pixels.copyOf()
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(src, 60), 1000)) // went backwards
        assertEquals(1, st.rejectedGate)
        assertEquals(3, st.accepted)
        assertEquals(frameW + 100, st.width)
        assertTrue(before.contentEquals(st.panorama()!!.pixels))
        // And the stitcher still works afterwards: anchor was not disturbed.
        assertEquals(FrameOutcome.ACCEPTED, st.offer(slice(src, 150), 1100))
    }

    @Test fun rejectsZeroShift() {
        val st = stitcherAfter(0, 50)
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(src, 50), 1000))
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(src, 51), 1100)) // 1 px < 2% of 240
        assertEquals(2, st.accepted)
    }

    @Test fun rejectsSixtyPercentJump() {
        val st = stitcherAfter(0, 50)
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(src, 50 + (frameW * 0.6).toInt()), 1000))
        assertEquals(2, st.accepted)
        assertEquals(frameW + 50, st.width)
    }

    @Test fun rejectsJustAboveMaxDx() {
        val st = stitcherAfter(0, 50)
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(src, 50 + 90), 1000)) // 37.5% > 35%
        assertEquals(FrameOutcome.ACCEPTED, st.offer(slice(src, 50 + 80), 1100)) // 33%
    }

    /** Squash contrast around mid-gray: sharpness scales by [k], mimicking a low-texture, downscaled real frame. */
    private fun flatten(g: Gray, k: Double) =
        Gray(g.width, g.height, IntArray(g.pixels.size) { (128 + (g.pixels[it] - 128) * k).roundToInt() })

    private fun lowSlice(s: Int, dy: Int = 0) = flatten(slice(src, s, dy = dy), 0.10)

    /** [n] sharp frames at 50 px/frame: enough to freeze the baseline (K = 5) with room to spare. */
    private fun warmedUp(n: Int = 6, frame: (Int) -> Gray = { slice(src, it) }): LabelStitcher {
        val st = LabelStitcher()
        repeat(n) { st.offer(frame(it * 50), it * 150L) }
        return st
    }

    @Test fun rejectsBlurredSliceAndAcceptsSharpOne() {
        val sharp = slice(src, 300)
        val blurred = boxBlur(slice(src, 300), 5)
        val sharpScore = LabelStitcher.sharpness(sharp)
        val blurScore = LabelStitcher.sharpness(blurred)
        println("sharpness: sharp=$sharpScore blurred(11x11 box)=$blurScore")
        assertTrue(blurScore < StitchConfig().relativeSharpness * sharpScore)
        val st = warmedUp()
        assertEquals(6, st.accepted)
        assertEquals(FrameOutcome.REJECTED_BLUR, st.offer(blurred, 1000))
        assertEquals(1, st.rejectedBlur)
        assertEquals(6, st.accepted)
        assertEquals(FrameOutcome.ACCEPTED, st.offer(sharp, 1100)) // same region, sharp this time
    }

    @Test fun lowGradientSharpFramesStitchFully() {
        // Device failure: real frames scored far under the old absolute 3.0 floor and starved the stitcher.
        val scores = (0 until 5).map { LabelStitcher.sharpness(lowSlice(it * 200)) }
        println("low-gradient sharp scores: $scores")
        assertTrue("scores $scores", scores.all { it in 0.8..1.6 })
        val jitter = Lcg(5)
        val st = LabelStitcher()
        var s = 0
        var t = 0L
        var frames = 0
        while (st.state == StitchState.COLLECTING && frames < 200) {
            st.offer(lowSlice(s, dy = jitter.range(5) - 2), t)
            s += 30 + jitter.range(45)
            t += 166
            frames++
        }
        println("low-gradient rotation: state=${st.state} frames=$frames accepted=${st.accepted} rejBlur=${st.rejectedBlur} baseline=${st.baseline}")
        assertEquals(StitchState.COMPLETE, st.state)
        assertEquals(0, st.rejectedBlur)
        assertTrue("width ${st.width}", abs(st.width - lw) <= 8)
    }

    @Test fun blurredFrameInsideLowGradientSequenceIsRejected() {
        val st = warmedUp { lowSlice(it) }
        val base = st.baseline!!
        assertTrue("baseline $base", base in 0.8..1.6)
        val blurred = boxBlur(lowSlice(300), 5)
        val blurScore = LabelStitcher.sharpness(blurred)
        println("low-gradient baseline=$base blurred=$blurScore")
        assertTrue(blurScore < 0.5 * base)
        val accepted = st.accepted
        assertEquals(FrameOutcome.REJECTED_BLUR, st.offer(blurred, 1000))
        assertEquals(1, st.rejectedBlur)
        assertEquals(accepted, st.accepted)
        assertEquals(FrameOutcome.ACCEPTED, st.offer(lowSlice(300), 1100))
    }

    @Test fun mushNeverSeedsBeforeBaseline() {
        val st = LabelStitcher()
        val flat = Gray(frameW, frameH, IntArray(frameW * frameH) { 127 })
        assertEquals(FrameOutcome.REJECTED_BLUR, st.offer(flat, 0))
        assertEquals(1, st.rejectedBlur)
        assertEquals(0, st.accepted)
        assertEquals(null, st.baseline)
        assertEquals(FrameOutcome.ACCEPTED, st.offer(slice(src, 0), 100)) // a real frame can still seed
    }

    @Test fun baselineFreezesAfterKFrames() {
        val st = LabelStitcher()
        repeat(4) { st.offer(slice(src, it * 50), it * 150L) }
        assertEquals(null, st.baseline)
        st.offer(slice(src, 200), 600)
        val frozen = st.baseline!!
        // Later frames, sharper or not, must not move it.
        repeat(5) { st.offer(flatten(slice(src, 250 + it * 50), 0.7), 700L + it * 150) }
        assertEquals(frozen, st.baseline!!, 0.0)
    }

    @Test fun mostlyBlurrySequenceSeedsLowBaselineAndStillStitches() {
        // Mediocre frames seed the baseline; the gate then tracks that session rather than starving it.
        val st = warmedUp(8) { boxBlur(slice(src, it), 3) }
        val base = st.baseline!!
        val sharpScore = LabelStitcher.sharpness(slice(src, 0))
        println("mostly-blurry: baseline=$base sharp=$sharpScore accepted=${st.accepted} rejBlur=${st.rejectedBlur}")
        assertTrue(base < 0.5 * sharpScore)
        assertEquals(8, st.accepted)
        assertEquals(0, st.rejectedBlur)
        // A sharper frame is never rejected as blur; a frame much blurrier than the session is.
        assertEquals(FrameOutcome.ACCEPTED, st.offer(slice(src, 400), 2000))
        assertEquals(FrameOutcome.REJECTED_BLUR, st.offer(boxBlur(slice(src, 450), 9), 2100))
    }

    @Test fun rejectsUnrelatedSlice() {
        val other = label(lw, frameH + 2 * margin, 9001)
        val st = stitcherAfter(0, 50)
        val scores = (0 until 8).map { i ->
            val g = slice(other, i * 150)
            assertTrue(LabelStitcher.sharpness(g) > StitchConfig().preBaselineFloor)
            LabelStitcher.search(slice(src, 50), g, -96, 96, 8, 0.5)!!.score
        }
        println("unrelated-slice best NCC over 8 slices: max=${scores.max()} (threshold ${StitchConfig().correlationThreshold})")
        assertTrue(scores.max() < StitchConfig().correlationThreshold)
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(other, 400), 1000))
        assertEquals(2, st.accepted)
    }

    @Test fun rejectsExcessiveVerticalMotion() {
        val st = stitcherAfter(0, 50)
        // 10 px = 6.25% of 160 > 5%
        assertEquals(FrameOutcome.REJECTED_GATE, st.offer(slice(src, 100, dy = 10), 1000))
        assertEquals(2, st.accepted)
    }

    @Test fun wrapDoesNotFireOnMidLabelSlices() {
        // Linear walk well past 1.25 frame widths but never revisiting the start.
        val offsets = (0..14).map { it * 60 } // 0..840 on a 1500-wide label, no revisit
        val st = LabelStitcher()
        var wrapped = false
        offsets.forEachIndexed { i, s -> if (st.offer(slice(src, s), i * 150L) == FrameOutcome.WRAPPED) wrapped = true }
        assertFalse(wrapped)
        assertEquals(StitchState.COLLECTING, st.state)
        assertEquals(frameW + 840, st.width)
    }

    @Test fun wrapFiresWhenSliceMatchesPanoramaStart() {
        // Walk the whole label then offer a slice that overlaps the start again.
        val st = LabelStitcher()
        var t = 0L
        var s = 0
        var result = FrameOutcome.ACCEPTED
        while (s < lw + 60 && st.state == StitchState.COLLECTING) { result = st.offer(slice(src, s), t); s += 60; t += 150 }
        assertEquals(StitchState.COMPLETE, st.state)
        assertEquals(FrameOutcome.WRAPPED, result)
        println("wrap: stopped at s=${s - 60}, panorama width=${st.width} vs label $lw")
        assertTrue("width ${st.width}", abs(st.width - lw) <= 6)
    }

    @Test fun fullSyntheticRotationAssemblesTheSourceLabel() {
        val noise = Lcg(11)
        val jitter = Lcg(5)
        val st = LabelStitcher()
        var s = 0
        var t = 0L
        var frames = 0
        while (st.state == StitchState.COLLECTING && frames < 200) {
            val dy = jitter.range(5) - 2
            st.offer(slice(src, s, dy = dy, noise = noise), t)
            s += 30 + jitter.range(45) // 30..74 px per frame: 12%..31% of the frame
            t += 166
            frames++
        }
        val pano = st.panorama()!!
        println("rotation: state=${st.state} frames=$frames accepted=${st.accepted} rejGate=${st.rejectedGate} rejBlur=${st.rejectedBlur} width=${pano.width} label=$lw")
        assertEquals(StitchState.COMPLETE, st.state)
        assertTrue("width ${pano.width}", abs(pano.width - lw) <= 8)
        // Pixel fidelity over the covered range, away from the 12 px vertical-jitter rows at top/bottom.
        var sum = 0L; var n = 0L; var bad = 0L
        for (y in 6 until frameH - 6) for (x in 0 until minOf(pano.width, lw)) {
            val d = abs(pano[x, y] - src[margin + y][x]); sum += d; n++; if (d > 40) bad++
        }
        val mad = sum.toDouble() / n
        println("fidelity: mean abs diff=$mad  pixels off by >40: ${100.0 * bad / n}%")
        assertTrue("mean abs diff $mad", mad < 12.0)
        assertTrue("bad fraction ${bad.toDouble() / n}", bad.toDouble() / n < 0.06)
    }

    @Test fun reverseRotationAssemblesMirroredInternallyButReadsNormally() {
        val st = LabelStitcher()
        var s = 900
        var t = 0L
        repeat(12) { st.offer(slice(src, s), t); s -= 60; t += 166 }
        val pano = st.panorama()!!
        assertEquals(frameW + 11 * 60, pano.width)
        // Panorama covers label columns [s+60 .. 900+frameW): compare in reading orientation.
        val left = 900 - 11 * 60
        var bad = 0L; var n = 0L
        for (y in 4 until frameH - 4) for (x in 0 until pano.width) { n++; if (abs(pano[x, y] - src[margin + y][left + x]) > 40) bad++ }
        println("reverse rotation: bad fraction ${bad.toDouble() / n}")
        assertTrue(bad.toDouble() / n < 0.03)
    }

    @Test fun widthCapStopsPartial() {
        val cfg = StitchConfig(maxWidthFactor = 2.0)
        val st = LabelStitcher(cfg)
        var s = 0
        var i = 0
        while (st.state == StitchState.COLLECTING && i < 100) { st.offer(slice(src, s), i * 150L); s += 60; i++ }
        assertEquals(StitchState.PARTIAL, st.state)
        assertTrue(st.width >= 2 * frameW && st.width <= 2 * frameW + 60)
    }

    @Test fun timeCapStopsPartial() {
        val st = stitcherAfter(0, 50, 100)
        st.offer(slice(src, 150), 61_000)
        assertEquals(StitchState.PARTIAL, st.state)
        assertEquals(frameW + 100, st.width)
        assertNotNull(st.panorama())
    }

    @Test fun finishFreezesAsPartial() {
        val st = stitcherAfter(0, 50, 100)
        assertTrue(st.canFinish)
        st.finish()
        assertEquals(StitchState.PARTIAL, st.state)
        assertEquals(FrameOutcome.IGNORED, st.offer(slice(src, 150), 1000))
    }
}
