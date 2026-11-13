package com.minhtos.remindrx.domain

/** Merges OCR text from overlapping horizontal tiles of one panorama, in tile order. */
object PanoramaText {
    /**
     * Joins [tiles]; a line is dropped when a line with the same normalized text (case and punctuation ignored)
     * already appeared in the previous tile, because the 25% tile overlap reads seam text twice.
     * Words cut in half at a seam are NOT repaired — only whole identical lines are deduplicated.
     */
    fun merge(tiles: List<String>): String {
        val out = mutableListOf<String>()
        var previous = emptySet<String>()
        for (tile in tiles) {
            val lines = tile.lines().map { it.trim() }.filter { it.isNotEmpty() }
            for (line in lines) if (normalize(line) !in previous) out.add(line)
            previous = lines.map(::normalize).toSet()
        }
        return out.joinToString("\n")
    }

    private fun normalize(line: String) = line.lowercase().filter { it.isLetterOrDigit() }
}
