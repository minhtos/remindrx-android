package com.minhtos.remindrx.domain

enum class MatchConfidence { CONFIDENT, NONE }

enum class MatchSource { NDC_ANCHOR, VOTE }

/**
 * Outcome of [DrugMatcher.match]. [entry] is set only when [confidence] is CONFIDENT and is always an entry of the
 * bundled list: the matcher never invents a name. [leader] is the best-scoring candidate even when not confident.
 * [formAmbiguous]: the winning drug exists in several form classes (capsule and tablet) and nothing said which.
 */
data class DrugMatch(
    val confidence: MatchConfidence,
    val entry: DrugEntry? = null,
    val source: MatchSource? = null,
    val voteShare: Double = 0.0,
    val margin: Double = 0.0,
    /** The winner's aggregate fragment score (0..1): how well the whole cloud explains it. */
    val score: Double = 0.0,
    val runnerUp: DrugEntry? = null,
    val leader: DrugEntry? = null,
    val formAmbiguous: Boolean = false,
) {
    companion object { val NONE = DrugMatch(MatchConfidence.NONE) }
}

/**
 * Closed-vocabulary drug identification. Every OCR fragment that looks like a drug name votes for its best
 * (name, strength) identity in the bundled list; a winner needs a clear weight share and a clear score margin.
 * Pure Kotlin. Salt words (monohydrate, hyclate...) count as full tokens, so "MONO" cannot crown a hyclate entry.
 */
class DrugMatcher(private val db: DrugDatabase) {
    /**
     * One OCR frame or the panorama read: its fragments share [weight] equally. [strengths] holds the strength each
     * fragment printed with (key = trimmed lower-case fragment); a fragment's own strength beats the label-wide one.
     */
    class Source(val fragments: List<String>, val weight: Double = 1.0, val strengths: Map<String, String> = emptyMap())

    private class Prepared(val dbIndex: Int, val entry: DrugEntry, val tokens: List<String>, val brands: List<List<String>>, val identity: String)

    private val prepared: List<Prepared> = db.entries.withIndex().mapNotNull { (i, e) ->
        val t = tokens(e.name)
        if (t.isEmpty()) null else Prepared(i, e, t, e.brands.map(::tokens).filter { it.isNotEmpty() }, t.joinToString(" ") + "|" + e.strengthKey)
    }

    /**
     * Token distinctiveness: the share of distinct drug names in the asset that carry the token. A token that names few
     * drugs (PRENATAL, DOXYCYCLINE) weighs more in a name score than one most names carry (VITAMINS, HYDROCHLORIDE).
     * Computed once at load from the shipped list; a token the list has never seen weighs the maximum.
     */
    private val tokenWeight: Map<String, Double> = run {
        val names = db.entries.map { tokens(it.name) }.filter { it.isNotEmpty() }.distinctBy { it.joinToString(" ") }
        val df = HashMap<String, Int>()
        names.forEach { n -> n.toSet().forEach { df[it] = (df[it] ?: 0) + 1 } }
        val top = Math.log(names.size + 1.0)
        df.mapValues { (_, d) -> MIN_TOKEN_WEIGHT + (1 - MIN_TOKEN_WEIGHT) * Math.log((names.size + 1.0) / (d + 1.0)) / top }
    }

    private fun weight(token: String) = tokenWeight[token] ?: 1.0
    private val preparedIndex: Map<Int, Int> = HashMap<Int, Int>().also { m -> prepared.forEachIndexed { i, p -> m[p.dbIndex] = i } }

