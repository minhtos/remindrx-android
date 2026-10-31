package com.minhtos.remindrx.domain

import java.time.LocalDate
import java.time.Month

/** Time-of-day wording on the label. Only used to pre-pick a once-daily dose time; the patient confirms it. */
enum class TimeHint { MORNING, EVENING, BEDTIME }

/**
 * How much of the frequency the label text actually said. Additive evidence for the scan merger; it never changes
 * which [FrequencyKind] the parser returns.
 * - [EXPLICIT_COUNT]: a count or schedule ("twice daily", "2 times daily", "once daily", TID/QID, weekly...), or two or
 *   more enumerated administration anchors ("once in the morning and once in the evening").
 * - [ANCHORED_DAILY]: a bare "daily" (or "every morning") plus one singular anchor (morning/evening/bedtime).
 * - [BARE_DAILY]: "daily" and nothing else; a dropped "twice" would look exactly like this.
 * - [NONE]: no frequency read.
 */
enum class FrequencyEvidence { NONE, BARE_DAILY, ANCHORED_DAILY, EXPLICIT_COUNT }

/**
 * Prefill read from OCR text. Every field is a suggestion: the patient confirms or corrects all of it.
 * [frequency] is null whenever the label is unreadable or says something the app does not schedule
 * (as needed, hourly intervals, five times a day, tapers...). It is never defaulted.
 */
data class ParsedLabel(
    val name: String = "",
    val strength: String = "",
    /** "1 tablet", "2 tablets", "1/2 tablet"; blank when missing or ambiguous (OCR noise, ranges). */
    val doseText: String = "",
    val frequency: FrequencyKind? = null,
    /** NONE whenever [frequency] is null. */
    val frequencyEvidence: FrequencyEvidence = FrequencyEvidence.NONE,
    val mealRelation: MealRelation = MealRelation.NONE,
    val timeHint: TimeHint? = null,
    val quantity: Int? = null,
    val fillDate: LocalDate? = null,
    /** The sig gives different amounts at different anchors ("2 in the morning, 1 in the evening"); [doseText] is blank then. */
    val doseVaries: Boolean = false,
)

/**
 * Rule-based sig parser, a port of the iOS `RuleBasedInterpreter` limited to the patterns the M1 engine
 * schedules. Pure Kotlin. Anything outside those patterns yields a null frequency instead of a guess.
 * Out of scope on purpose: special-timing rules, PRN interpretation, refills.
 */
object LabelParser {
    fun parse(ocrText: String, today: LocalDate = LocalDate.now()): ParsedLabel {
        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val instructions = instructions(lines)
        val sig = normalize(instructions.ifEmpty { ocrText })

        val (name, strength) = nameAndStrength(lines)
        val frequency = frequency(sig)
        val timeHint = if (frequency == FrequencyKind.ONCE_DAILY) timeHint(sig) else null
        val doseVaries = frequency != null && doseVaries(sig)
        return ParsedLabel(
            name = name,
            strength = strength,
            doseText = if (doseVaries) "" else doseText(sig),
            doseVaries = doseVaries,
            frequency = frequency,
            frequencyEvidence = frequencyEvidence(sig, frequency, timeHint),
            mealRelation = mealRelation(sig),
            timeHint = timeHint,
            quantity = quantity(ocrText, lines),
            fillDate = fillDate(lines, today),
        )
    }

    // ---- frequency ----------------------------------------------------------------------------

