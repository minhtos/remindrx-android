package com.minhtos.remindrx.domain

/** Combines the OCR text of several photos of one label into the single text the parser reads. */
object LabelText {
    /** Most photos of one label the scan step will collect. */
    const val MAX_PHOTOS = 3

    /**
     * Texts in the order the photos were taken, joined by a newline. Photos that found no text are skipped so they
     * add no blank lines; if none found text the result is empty.
     *
     * Labels wrap around the bottle: a line cut off in one photo appears in the next, and the parser already
     * tolerates the extra lines.
     */
    fun combine(texts: List<String>): String = texts.filter { it.isNotBlank() }.joinToString("\n")
}