    /**
     * @param sources frame reads (weight 1) and the panorama read (weight [PANORAMA_WEIGHT]).
     * @param strength the parsed strength ("100 mg") when known; restricts candidates to entries with that value+unit.
     * @param formHint "capsule" / "tablet" / any form word when known (parsed form or dose unit); favours that form class.
     * @param ndcTexts raw OCR texts searched for a product NDC present in the list.
     */
    fun match(sources: List<Source>, strength: String? = null, formHint: String? = null, ndcTexts: List<String> = emptyList()): DrugMatch {
        val wanted = strength?.let(::parseComponents)
        val hint = formHint?.takeIf { it.isNotBlank() }?.let { DrugEntry.formClassOf(it) }
        val ndcIdx = ndcHits(ndcTexts)
        var pool: List<Int> = prepared.indices.toList()
        if (ndcIdx.isNotEmpty()) {
            val identities = ndcIdx.map { prepared[it].identity }.distinct()
            if (identities.size == 1) {
                val best = pickEntry(ndcIdx, hint)
                return DrugMatch(
                    MatchConfidence.CONFIDENT, best.entry, MatchSource.NDC_ANCHOR, voteShare = 1.0, margin = 1.0, score = 1.0,
                    leader = best.entry, formAmbiguous = best.ambiguous,
                )
            }
            pool = ndcIdx
        }
        return vote(sources, pool, hint, wanted, ndcIdx.isNotEmpty())
    }

    /**
     * Pool entries the printed strength [s] is consistent with, mapped to whether the sighting is only partial.
     * Equal component sets fit fully; a frame whose components are a proper subset of the entry's saw only part of the
     * printed strength (SUBSET, voted at reduced weight); a frame component the entry lacks contradicts it (pruned).
     */
    private fun withStrength(pool: List<Int>, s: List<StrengthComponent>): Map<Int, Boolean> {
        val fits = LinkedHashMap<Int, Boolean>()
        for (i in pool) {
            val comps = prepared[i].entry.components
            // A class entry with no components never prunes on strength and does not satisfy one: name tokens decide.
            if (comps.isEmpty()) fits[i] = false
            else if (s.all { w -> comps.any { it.matches(w) } }) fits[i] = comps.size > s.size
        }
        return fits
    }

    /** Convenience: each fragment is its own weight-1 source. */
    fun matchFragments(fragments: List<String>, strength: String? = null, formHint: String? = null, ndcTexts: List<String> = emptyList()) =
        match(fragments.map { Source(listOf(it)) }, strength, formHint, ndcTexts)

    private class Pick(val entry: DrugEntry, val ambiguous: Boolean)

    private fun pickEntry(indices: List<Int>, hint: String?): Pick {
        val entries = indices.map { prepared[it].entry }
        val classes = entries.map { it.formClass }.distinct()
        val pool = if (hint != null && hint in classes) entries.filter { it.formClass == hint } else entries
        // Plain forms ("capsule", "tablet") before modified ones; then the most-marketed.
        val best = pool.minWith(compareBy({ it.form.length }, { -it.ndcs.size }))
        return Pick(best, hint == null && classes.size > 1)
    }

    // ---- voting -------------------------------------------------------------------------------

