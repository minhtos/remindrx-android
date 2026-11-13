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
 * - Bare-number anchor: a line ending in a bare number whose unit sits on another line ("OXYCYCLINE MONO 100") also
 *   anchors, but only when that number is the known strength, or (strength unknown) the next line opens with a unit/form word.
 * - Furniture lines (phones, dates, Rx/Qty, pharmacy text, warnings/disposal) are never candidates.
 */
object NameZoneExtractor {
    // The number may carry OCR confusables (O/o, I/l) so a noisy "5OO MG" still anchors its line; such a strength is never reported.
    // A multi-component strength ("28-0.8MG", "10/25 MG") anchors exactly like a single one; its number group spans all components.
    private const val NUM = "[0-9OoIl][0-9OoIl.]*"
    private val strengthToken = Regex("(?<![\\w.])($NUM(?:\\s?[-/]\\s?$NUM)*)\\s?(mcg|mg|ml|iu|units?|g|%)(?![a-z])", RegexOption.IGNORE_CASE)
    private val componentSplit = Regex("\\s?[-/]\\s?")
    private val bareNumber = Regex("\\d+(?:\\.\\d+)?")
    private val UNIT_TOKENS = setOf("mg", "mcg", "ml", "iu", "g", "unit", "units")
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

    /** [knownStrength] is the label's parsed strength ("100 mg") when known; it lets a bare number anchor a name line. */
    fun candidates(text: String, knownStrength: String? = null): List<NameCandidate> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val known = knownStrength?.let(DrugMatcher::parseStrength)
        val out = mutableListOf<NameCandidate>()
        for ((i, line) in lines.withIndex()) {
            if (isFurniture(line)) continue
            val m = anchor(line)
            if (m == null) {
                bareNumberCandidate(line, lines.getOrNull(i + 1), known)?.let { out += it }
                continue
            }
            val strength = strengthOf(m)
            val form = formOf(line)
            var before = alphaTokens(line.substring(0, m.range.first))
            if (before.isEmpty()) {
                // The strength opens its line: the name wrapped onto the line above (unless that is furniture or a strength line).
                val above = lines.getOrNull(i - 1)?.takeIf { !isFurniture(it) && anchor(it) == null } ?: continue
                before = alphaTokens(above)
            }
            val name = cleanName(before)
            if (name.isNotEmpty()) out += NameCandidate(name, strength, form)
        }
        return out
    }

    /**
     * Unit-split strength: OCR put the number at the end of the name line and the unit on another line ("OXYCYCLINE MONO 100").
     * The last token must be a bare number equal to the known strength value; when no strength is known, the next line
     * must open with a unit or form word. Any other bare number (quantity, date piece) anchors nothing.
     */
    private fun bareNumberCandidate(line: String, next: String?, known: Pair<Double, String>?): NameCandidate? {
        val tokens = line.split(Regex("\\s+"))
        val number = tokens.last().takeIf { bareNumber.matches(it) } ?: return null
        val strength = if (known != null) {
            if (Math.abs(number.toDouble() - known.first) >= 1e-6) return null
            "$number ${known.second}"
        } else {
            val first = next?.split(Regex("\\s+"))?.first()?.lowercase()?.trim { !it.isLetter() }
            if (first == null || (first !in UNIT_TOKENS && first !in FORM_TOKENS)) return null
            null
        }
        val name = cleanName(alphaTokens(tokens.dropLast(1).joinToString(" ")))
        return if (name.isEmpty()) null else NameCandidate(name, strength, formOf(line))
    }

    private fun cleanName(tokens: List<String>) =
        tokens.filter { it.lowercase() !in DIRECTION_TOKENS && it.lowercase() !in FORM_TOKENS }.joinToString(" ").uppercase()

    /** Most frequent candidate name over the whole text; ties go to the longest. Null when the text has no name zone. */
    fun bestName(text: String, knownStrength: String? = null): String? =
        candidates(text, knownStrength).groupingBy { it.name }.eachCount().entries
            .maxWithOrNull(compareBy({ it.value }, { it.key.length }))?.key

    private fun alphaTokens(s: String): List<String> =
        s.split(Regex("\\s+")).map { it.trim { c -> !c.isLetter() } }
            .filter { t -> t.count { it.isLetter() } >= 2 && t.all { it.isLetter() || it == '-' || it == '\'' } }

    private fun strengthOf(m: MatchResult): String? {
        val unit = m.groupValues[2].lowercase().let { if (it == "unit") "units" else it }
        val parts = m.groupValues[1].split(componentSplit)
        if (unit == "%" || !parts.all { cleanNumber.matches(it) }) return null
        // The label's own string: separators kept as printed, spaces around them dropped ("10 / 25" -> "10/25").
        return "${m.groupValues[1].replace(Regex("\\s+"), "")} $unit"
    }

    private fun formOf(line: String): String? = when {
        Regex("\\b(?:caps?|capsules?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(line) -> "capsule"
        Regex("\\b(?:tabs?|tablets?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(line) -> "tablet"
        Regex("\\bsoftgels?\\b", RegexOption.IGNORE_CASE).containsMatchIn(line) -> "softgel"
        else -> null
    }
}
