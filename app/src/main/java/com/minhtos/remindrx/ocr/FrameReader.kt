package com.minhtos.remindrx.ocr

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Streaming counterpart of [LabelOcr]: reads camera frames with the same on-device recognizer, at most one in
 * flight and at most one every [minIntervalMs]. [onText] gets each non-blank result on the main thread.
 */
class FrameReader(private val minIntervalMs: Long = 200, private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    @Volatile private var inFlight = false
    @Volatile private var closed = false
    private var lastStart = 0L

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        val media = image.image
        if (closed || inFlight || media == null || now - lastStart < minIntervalMs) {
            image.close()
            return
        }
        inFlight = true
        lastStart = now
        recognizer.process(InputImage.fromMediaImage(media, image.imageInfo.rotationDegrees))
            .addOnSuccessListener { if (!closed && it.text.isNotBlank()) onText(it.text) }
            .addOnCompleteListener {
                inFlight = false
                image.close()
            }
    }

    fun close() {
        closed = true
        recognizer.close()
    }
}
