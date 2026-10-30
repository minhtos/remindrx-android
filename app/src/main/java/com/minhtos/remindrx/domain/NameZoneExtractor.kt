package com.minhtos.remindrx.domain

/**
 * A drug-name candidate read from the name zone of a label. [name] is upper-case, space-joined, free of form,
 * directions and number tokens. [strength] ("100 mg") and [form] ("capsule"/"tablet"/"softgel") are what printed with it.
 */
data class NameCandidate(val name: String, val strength: String? = null, val form: String? = null)

/**
 * Where the drug name lives on a pharmacy label: on, or just above, the strength line ("DOXYCYCLINE MONO 100MG CAP").
 * It is not the patient name and not the directions. Pure Kotlin; works on one frame or a panorama strip.
 *
 * - Anchor: a line holding a strength token. The candidate is the letter tokens before the strength; when there are
 *   none (the line starts with the strength) the line above is read instead.
 * - Decontaminate: curved-label OCR merges neighbouring print lines, so directions/frequency words are removed from
 *   a candidate wherever they sit. A candidate with nothing left abstains.
 * - Furniture lines (phones, dates, Rx/Qty, pharmacy text, warnings/disposal) are never candidates.
 */
object NameZoneExtractor {
    // The number may carry OCR confusables (O/o, I/l) so a noisy "5OO MG" still anchors its line; such a strength is never reported.
    private val strengthToken = Regex("(?<![\\w.])([0-9OoIl][0-9OoIl.]*)\\s?(mcg|mg|ml|iu|units?|g|%)(?![a-z])", RegexOption.IGNORE_CASE)
    private val cleanNumber = Regex("\\d+(?:\\.\\d+)?")

    private fun anchor(line: String) = strengthToken.findAll(line).firstOrNull { m -> m.groupValues[1].any { it.isDigit() } }

    private val furniture = listOf(
        Regex("\\(?\\b\\d{3}\\)?[\\s.-]\\d{3}[\\s.-]\\d{4}\\b"),
        Regex("\\b\\d{3}[-.]\\d{4}\\b"),
        Regex("\\b\\d{1,2}/\\d{1,2}/(?:\\d{4}|\\d{2})\\b"),
        Regex(
            "\\b(?:rx|qty|quantity|refills?|pharmacy|pharm|store|walgreens|cvs|walmart|kroger|rite aid|phone|tel|dob|" +
                "keep out|do not|discard|pour|sink|drain|shake|warning|caution|expires?|exp)\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    /** Directions and frequency words that curved-label OCR glues onto a name line. */
    val DIRECTION_TOKENS = setOf(
        "take", "by", "mouth", "orally", "twice", "once", "daily", "every", "with", "food", "meal", "meals", "bedtime", "morning",
        "night", "hour", "hours", "hrs", "times", "time", "day", "days", "per", "as", "needed", "directed", "and", "or", "the", "for",
        "at", "to", "in", "of", "after", "before", "use", "one", "two", "three", "four", "am", "pm",
    )

    /** Dose-form words: the form is captured separately, never part of the name. */
    val FORM_TOKENS = setOf(
        "cap", "caps", "capsule", "capsules", "tab", "tabs", "tablet", "tablets", "softgel", "softgels", "oral", "usp",
    )

    fun isFurniture(line: String) = furniture.any { it.containsMatchIn(line) }

    fun candidates(text: String): List<NameCandidate> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<NameCandidate>()
        for ((i, line) in lines.withIndex()) {
            if (isFurniture(line)) continue
            val m = anchor(line) ?: continue
            val strength = strengthOf(m)
            val form = formOf(line)
            var before = alphaTokens(line.substring(0, m.range.first))
            if (before.isEmpty()) {
                // The strength opens its line: the name wrapped onto the line above (unless that is furniture or a strength line).
                val above = lines.getOrNull(i - 1)?.takeIf { !isFurniture(it) && anchor(it) == null } ?: continue
                before = alphaTokens(above)
            }
            val name = before.filter { it.lowercase() !in DIRECTION_TOKENS && it.lowercase() !in FORM_TOKENS }.joinToString(" ").uppercase()
            if (name.isNotEmpty()) out += NameCandidate(name, strength, form)
        }
        return out
    }

    /** Most frequent candidate name over the whole text; ties go to the longest. Null when the text has no name zone. */
    fun bestName(text: String): String? =
        candidates(text).groupingBy { it.name }.eachCount().entries
            .maxWithOrNull(compareBy({ it.value }, { it.key.length }))?.key

    private fun alphaTokens(s: String): List<String> =
        s.split(Regex("\\s+")).map { it.trim { c -> !c.isLetter() } }
            .filter { t -> t.count { it.isLetter() } >= 2 && t.all { it.isLetter() || it == '-' || it == '\'' } }

    private fun strengthOf(m: MatchResult): String? {
        val unit = m.groupValues[2].lowercase().let { if (it == "unit") "units" else it }
        if (unit == "%" || !cleanNumber.matches(m.groupValues[1])) return null
        return "${m.groupValues[1]} $unit"
    }

    private fun formOf(line: String): String? = when {
        Regex("\\b(?:caps?|capsules?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(line) -> "capsule"
        Regex("\\b(?:tabs?|tablets?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(line) -> "tablet"
        Regex("\\bsoftgels?\\b", RegexOption.IGNORE_CASE).containsMatchIn(line) -> "softgel"
        else -> null
    }
}
