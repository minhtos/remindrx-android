package com.minhtos.remindrx.ocr

import com.minhtos.remindrx.domain.Gray
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Converts the Y (luma) plane of a camera frame to the stitcher's working image: rotated upright, box-downscaled
 * toward [TARGET_HEIGHT] rows, and cropped to the central band (top and bottom [MARGIN] ignored).
 * Pure JVM over a [ByteBuffer] so the rotation maths is unit-testable.
 */
object LumaFrame {
    const val TARGET_HEIGHT = 640
    const val MARGIN = 0.15

    fun toGray(y: ByteBuffer, rowStride: Int, pixelStride: Int, rawW: Int, rawH: Int, rotationDegrees: Int): Gray {
        val sideways = rotationDegrees == 90 || rotationDegrees == 270
        val upW = if (sideways) rawH else rawW
        val upH = if (sideways) rawW else rawH
        val s = max(1, (upH.toDouble() / TARGET_HEIGHT).roundToInt())
        val w = upW / s
        val fullH = upH / s
        val top = (fullH * MARGIN).toInt()
        val h = (fullH * (1 - MARGIN)).toInt() - top
        val out = IntArray(w * h)
        val area = s * s
        for (oy in 0 until h) for (ox in 0 until w) {
            var sum = 0
            for (by in 0 until s) for (bx in 0 until s) {
                val ux = ox * s + bx
                val uy = (oy + top) * s + by
                val rx: Int
                val ry: Int
                when (rotationDegrees) {
                    90 -> { rx = uy; ry = rawH - 1 - ux }
                    180 -> { rx = rawW - 1 - ux; ry = rawH - 1 - uy }
                    270 -> { rx = rawW - 1 - uy; ry = ux }
                    else -> { rx = ux; ry = uy }
                }
                sum += y.get(ry * rowStride + rx * pixelStride).toInt() and 0xFF
            }
            out[oy * w + ox] = sum / area
        }
        return Gray(w, h, out)
    }
}