    /**
     * Votes only over the fragments the sources carry (name-zone candidates): a source with none abstains and adds no
     * weight, so junk frames cannot dilute the share, margin or aggregate. Each fragment is pruned by its own strength,
     * else by [labelStrength]; an NDC-derived pool with no entry of that strength is kept whole (the strength may be what is wrong).
     */
    private fun vote(sources: List<Source>, pool: List<Int>, hint: String?, labelStrength: List<StrengthComponent>?, fromNdc: Boolean): DrugMatch {
        if (pool.isEmpty()) return DrugMatch.NONE
        val unconstrained = pool.associateWith { false }
        val cache = HashMap<String, Map<String, Scored>>()
        val voteWeight = HashMap<String, Double>()
        val aggregate = HashMap<String, Double>()
        val supportTokens = HashMap<String, MutableSet<String>>()
        var cast = 0.0
        var allWeight = 0.0
        for (source in sources) {
            val frags = source.fragments.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
                .filter { tokens(it).isNotEmpty() }
            if (frags.isEmpty()) continue
            val w = source.weight / frags.size
            for (f in frags) {
                val wanted = source.strengths[f.lowercase()]?.let(::parseComponents) ?: labelStrength
                val fits = (wanted?.let { withStrength(pool, it) } ?: unconstrained).ifEmpty { if (fromNdc) unconstrained else emptyMap() }
                if (fits.isEmpty()) continue
                val scores = cache.getOrPut("$f|$wanted") { scoreFragment(f, fits, hint) }
                allWeight += w
                scores.forEach { (id, s) -> aggregate[id] = (aggregate[id] ?: 0.0) + w * s.score }
                val top = scores.values.maxWithOrNull(compareBy({ it.score }, { it.identity })) ?: continue
                if (top.score < MIN_VOTE_SCORE) continue
                val v = w * top.score
                voteWeight[top.identity] = (voteWeight[top.identity] ?: 0.0) + v
                supportTokens.getOrPut(top.identity) { HashSet() }.addAll(tokens(f))
                cast += v
            }
        }
        if (cast <= 0.0 || allWeight <= 0.0) return DrugMatch.NONE
        val winner = voteWeight.maxWithOrNull(compareBy({ it.value }, { it.key }))!!.key
        val share = voteWeight.getValue(winner) / cast
        val aggWinner = aggregate.getValue(winner) / allWeight
        val rival = aggregate.filterKeys { it != winner }.maxWithOrNull(compareBy({ it.value }, { it.key }))
        val aggRival = (rival?.value ?: 0.0) / allWeight
        val margin = aggWinner - aggRival
        val pick = pickEntry(identityEntries(winner, pool), hint)
        val runnerUp = rival?.let { r -> pickEntry(identityEntries(r.key, pool), hint).entry }
        // A strength-unconstrained winner can never be pruned by a strength, so sole survival proves nothing: it needs its whole name.
        val nameCovered = pick.entry.components.isNotEmpty() || prepared[identityEntries(winner, pool).first()].tokens.all { et ->
            supportTokens[winner].orEmpty().any { tokenSim(it, et) >= JW_FLOOR }
        }
        val confident = share >= MIN_SHARE && margin >= MIN_MARGIN && aggWinner >= MIN_AGGREGATE && nameCovered
        return DrugMatch(
            confidence = if (confident) MatchConfidence.CONFIDENT else MatchConfidence.NONE,
            entry = if (confident) pick.entry else null,
            source = if (confident) MatchSource.VOTE else null,
            voteShare = share, margin = margin, score = aggWinner, runnerUp = runnerUp, leader = pick.entry, formAmbiguous = confident && pick.ambiguous,
        )
    }

    private fun identityEntries(identity: String, pool: List<Int>) = pool.filter { prepared[it].identity == identity }

    private class Scored(val identity: String, val score: Double)

    /** Best score per identity (top few only) for one fragment over the candidate pool. */
    private fun scoreFragment(fragment: String, fits: Map<Int, Boolean>, hint: String?): Map<String, Scored> {
        val f = tokens(fragment)
        val byIdentity = HashMap<String, Double>()
        for ((i, partial) in fits) {
            val p = prepared[i]
            var s = nameScore(f, p.tokens)
            for (b in p.brands) s = maxOf(s, BRAND_DISCOUNT * nameScore(f, b))
            if (hint != null && p.entry.formClass != hint) s *= FORM_MISMATCH_FACTOR
            if (partial) s *= SUBSET_FACTOR
            if (s > 0.0 && s > (byIdentity[p.identity] ?: 0.0)) byIdentity[p.identity] = s
        }
        return byIdentity.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(KEEP_PER_FRAGMENT).associate { it.key to Scored(it.key, it.value) }
    }

    /** Token-level fuzzy match of fragment tokens [f] against entry tokens [e]; 0..1. */
    private fun nameScore(f: List<String>, e: List<String>): Double {
        val fragSim = f.map { ft -> e.maxOf { tokenSim(ft, it) } }
        val entSim = e.map { et -> f.maxOf { tokenSim(it, et) } }
        var s = FRAGMENT_WEIGHT * weightedAverage(f, fragSim) + (1 - FRAGMENT_WEIGHT) * weightedAverage(e, entSim)
        // A salt word in the fragment that matches nothing in an entry that has a (different) salt: contradiction.
        val entryHasSalt = e.any { it in SALTS }
        if (entryHasSalt) {
            val contradictions = f.indices.count { fragSim[it] == 0.0 && isSaltLike(f[it]) }
            s -= SALT_CONTRADICTION * contradictions
        }
        return s.coerceAtLeast(0.0)
    }

