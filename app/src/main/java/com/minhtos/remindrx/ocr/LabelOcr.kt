package com.minhtos.remindrx.ocr

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * On-device text recognition (ML Kit bundled Latin model). The image never leaves the phone and the app holds
 * no network permission. Returns the recognized text verbatim, line breaks included.
 */
object LabelOcr {
    suspend fun read(context: Context, image: Uri): String = suspendCancellableCoroutine { cont ->
        val input = try {
            InputImage.fromFilePath(context, image)
        } catch (e: java.io.IOException) {
            cont.resumeWithException(e)
            return@suspendCancellableCoroutine
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(input)
            .addOnSuccessListener { if (cont.isActive) cont.resume(it.text) }
            .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
            .addOnCompleteListener { recognizer.close() }
    }
}
