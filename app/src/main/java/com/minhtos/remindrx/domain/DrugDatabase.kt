package com.minhtos.remindrx.domain

/** One active-ingredient strength ("28 mg"). A product's strength is a set of these. */
data class StrengthComponent(val value: Double, val unit: String) {
    fun matches(o: StrengthComponent) = unit == o.unit && Math.abs(value - o.value) < 1e-6
}

/**
 * One product from the bundled drug list (derived from the FDA NDC Directory; not RxNorm).
 * [name] is the nonproprietary name as printed there, [ndcs] are product NDCs as labeler+product digits.
 */
data class DrugEntry(
    val name: String,
    val brands: List<String>,
    val strength: Double,
    val unit: String,
    val form: String,
    val ndcs: List<String>,
    /**
     * Every active-ingredient strength; a single-strength product has one, equal to [strength] + [unit]. Empty only for a
     * curated class entry whose formulations vary (Multivitamin): it is strength-unconstrained for the matcher.
     */
    val components: List<StrengthComponent> = listOf(StrengthComponent(strength, unit)),
) {
    /** "Doxycycline Monohydrate": the printed name in title case, for display. */
    val displayName: String
        get() = name.trim().lowercase().split(Regex("\\s+")).joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    /** "100 mg"; a multi-component strength reads "28-0.8 mg" (or "10 mg-5 mcg" when the units differ). */
    val strengthText: String
        get() = when {
            components.isEmpty() -> ""
            components.size == 1 -> "${formatNumber(strength)} $unit"
            components.map { it.unit }.distinct().size == 1 -> "${components.joinToString("-") { formatNumber(it.value) }} ${components[0].unit}"
            else -> components.joinToString("-") { "${formatNumber(it.value)} ${it.unit}" }
        }

    /** Name plus strength for display; just the name for a curated class entry with no strength components. */
    val label: String get() = "$displayName $strengthText".trim()

    /** Order-free identity of the strength; a single strength is "100.0mg", as before components existed. */
    val strengthKey: String get() = components.sortedWith(compareBy({ it.unit }, { it.value })).joinToString("+") { "${it.value}${it.unit}" }

    /** Coarse form class used for form agreement: capsule, tablet, or liquid (solutions, suspensions, powders...). */
    val formClass: String get() = formClassOf(form)

    companion object {
        fun formatNumber(v: Double) = if (v == Math.floor(v) && v < 1e9) v.toLong().toString() else v.toString()

        fun formClassOf(form: String): String = when {
            form.contains("capsule", ignoreCase = true) -> "capsule"
            form.contains("tablet", ignoreCase = true) -> "tablet"
            else -> "liquid"
        }
    }
}

/** The loaded drug list plus an NDC index. Built from the asset JSON by [parse]; pure Kotlin, no Android types. */
class DrugDatabase(val entries: List<DrugEntry>) {
    /** Product NDC digits -> entry indices. */
    val byNdc: Map<String, List<Int>> by lazy {
        val m = HashMap<String, MutableList<Int>>()
        entries.forEachIndexed { i, e -> e.ndcs.forEach { m.getOrPut(it) { mutableListOf() }.add(i) } }
        m
    }

    companion object {
        /** Parses `drugs.json`: an array of `{"n":..,"b":[..],"s":num,"u":..,"f":..,"c":[..]}` objects; a multi-component product adds `"k":[[value,unit],..]`. */
        fun parse(json: String): DrugDatabase {
            val root = MiniJson(json).value()
            @Suppress("UNCHECKED_CAST")
            val list = root as List<Map<String, Any?>>
            return DrugDatabase(
                list.map { o ->
                    @Suppress("UNCHECKED_CAST")
                    DrugEntry(
                        name = o["n"] as String,
                        brands = o["b"] as List<String>,
                        strength = (o["s"] as Number).toDouble(),
                        unit = o["u"] as String,
                        form = o["f"] as String,
                        ndcs = o["c"] as List<String>,
                        components = (o["k"] as List<List<Any?>>?)
                            ?.map { StrengthComponent((it[0] as Number).toDouble(), it[1] as String) }
                            ?: listOf(StrengthComponent((o["s"] as Number).toDouble(), o["u"] as String)),
                    )
                },
            )
        }
    }
}

/** Just enough JSON (objects, arrays, strings, numbers, literals) for the bundled asset, so no library is needed. */
private class MiniJson(private val s: String) {
    private var i = 0

    fun value(): Any? {
        ws()
        return when (val c = s[i]) {
            '[' -> { i++; array() }
            '{' -> { i++; obj() }
            '"' -> string()
            't' -> { i += 4; true }
            'f' -> { i += 5; false }
            'n' -> { i += 4; null }
            else -> { check(c == '-' || c.isDigit()) { "bad JSON at $i" }; number() }
        }
    }

    private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun array(): List<Any?> {
        val out = ArrayList<Any?>()
        ws()
        if (s[i] == ']') { i++; return out }
        while (true) {
            out += value()
            ws()
            if (s[i++] == ']') return out
        }
    }

    private fun obj(): Map<String, Any?> {
        val out = HashMap<String, Any?>()
        ws()
        if (s[i] == '}') { i++; return out }
        while (true) {
            ws()
            val k = string()
            ws()
            check(s[i++] == ':') { "expected ':' at $i" }
            out[k] = value()
            ws()
            if (s[i++] == '}') return out
        }
    }

    private fun string(): String {
        check(s[i++] == '"')
        val sb = StringBuilder()
        while (true) {
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> when (val e = s[i++]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    else -> sb.append(e)
                }
                else -> sb.append(c)
            }
        }
    }

    private fun number(): Number {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i).toDouble()
    }
}