    private fun weightedAverage(tokens: List<String>, sims: List<Double>): Double {
        val w = tokens.map(::weight)
        return sims.indices.sumOf { w[it] * sims[it] } / w.sum()
    }

    companion object {
        /** A fragment must score at least this against its best candidate to cast a vote. */
        const val MIN_VOTE_SCORE = 0.5
        /** Winner's share of the cast vote weight. */
        const val MIN_SHARE = 0.55
        /** Winner's aggregate score must beat the runner-up's by this much. */
        const val MIN_MARGIN = 0.08
        /** Winner's aggregate score over all fragment weight (a lone "MON" scores 0.56, the real clouds 0.69-0.82). */
        const val MIN_AGGREGATE = 0.6
        /** The panorama read counts as this many frames. */
        const val PANORAMA_WEIGHT = 2.0

        private const val FRAGMENT_WEIGHT = 0.55
        private const val BRAND_DISCOUNT = 0.8
        private const val FORM_MISMATCH_FACTOR = 0.8
        private const val SALT_CONTRADICTION = 0.15
        /** A frame that printed only part of an entry's strength components votes at this fraction of the score. */
        private const val SUBSET_FACTOR = 0.85
        /** Weight floor of the commonest token; the rarest approaches 1. */
        private const val MIN_TOKEN_WEIGHT = 0.3
        private const val KEEP_PER_FRAGMENT = 8
        private const val JW_FLOOR = 0.88

        private val STOP = setOf(
            "tablet", "tablets", "tab", "tabs", "capsule", "capsules", "cap", "caps", "usp", "oral", "and", "the", "for", "take", "mouth",
            "with", "food", "daily", "twice", "once", "each", "film", "coated", "extended", "release", "delayed", "chewable", "softgel",
            "softgels", "pill", "pills", "per", "every", "day", "qty", "solution", "suspension", "syrup", "substituted", "for",
        )
        private val SYNONYMS = mapOf("hcl" to "hydrochloride", "hci" to "hydrochloride", "hbr" to "hydrobromide")
        val SALTS = setOf(
            "monohydrate", "dihydrate", "trihydrate", "hemihydrate", "anhydrous", "hyclate", "hydrochloride", "hydrobromide", "sodium",
            "potassium", "calcium", "magnesium", "sulfate", "besylate", "maleate", "succinate", "tartrate", "mesylate", "citrate",
            "phosphate", "acetate", "bromide", "fumarate", "axetil", "proxetil", "medoxomil", "disodium", "nitrate", "mononitrate",
        )

        private fun isSaltLike(t: String) = t.length >= 3 && SALTS.any { it.startsWith(t) }

        /** Lower-case letter tokens of 3+ letters, minus form/instruction words and units; OCR "HCl" spellings unified. */
        fun tokens(text: String): List<String> =
            text.lowercase().replace(Regex("[^a-z]+"), " ").trim().split(' ')
                .map { SYNONYMS[it] ?: it }
                .filter { it.length >= 3 && it !in STOP && it != "mcg" }

        fun tokenSim(f: String, e: String): Double {
            if (f == e) return 1.0
            if (f.length >= 4 || (f.length == 3 && e in SALTS)) {
                if (e.startsWith(f)) return 0.55 + 0.35 * minOf(1.0, f.length / 6.0)
            }
            if (f.length >= 5 && e.length > f.length && e.contains(f)) return 0.7 + 0.3 * f.length / e.length
            val jw = jaroWinkler(f, e)
            return if (jw >= JW_FLOOR) jw else 0.0
        }

        /** "100 mg" / "0.5mg" -> (100.0, "mg"); null when it is not a clean strength. */
        fun parseStrength(s: String): Pair<Double, String>? {
            val m = Regex("^\\s*(\\d+(?:\\.\\d+)?)\\s*(mcg|mg|ml|g|iu|units?)\\s*$", RegexOption.IGNORE_CASE).find(s) ?: return null
            val unit = m.groupValues[2].lowercase().let { if (it == "unit") "units" else it }
            return m.groupValues[1].toDouble() to unit
        }

        private val componentsRegex = Regex(
            "^\\s*(\\d+(?:\\.\\d+)?(?:\\s*[-/]\\s*\\d+(?:\\.\\d+)?)*)\\s*(mcg|mg|ml|g|iu|units?)\\s*$", RegexOption.IGNORE_CASE,
        )

        /**
         * "100 mg" -> [100 mg]; "28-0.8 mg", "10/25MG", "10 - 25 mg" -> one component per number, all in the shared unit.
         * Null when it is not a clean strength.
         */
        fun parseComponents(s: String): List<StrengthComponent>? {
            val m = componentsRegex.find(s) ?: return null
            val unit = m.groupValues[2].lowercase().let { if (it == "unit") "units" else it }
            return m.groupValues[1].split(Regex("\\s*[-/]\\s*")).map { StrengthComponent(it.toDouble(), unit) }
        }

        /** The name-zone candidates of one OCR text as a voting source; a text with no name zone yields a source that abstains. */
        fun sourceOf(text: String, weight: Double = 1.0, knownStrength: String? = null): Source {
            val candidates = NameZoneExtractor.candidates(text, knownStrength)
            return Source(
                candidates.map { it.name }, weight,
                candidates.mapNotNull { c -> c.strength?.let { c.name.lowercase() to it } }.toMap(),
            )
        }

        /** Form word from the dose text or any text ("1 capsule", "100MG CAP"); null when none is present. */
        fun formHintOf(vararg texts: String): String? {
            val joined = texts.joinToString(" ").lowercase()
            return when {
                Regex("\\bcapsules?\\b|\\bcaps?\\b|\\bsoftgels?\\b").containsMatchIn(joined) -> "capsule"
                Regex("\\btablets?\\b|\\btabs?\\b").containsMatchIn(joined) -> "tablet"
                else -> null
            }
        }

        private val ndcHyphen = Regex("(?<![\\d-])(\\d{4,5})[-\\u2013](\\d{3,4})(?:[-\\u2013]\\d{1,2})?(?!\\d)")
        private val ndcPlain = Regex("\\bNDC\\s*[:#]?\\s*(\\d{10,11})\\b", RegexOption.IGNORE_CASE)

        /** Product-NDC digit strings (labeler+product) that the texts could be printing. */
        fun ndcKeys(text: String): Set<String> = buildSet {
            ndcHyphen.findAll(text).forEach { add(it.groupValues[1] + it.groupValues[2]) }
            ndcPlain.findAll(text).forEach { m ->
                val d = m.groupValues[1]
                add(d.take(8)); add(d.take(9))
            }
        }

        private fun jaroWinkler(a: String, b: String): Double {
            if (a == b) return 1.0
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val window = maxOf(maxOf(a.length, b.length) / 2 - 1, 0)
            val aMatch = BooleanArray(a.length)
            val bMatch = BooleanArray(b.length)
            var matches = 0
            for (i in a.indices) {
                for (j in maxOf(0, i - window)..minOf(b.length - 1, i + window)) {
                    if (!bMatch[j] && a[i] == b[j]) { aMatch[i] = true; bMatch[j] = true; matches++; break }
                }
            }
            if (matches == 0) return 0.0
            var t = 0
            var k = 0
            for (i in a.indices) {
                if (!aMatch[i]) continue
                while (!bMatch[k]) k++
                if (a[i] != b[k]) t++
                k++
            }
            val m = matches.toDouble()
            val jaro = (m / a.length + m / b.length + (m - t / 2.0) / m) / 3
            var prefix = 0
            while (prefix < minOf(4, minOf(a.length, b.length)) && a[prefix] == b[prefix]) prefix++
            return jaro + prefix * 0.1 * (1 - jaro)
        }
    }

    private fun ndcHits(texts: List<String>): List<Int> {
        val keys = texts.flatMap { ndcKeys(it) }.toSet()
        return keys.flatMap { db.byNdc[it].orEmpty() }.mapNotNull { preparedIndex[it] }.distinct()
    }
}
