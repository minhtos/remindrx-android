package com.minhtos.remindrx.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.minhtos.remindrx.domain.Gray
import com.minhtos.remindrx.domain.PanoramaText
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Renders a stitched panorama and reads it once with the same on-device recognizer as the other scan paths. */
object PanoramaOcr {
    /** Wider than this is read in overlapping tiles. */
    const val MAX_TILE_WIDTH = 1400
    private const val OVERLAP = 0.25
    private const val UPSCALE_BELOW_HEIGHT = 960
    private const val UPSCALE = 1.5f

    fun render(gray: Gray): Bitmap {
        val argb = IntArray(gray.width * gray.height)
        for (y in 0 until gray.height) for (x in 0 until gray.width) {
            val v = gray[x, y].coerceIn(0, 255)
            argb[y * gray.width + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(argb, gray.width, gray.height, Bitmap.Config.ARGB_8888)
    }

    /** The bitmap that is both OCR'd and saved for the viewer: upscaled x1.5 when the working height is small. */
    fun forOcr(gray: Gray): Bitmap {
        val base = render(gray)
        if (gray.height >= UPSCALE_BELOW_HEIGHT) return base
        return Bitmap.createScaledBitmap(base, (base.width * UPSCALE).toInt(), (base.height * UPSCALE).toInt(), true)
    }

    suspend fun read(image: Bitmap): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val tiles = tileStarts(image.width).map { x ->
                val w = minOf(MAX_TILE_WIDTH, image.width - x)
                recognize(recognizer, Bitmap.createBitmap(image, x, 0, w, image.height))
            }
            return PanoramaText.merge(tiles)
        } finally {
            recognizer.close()
        }
    }

    /** Left edges of tiles covering [width] with 25% overlap; a single tile when it fits. */
    fun tileStarts(width: Int): List<Int> {
        if (width <= MAX_TILE_WIDTH) return listOf(0)
        val step = (MAX_TILE_WIDTH * (1 - OVERLAP)).toInt()
        val starts = mutableListOf<Int>()
        var x = 0
        while (x + MAX_TILE_WIDTH < width) { starts.add(x); x += step }
        starts.add(width - MAX_TILE_WIDTH)
        return starts
    }

    private suspend fun recognize(recognizer: com.google.mlkit.vision.text.TextRecognizer, tile: Bitmap): String =
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(tile, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it.text) }
                .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
        }
}