    /** Lower-cased, with dotted abbreviations collapsed (q.i.d. -> qid). */
    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("(?<=[a-z])\\.(?=[a-z])"), "").replace(Regex("\\s+"), " ")

    private fun has(pattern: String, s: String) = Regex(pattern).containsMatchIn(s)

    private val taper = "taper|titrat|\\bthen\\b|followed by|\\bdecrease|\\bincrease|\\buntil\\b|\\bweek\\s*\\d\\b|\\bday\\s*\\d\\b"
    private val asNeeded = "\\bprn\\b|as needed|when needed|if needed|as directed|as instructed"
    private val hourly = "every\\s+\\d{1,2}(?:\\s*(?:-|to|or)\\s*\\d{1,2})?\\s*(?:hours?|hrs?|h)\\b|\\bq\\s?\\d{1,2}(?:\\s?(?:-|to)\\s?\\d{1,2})?\\s?h\\b"
    private val morning = "\\bmornings?\\b|\\bqam\\b"
    private val evening = "\\bnights?\\b|\\bnightly\\b|\\bevenings?\\b|\\bqpm\\b"
    private val bedtime = "\\bbedtime\\b|\\bqhs\\b|\\bhs\\b|hour of sleep"

    /** Null = not determined (the patient picks). Exact-token matching throughout: every pattern is word-bounded. */
    fun frequency(sig: String): FrequencyKind? {
        if (has(taper, sig) || has(asNeeded, sig) || has(hourly, sig)) return null
        longSchedule(sig)?.let { return it.kind }

        // More than one distinct count ("twice daily ... three times daily") is ambiguous.
        val counts = buildSet {
            if (has("\\b(?:four|4)\\s*(?:times|x)\\b|\\bqid\\b", sig)) add(FrequencyKind.FOUR_TIMES_DAILY)
            if (has("\\b(?:three|3)\\s*(?:times|x)\\b|\\btid\\b", sig)) add(FrequencyKind.THREE_TIMES_DAILY)
            if (has("\\btwice\\b|\\b(?:two|2)\\s*(?:times|x)\\b|\\bbid\\b", sig)) add(FrequencyKind.TWICE_DAILY)
        }
        val anchors = enumeratedAnchors(sig)
        // An enumerated anchor count that disagrees with a stated count is a conflict: flagged (null), never auto-picked.
        if (counts.size == 1) return counts.single().takeIf { anchors < 2 || anchorFrequency(anchors) == it }
        if (counts.size > 1) return null
        // Any other explicit count ("5 times daily") must not fall through to the daily rules below.
        if (has("\\b(?:[05-9]|\\d{2,}|five|six|seven|eight|nine|ten)\\s*(?:times|x)\\b", sig)) return null

        // Two or more enumerated anchors ARE the count ("once in the morning and once in the evening" = twice a day).
        if (anchors >= 2) return anchorFrequency(anchors)
        // Morning and evening joined by "or" say nothing about how many; don't guess.
        if (has(morning, sig) && has(evening, sig)) return null
        if (has("\\bonce\\b|\\bone time\\b|\\b1\\s*(?:time|x)\\b|\\bdaily\\b|every day|each day|\\bqd\\b|\\bqam\\b|\\bqpm\\b", sig) ||
            has("every\\s+(?:morning|evening|night)\\b|$bedtime|$evening", sig)
        ) {
            return FrequencyKind.ONCE_DAILY
        }
        return null
    }

    // ---- enumerated administration anchors ----------------------------------------------------

    /**
     * Anchor vocabulary, one regex per time-of-day slot; synonyms share a slot so "breakfast" and "in the morning" are
     * one anchor, not two. Meal RELATIONS ("with food", "with meals") are deliberately not in the vocabulary.
     */
    private val anchorSlots = listOf(
        "\\bmornings?\\b|\\bqam\\b|\\bbreakfast\\b",
        "\\bnoon\\b|\\bmidday\\b|\\blunch\\b",
        "\\bevenings?\\b|\\bnights?\\b|\\bnightly\\b|\\bqpm\\b|\\bdinner\\b|\\bsupper\\b",
        bedtime,
    )
    private val anyAnchor = anchorSlots.joinToString("|") { "(?:$it)" }

    /**
     * Distinct administration anchors the sig enumerates; 0 when the wording does not enumerate (an "or" between
     * anchors, or an "every other morning" style interval, which keeps its existing handling).
     */
    internal fun enumeratedAnchors(sig: String): Int {
        if (has("every\\s+(?:other|second|\\d+|two|three)\\s+(?:morning|evening|night)", sig)) return 0
        if (has("(?:$anyAnchor)\\s+or\\s+(?:(?:in|at|with|every|each|the|before|after)\\s+)*(?:$anyAnchor)", sig)) return 0
        return anchorSlots.count { has(it, sig) }
    }

    private fun anchorFrequency(count: Int): FrequencyKind? = when (count) {
        2 -> FrequencyKind.TWICE_DAILY
        3 -> FrequencyKind.THREE_TIMES_DAILY
        4 -> FrequencyKind.FOUR_TIMES_DAILY
        else -> null
    }

    private const val DOSE_AMOUNT = "\\d+\\s+\\d/\\d|\\d/\\d|[1-9]\\d?|one|two|three|four|half"
    private val amountBeforeAnchor = Regex("\\b($DOSE_AMOUNT)\\b(?=\\s*(?:\\(s\\))?\\s*(?:tablets?|tabs?|capsules?|caps?|softgels?|pills?)\\b|\\s+(?:in|at|with|every|each|before|after|the)\\b|\\s*$)")

    /** Enumerated anchors that carry different amounts ("2 tablets in the morning and 1 in the evening"). */
    internal fun doseVaries(sig: String): Boolean {
        if (enumeratedAnchors(sig) < 2) return false
        var from = 0
        val amounts = Regex(anyAnchor).findAll(sig).mapNotNull { m ->
            val segment = sig.substring(from, m.range.first)
            from = m.range.last + 1
            amountBeforeAnchor.findAll(segment).lastOrNull()?.groupValues?.get(1)?.let { words[it] ?: it }
        }.toList()
        return amounts.distinct().size > 1
    }

    /** Classifies the evidence behind a non-null [frequency]; a null frequency is always NONE. */
    fun frequencyEvidence(sig: String, frequency: FrequencyKind?, timeHint: TimeHint?): FrequencyEvidence {
        if (frequency == null) return FrequencyEvidence.NONE
        if (frequency != FrequencyKind.ONCE_DAILY) return FrequencyEvidence.EXPLICIT_COUNT
        // "once daily", "1 time a day", QD: the count itself was said.
        if (has("\\bonce\\b|\\bone time\\b|\\b1\\s*(?:time|x)\\b|\\bqd\\b", sig)) return FrequencyEvidence.EXPLICIT_COUNT
        return if (timeHint != null) FrequencyEvidence.ANCHORED_DAILY else FrequencyEvidence.BARE_DAILY
    }

    private enum class Schedule(val kind: FrequencyKind?) { ONCE_WEEKLY(FrequencyKind.ONCE_WEEKLY), EVERY_OTHER_DAY(FrequencyKind.EVERY_OTHER_DAY), UNSUPPORTED(null) }

    /** Null when the sig mentions no schedule longer than a day. UNSUPPORTED (kind null) when it does but not a supported one. */
    private fun longSchedule(sig: String): Schedule? {
        val mentioned = "\\bweekly\\b|\\bmonthly\\b|(?:once|one time|1\\s*time|each|every|per|a)\\s+(?:a\\s+)?(?:week|month)\\b|(?:times|x)\\s*(?:a\\s+|per\\s+|each\\s+|/\\s*)?week|\\b[bt]iw\\b|\\bqw(?:ee)?k\\b|every\\s+(?:other|second)\\s+(?:day|week)|\\bqod\\b|alternate days|every\\s+(?:\\d+|two|three|four)\\s+(?:days|weeks)"
        if (!has(mentioned, sig)) return null
        val outOfScope = "\\bmonth|twice\\s+(?:a\\s+|per\\s+|each\\s+)?week|\\b(?:two|2)\\s*(?:times|x)\\s*(?:a\\s+|per\\s+|each\\s+|/\\s*)?week|\\bbiw\\b|bi-?weekly|semi-?weekly|every\\s+(?:other|second)\\s+week|every\\s+(?:\\d+|two|three|four)\\s+weeks|\\b(?:three|3)\\s*(?:times|x)\\s*(?:a\\s+|per\\s+|each\\s+|/\\s*)?week|\\btiw\\b"
        if (has(outOfScope, sig)) return Schedule.UNSUPPORTED
        Regex("every\\s+(\\d+)\\s+days").find(sig)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it != 2) return Schedule.UNSUPPORTED }

        val found = buildList {
            if (has("(?:once|one time|1\\s*(?:time|x))\\s+(?:a\\s+|per\\s+|each\\s+|every\\s+)?week|every\\s+week\\b|\\bqw(?:ee)?k\\b|\\bweekly\\b", sig) &&
                !has("(?:times|x)\\s+weekly", sig)
            ) {
                add(Schedule.ONCE_WEEKLY)
            }
            if (has("every\\s+(?:other|second|2|two)\\s+days?|\\bqod\\b|alternate days", sig)) add(Schedule.EVERY_OTHER_DAY)
        }
        // "4 times a week" and the like mention a week but match no supported pattern.
        return found.singleOrNull() ?: Schedule.UNSUPPORTED
    }

    private fun timeHint(sig: String): TimeHint? = when {
        has(bedtime, sig) -> TimeHint.BEDTIME
        has(evening, sig) && !has(morning, sig) -> TimeHint.EVENING
        has(morning, sig) && !has(evening, sig) -> TimeHint.MORNING
        else -> null
    }

    // ---- meal relation ------------------------------------------------------------------------

    private const val MEAL = "(?:a\\s+)?(?:meals?|eating|food|breakfast|lunch|dinner|supper)\\b"

    fun mealRelation(sig: String): MealRelation {
        if (has("with or without|without\\s+(?:a\\s+)?$MEAL", sig)) return MealRelation.NONE
        val found = buildSet {
            if (has("\\bbefore\\s+$MEAL|empty stomach|(?:30|45|60|an?)\\s*(?:minutes?|mins?|hour)\\s+before\\s+(?:a\\s+)?(?:meals?|eating|food|breakfast|lunch|dinner|supper)", sig)) add(MealRelation.BEFORE_MEAL)
            if (has("\\bafter\\s+$MEAL", sig)) add(MealRelation.AFTER_MEAL)
            if (has("\\bwith\\s+(?:a\\s+)?(?:meals?|food|breakfast|lunch|dinner|supper|milk)\\b", sig)) add(MealRelation.WITH_FOOD)
        }
        // Conflicting wording ("before breakfast and after dinner") is left for the patient.
        return found.singleOrNull() ?: MealRelation.NONE
    }

    // ---- dose amount --------------------------------------------------------------------------

    private const val UNIT = "(tablets?|tabs?|capsules?|caps?|softgels?|pills?)(?:\\(s\\))?"
    private val words = mapOf("one" to "1", "two" to "2", "three" to "3", "four" to "4", "half" to "1/2")
    private val amountToken = Regex("[1-9]\\d?|[1-9]\\d?\\s+\\d/\\d|\\d/\\d|one|two|three|four|half")

    /**
     * "1 tablet", "2 tablets", "1/2 tablet" from "Take N unit". Strict on purpose: anything that is not a clean
     * number (OCR noise like "l" or "1O", a range like "1-2", a zero) yields blank and the patient types it.
     * Differing amounts in one sig ("1 in the morning, 2 at night") also yield blank.
     */
    fun doseText(sig: String): String {
        val matches = Regex("\\b(?:take|chew|swallow|dissolve)\\s+(?:by mouth\\s+|orally\\s+)?(.{1,14}?)\\s*\\b$UNIT").findAll(sig).toList()
        val amounts = matches.map { m ->
            val raw = m.groupValues[1].replace(Regex("\\s*\\(\\w+\\)"), "").trim()
            if (!amountToken.matches(raw)) return ""
            val number = words[raw] ?: raw
            if (number.matches(Regex("0+(?:/\\d)?")) ) return ""
            val unit = when {
                m.groupValues[2].startsWith("tab") -> "tablet"
                m.groupValues[2].startsWith("cap") -> "capsule"
                m.groupValues[2].startsWith("soft") -> "softgel"
                else -> "pill"
            }
            val plural = number != "1" && !number.matches(Regex("\\d/\\d"))
            "$number $unit${if (plural) "s" else ""}"
        }.distinct()
        return amounts.singleOrNull().orEmpty()
    }

    // ---- name, strength, instructions ---------------------------------------------------------

    private const val SKIP = "^(take|use|apply|inhale|inject|chew|rx|qty|quantity|refills?|date|dr\\b|discard|pharmacy|patient|filled|phone|tel|store|dob)\\b"
    private val skip = Regex(SKIP, RegexOption.IGNORE_CASE)
    private val sigStart = Regex("^(take|use|apply|inhale|inject|chew|swallow|place|insert|instill)\\b", RegexOption.IGNORE_CASE)
    private val sigStop = Regex("\\b(qty|quantity|refills?|rx|date|discard|pharmacy)\\b", RegexOption.IGNORE_CASE)
    // A strength number may carry OCR confusables (O/o, I/l); those are detected and left blank, never repaired.
    private val strengthToken = Regex("\\b([0-9OoIl][0-9OoIl.]*)\\s?(mcg|mg|ml|g|iu|units?)\\b", RegexOption.IGNORE_CASE)
    private val cleanNumber = Regex("\\d+(?:\\.\\d+)?")
    // Multi-component strength ("28-0.8MG", "10/25 MG", "10 - 25 mg"): clean numbers joined by - or /, one shared unit.
    private val multiStrength = Regex("(?<![\\w.])(\\d+(?:\\.\\d+)?(?:\\s?[-/]\\s?\\d+(?:\\.\\d+)?)+)\\s?(mcg|mg|ml|g|iu|units?)\\b", RegexOption.IGNORE_CASE)
    // A single token glued to a number by - or / is the tail of a multi-component strength that did not parse cleanly.
    private val joinedToNumber = Regex("[0-9OoIl.]\\s?[-/]\\s?$")

    /**
     * Strength: the first strength line, unchanged; a multi-component strength keeps every component and the label's own
     * separators ("28-0.8 mg"). Name: the label's name zone ([NameZoneExtractor]), never the directions.
     */
    private fun nameAndStrength(lines: List<String>): Pair<String, String> {
        var strength = ""
        for (line in lines.filter { !skip.containsMatchIn(it) }) {
            val m = strengthToken.find(line) ?: continue
            val multi = multiStrength.find(line)?.takeIf { it.range.last == m.range.last }
            strength = when {
                multi != null -> "${multi.groupValues[1].replace(Regex("\\s+"), "")} ${multi.groupValues[2].lowercase()}"
                // Never report the last component alone ("28-O.8MG" must not read as 0.8 mg).
                joinedToNumber.containsMatchIn(line.substring(0, m.range.first)) -> ""
                cleanNumber.matches(m.groupValues[1]) -> "${m.groupValues[1]} ${m.groupValues[2].lowercase()}"
                else -> ""
            }
            break
        }
        val name = NameZoneExtractor.bestName(lines.joinToString("\n"), strength.ifEmpty { null })?.let(::titleCase).orEmpty()
        return name to strength
    }

    private fun titleCase(s: String) = s.lowercase().split(" ").filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    private fun instructions(lines: List<String>): String {
        val i = lines.indexOfFirst { sigStart.containsMatchIn(it) }
        if (i < 0) return ""
        val out = mutableListOf(lines[i])
        for (line in lines.drop(i + 1).take(2)) {
            if (sigStop.containsMatchIn(line)) break
            out += line
        }
        return out.joinToString(" ")
    }

    /** The OCR lines each field group was read from, for the confirm screen's evidence view. */
    data class SupportingLines(val nameStrength: List<String>, val directions: List<String>, val quantity: List<String>) {
        companion object { val EMPTY = SupportingLines(emptyList(), emptyList(), emptyList()) }
    }

    fun supportingLines(ocrText: String): SupportingLines {
        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val nameStrength = lines.filter { !skip.containsMatchIn(it) && strengthToken.containsMatchIn(it) }
        val directions = lines.indexOfFirst { sigStart.containsMatchIn(it) }.let { i ->
            if (i < 0) emptyList() else listOf(lines[i]) + lines.drop(i + 1).take(2).takeWhile { !sigStop.containsMatchIn(it) }
        }
        val explicit = lines.filter { Regex("\\b(?:qty|quantity|disp(?:ense[ds]?)?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val quantity = explicit.ifEmpty { listOfNotNull(hashQuantity(lines)?.let { lines[it.second] }) }
        return SupportingLines(nameStrength, directions, quantity)
    }

    // ---- quantity and fill date ---------------------------------------------------------------

    /**
     * Quantity comes only from an anchor: "Qty 30", "QTY: 30", "Quantity: 30", "Disp: 30" followed by a whole standalone
     * integer, or the pharmacy "#100" convention ([hashQuantity]). A date-shaped token is never a count: digits followed by
     * '/' or '-' ("Disp:04/21/26", "Disp:09/030") are the first fragment of a date and are skipped. Phone, ZIP and Rx numbers
     * never qualify. No anchor yielding a value reads as null ("not read"), never a bare number. A digit run glued to a
     * letter ("3O") is OCR noise and reads as nothing. A future date is likewise never a fill date ([fillDate]).
     */
    private fun quantity(text: String, lines: List<String>): Int? =
        explicitQuantity.findAll(text.replace('\n', ' ')).firstNotNullOfOrNull { it.groupValues[1].toIntOrNull()?.takeIf { n -> n > 0 } }
            ?: hashQuantity(lines)?.first

    // The (?![/-]) lookahead rejects the first fragment of a date-shaped token ("Disp:04/21/26", "Disp:09/030", "04-21-26").
    private val explicitQuantity = Regex("\\b(?:qty|quantity|disp(?:ense[ds]?)?)\\b\\s*[:#.]?\\s*(\\d{1,4})\\b(?![/-])", RegexOption.IGNORE_CASE)

    /**
     * Days-supply lattice for the ambiguous "#" shorthand: any count up to 30, 100, or a multiple of 30 up to 360.
     * An off-lattice count in 31..1000 is still read but asks for a closer look. An explicit "Qty 47" is the pharmacy
     * stating the count and is never flagged: [value] counts as explicit when one of its supporting [lines] says it that way.
     */
    fun quantityNeedsLook(value: Int, lines: List<String>): Boolean {
        if (value <= 30 || value == 100 || (value <= 360 && value % 30 == 0)) return false
        return lines.none { l -> explicitQuantity.findAll(l).any { it.groupValues[1].toIntOrNull() == value } }
    }

    // "#100" / "# 100": a bare # then an integer, not glued to a word or a hyphen/slash chain before it, and not followed
    // by a word or a dash/dot/slash group ("#10-3296", "#100-AB": store numbers, phone, code).
    private val hashToken = Regex("(?<![\\w#\\-/])#\\s?(\\d{1,4})(?!\\w|[-./]\\w)")
    // "Rx#1234567", "Rx: # 1234567 - 26": the prescription number, never a quantity (including the "- xx" suffix forms).
    private val rxNumber = Regex("\\brx\\s*[:.]?\\s*#?\\s*\\d{1,10}(?:\\s*-\\s*\\d{1,3})?", RegexOption.IGNORE_CASE)
    private val rxGoverned = Regex("\\brx\\s*[:.]?\\s*$", RegexOption.IGNORE_CASE)
    private val dispLine = Regex("\\bdisp(?:ense[ds]?)?\\b", RegexOption.IGNORE_CASE)
    private val addressLine = Regex(
        "\\b(?:st|street|ave|avenue|rd|road|blvd|boulevard|dr|drive|ln|lane|way|court|hwy|suite|ste|apt|unit|po box|box)\\b|\\b\\d{5}(?:-\\d{4})?\\b",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_HASH_QUANTITY = 1000

    /**
     * The "#100" quantity convention: a #<int> (1..1000) counts only on the drug-name line (a line holding a strength),
     * the line directly above or below it, a "Disp" line, or the line directly above or below a Disp line. Furniture lines (phone, date, Rx/Qty, pharmacy) and address
     * lines never qualify; neither does a hyphenated pair ("#10-3296"), a # inside a longer chain, or an Rx-governed #
     * (the prescription number). Two different qualifying values are ambiguous and read as nothing. Returns (value, line index).
     */
    internal fun hashQuantity(lines: List<String>): Pair<Int, Int>? {
        val nameLines = lines.indices.filter { !skip.containsMatchIn(lines[it]) && !NameZoneExtractor.isFurniture(lines[it]) && strengthToken.containsMatchIn(lines[it]) }
        val dispLines = lines.indices.filter { dispLine.containsMatchIn(lines[it]) }
        val near = (nameLines + dispLines).flatMap { listOf(it - 1, it, it + 1) }.toSet()
        val found = lines.indices.filter { i -> i in near }
            .filter { i -> !NameZoneExtractor.isFurniture(lines[i]) && !addressLine.containsMatchIn(lines[i]) }
            .flatMap { i ->
                val rx = rxNumber.findAll(lines[i]).map { it.range }.toList()
                hashToken.findAll(lines[i])
                    .filter { m -> rx.none { m.range.first in it } && !rxGoverned.containsMatchIn(lines[i].substring(0, m.range.first)) }
                    .mapNotNull { m -> m.groupValues[1].toInt().takeIf { it in 1..MAX_HASH_QUANTITY }?.let { it to i } }
            }
        return found.takeIf { f -> f.map { it.first }.distinct().size == 1 }?.first()
    }

    private val notFillDate = Regex("dob|birth|discard|expir|\\bexp\\b|use by|written|refill by", RegexOption.IGNORE_CASE)
    private val monthNames = Month.entries.associateBy { it.name.take(3).lowercase() }
    private const val MONTH = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?"

    /** The first candidate date not after [today]: a future date (e.g. a discard-after date) is never a fill date. */
    private fun fillDate(lines: List<String>, today: LocalDate): LocalDate? {
        val flat = lines.filter { !notFillDate.containsMatchIn(it) }.joinToString("  ")
        val labelled = Regex("\\b(?:date\\s+filled|filled(?:\\s+on)?|fill\\s+date|dispensed\\s+on|date)\\s*[:\\-]?\\s*", RegexOption.IGNORE_CASE)
        for (m in labelled.findAll(flat)) {
            dates(flat.substring(m.range.last + 1).take(24), anchored = true).firstOrNull { !it.isAfter(today) }?.let { return it }
        }
        return dates(flat, anchored = false).firstOrNull { !it.isAfter(today) }
    }

    /** US month-first numeric dates, ISO dates, and "Sep 15, 2026" / "15 Sep 2026": every valid match. Invalid dates read as nothing. */
    private fun dates(s: String, anchored: Boolean): List<LocalDate> {
        val a = if (anchored) "^" else "\\b"
        val iso = Regex("$a(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b").findAll(s).mapNotNull { ymd(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        val us = Regex("$a(\\d{1,2})/(\\d{1,2})/(\\d{4}|\\d{2})\\b").findAll(s).mapNotNull { ymd(it.groupValues[3], it.groupValues[1], it.groupValues[2]) }
        val monthFirst = Regex("$a$MONTH\\s+(\\d{1,2}),?\\s+(\\d{4})\\b", RegexOption.IGNORE_CASE).findAll(s).mapNotNull {
            ymd(it.groupValues[3], monthNames[it.groupValues[1].lowercase()]?.value?.toString() ?: return@mapNotNull null, it.groupValues[2])
        }
        val dayFirst = Regex("$a(\\d{1,2})[\\s-]+$MONTH[\\s,-]+(\\d{4})\\b", RegexOption.IGNORE_CASE).findAll(s).mapNotNull {
            ymd(it.groupValues[3], monthNames[it.groupValues[2].lowercase()]?.value?.toString() ?: return@mapNotNull null, it.groupValues[1])
        }
        return (iso + us + monthFirst + dayFirst).toList()
    }

    private fun ymd(year: String, month: String, day: String): LocalDate? {
        val y = year.toInt().let { if (year.length == 2) 2000 + it else it }
        return runCatching { LocalDate.of(y, month.toInt(), day.toInt()) }.getOrNull()
    }
}
