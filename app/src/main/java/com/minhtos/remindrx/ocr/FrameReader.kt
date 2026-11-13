package com.minhtos.remindrx.ocr

import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Streaming counterpart of [LabelOcr]: reads camera frames with the same on-device recognizer, at most one in
 * flight and at most one every [minIntervalMs]. [onText] gets each non-blank result on the main thread.
 *
 * It does not own the frame: [submit] copies what it needs into a bitmap and returns, so the caller can close the
 * ImageProxy at once and the other channel (the panorama stitcher) keeps its frame rate while OCR is running.
 */
class FrameReader(private val minIntervalMs: Long = 200, private val onText: (String) -> Unit) {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    @Volatile private var inFlight = false
    @Volatile private var closed = false
    private var lastStart = 0L

    fun submit(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (closed || inFlight || now - lastStart < minIntervalMs) return
        inFlight = true
        lastStart = now
        val input = try {
            InputImage.fromBitmap(image.toBitmap(), image.imageInfo.rotationDegrees)
        } catch (e: Exception) {
            inFlight = false
            return
        }
        recognizer.process(input)
            .addOnSuccessListener { if (!closed && it.text.isNotBlank()) onText(it.text) }
            .addOnCompleteListener { inFlight = false }
    }

    fun close() {
        closed = true
        recognizer.close()
    }
}
