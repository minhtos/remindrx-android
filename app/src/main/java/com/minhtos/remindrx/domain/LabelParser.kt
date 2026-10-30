package com.minhtos.remindrx.domain

import java.time.LocalDate
import java.time.Month

/** Time-of-day wording on the label. Only used to pre-pick a once-daily dose time; the patient confirms it. */
enum class TimeHint { MORNING, EVENING, BEDTIME }

/**
 * How much of the frequency the label text actually said. Additive evidence for the scan merger; it never changes
 * which [FrequencyKind] the parser returns.
 * - [EXPLICIT_COUNT]: a count or schedule ("twice daily", "2 times daily", "once daily", TID/QID, weekly...).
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
)

/**
 * Rule-based sig parser, a port of the iOS `RuleBasedInterpreter` limited to the patterns the M1 engine
 * schedules. Pure Kotlin. Anything outside those patterns yields a null frequency instead of a guess.
 * Out of scope on purpose: special-timing rules, PRN interpretation, refills.
 */
object LabelParser {
    fun parse(ocrText: String): ParsedLabel {
        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val instructions = instructions(lines)
        val sig = normalize(instructions.ifEmpty { ocrText })

        val (name, strength) = nameAndStrength(lines)
        val frequency = frequency(sig)
        val timeHint = if (frequency == FrequencyKind.ONCE_DAILY) timeHint(sig) else null
        return ParsedLabel(
            name = name,
            strength = strength,
            doseText = doseText(sig),
            frequency = frequency,
            frequencyEvidence = frequencyEvidence(sig, frequency, timeHint),
            mealRelation = mealRelation(sig),
            timeHint = timeHint,
            quantity = quantity(ocrText),
            fillDate = fillDate(lines),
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
        if (counts.size == 1) return counts.single()
        if (counts.size > 1) return null
        // Any other explicit count ("5 times daily") must not fall through to the daily rules below.
        if (has("\\b(?:[05-9]|\\d{2,}|five|six|seven|eight|nine|ten)\\s*(?:times|x)\\b", sig)) return null

        // "Every morning and evening" is twice a day in other words; without a count, don't guess.
        if (has(morning, sig) && has(evening, sig)) return null
        if (has("\\bonce\\b|\\bone time\\b|\\b1\\s*(?:time|x)\\b|\\bdaily\\b|every day|each day|\\bqd\\b|\\bqam\\b|\\bqpm\\b", sig) ||
            has("every\\s+(?:morning|evening|night)\\b|$bedtime|$evening", sig)
        ) {
            return FrequencyKind.ONCE_DAILY
        }
        return null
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

    private fun nameAndStrength(lines: List<String>): Pair<String, String> {
        val candidates = lines.withIndex().filter { !skip.containsMatchIn(it.value) }
        for ((index, line) in candidates) {
            val m = strengthToken.find(line) ?: continue
            val before = line.substring(0, m.range.first).trim()
            val strength = if (cleanNumber.matches(m.groupValues[1])) "${m.groupValues[1]} ${m.groupValues[2].lowercase()}" else ""
            val name = nameWords(before)
                // Strength on its own line ("500 MG TABLET"): the line above is the drug name.
                ?: lines.getOrNull(index - 1)?.takeIf { !skip.containsMatchIn(it) && !sigStop.containsMatchIn(it) }?.let { nameWords(it) }
            return (name ?: "") to strength
        }
        return "" to ""
    }

    private fun nameWords(s: String): String? {
        if (!Regex("^[A-Za-z][A-Za-z\\-' ]*[A-Za-z]$").matches(s)) return null
        return s.lowercase().split(" ").filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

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
        val quantity = lines.filter { Regex("\\b(?:qty|quantity|dispensed?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        return SupportingLines(nameStrength, directions, quantity)
    }

    // ---- quantity and fill date ---------------------------------------------------------------

    /** "Qty 30", "QTY: 30", "Quantity: 30". A digit run glued to a letter ("3O") is OCR noise and reads as nothing. */
    private fun quantity(text: String): Int? =
        Regex("\\b(?:qty|quantity|dispensed?)\\b\\s*[:#.]?\\s*(\\d{1,4})\\b", RegexOption.IGNORE_CASE)
            .find(text.replace('\n', ' '))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    private val notFillDate = Regex("dob|birth|discard|expir|\\bexp\\b|use by|written|refill by", RegexOption.IGNORE_CASE)
    private val monthNames = Month.entries.associateBy { it.name.take(3).lowercase() }
    private const val MONTH = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?"

    private fun fillDate(lines: List<String>): LocalDate? {
        val flat = lines.filter { !notFillDate.containsMatchIn(it) }.joinToString("  ")
        val labelled = Regex("\\b(?:date\\s+filled|filled(?:\\s+on)?|fill\\s+date|dispensed\\s+on|date)\\s*[:\\-]?\\s*", RegexOption.IGNORE_CASE)
        for (m in labelled.findAll(flat)) date(flat.substring(m.range.last + 1).take(24), anchored = true)?.let { return it }
        return date(flat, anchored = false)
    }

    /** US month-first numeric dates, ISO dates, and "Sep 15, 2026" / "15 Sep 2026". Invalid dates read as nothing. */
    private fun date(s: String, anchored: Boolean): LocalDate? {
        val a = if (anchored) "^" else "\\b"
        Regex("$a(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b").find(s)?.let { return ymd(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        Regex("$a(\\d{1,2})/(\\d{1,2})/(\\d{4}|\\d{2})\\b").find(s)?.let { return ymd(it.groupValues[3], it.groupValues[1], it.groupValues[2]) }
        Regex("$a$MONTH\\s+(\\d{1,2}),?\\s+(\\d{4})\\b", RegexOption.IGNORE_CASE).find(s)?.let {
            return ymd(it.groupValues[3], monthNames[it.groupValues[1].lowercase()]?.value?.toString() ?: return null, it.groupValues[2])
        }
        Regex("$a(\\d{1,2})[\\s-]+$MONTH[\\s,-]+(\\d{4})\\b", RegexOption.IGNORE_CASE).find(s)?.let {
            return ymd(it.groupValues[3], monthNames[it.groupValues[2].lowercase()]?.value?.toString() ?: return null, it.groupValues[1])
        }
        return null
    }

    private fun ymd(year: String, month: String, day: String): LocalDate? {
        val y = year.toInt().let { if (year.length == 2) 2000 + it else it }
        return runCatching { LocalDate.of(y, month.toInt(), day.toInt()) }.getOrNull()
    }
}
