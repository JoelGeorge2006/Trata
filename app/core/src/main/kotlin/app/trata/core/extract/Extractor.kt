package app.trata.core.extract

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.Language
import app.trata.core.alert.MedicalFlag
import app.trata.core.text.TextNormalizer
import kotlin.math.abs

/** Fields extracted from one utterance. [headcount] is never null for a voice SOS (spec D21). */
data class Extraction(
    val crisis: CrisisType?,
    val headcount: Int,
    val injured: Int?,
    val floor: Int?,
    /** Spec §5.6 critical keyword present (unconscious, not breathing, heavy bleeding). */
    val criticalKeyword: Boolean,
    /** Spec §5.6 "water rising" phrase present. */
    val waterRising: Boolean,
    val tokens: List<String>,
)

enum class YesNo { YES, NO, SILENCE }

data class ProfileExtraction(val flags: Set<MedicalFlag>, val bloodGroup: BloodGroup?)

/**
 * Rule/keyword extraction (spec §5.5). Pure, deterministic, no LLM, no Android.
 * Every rule is "best effort, never block": a field it can't find comes back unknown.
 */
class Extractor(private val lang: Language) {
    private val v = Vocab.forLanguage(lang)

    /** Spec §5.5 crisis priority: the first type in this list that matches wins. */
    private val crisisPriority = listOf(
        CrisisType.FIRE, CrisisType.GAS_LEAK, CrisisType.FLOOD, CrisisType.COLLAPSE, CrisisType.LANDSLIDE,
        CrisisType.EARTHQUAKE, CrisisType.CYCLONE, CrisisType.STAMPEDE, CrisisType.MEDICAL, CrisisType.TRAPPED,
    )

    fun extract(text: String): Extraction {
        val tokens = TextNormalizer.tokenize(text)
        val injuryHits = findAll(tokens, v.injury)
        val negHits = findAll(tokens, v.negation)
        return Extraction(
            crisis = crisis(tokens),
            headcount = headcount(tokens, injuryHits),
            injured = injured(tokens, injuryHits, negHits),
            floor = floor(tokens),
            criticalKeyword = findAll(tokens, v.critical).isNotEmpty(),
            waterRising = findAll(tokens, v.waterRising).isNotEmpty(),
            tokens = tokens,
        )
    }

    // ---- numbers -----------------------------------------------------------------------------------------

    private val digitOrdinal = Regex("^(\\d{1,3})(st|nd|rd|th|वीं|वी|री|ரா|வது|ஆவது)?$")

    /** Cardinal value of a token, or null. Digits always count (spec §5.5). */
    fun cardinal(t: String): Int? {
        v.cardinals[t]?.let { return it }
        return digitOrdinal.matchEntire(t)?.takeIf { it.groupValues[2].isEmpty() }?.groupValues?.get(1)?.toInt()
    }

    /** Ordinal (floor) value: words like "teesri", "மூணாவது", or "3rd" / plain digits. */
    fun ordinal(t: String): Int? {
        v.ordinals[t]?.let { return it }
        return digitOrdinal.matchEntire(t)?.groupValues?.get(1)?.toInt()
    }

    private fun numberAt(tokens: List<String>, i: Int): Int? = if (i in tokens.indices) cardinal(tokens[i]) else null

    // ---- crisis ------------------------------------------------------------------------------------------

    private fun crisis(tokens: List<String>): CrisisType? {
        val hits = findAll(tokens, v.crisis)
        // Overlapping matches: the longer phrase wins ("pahad gir gaya" is a landslide, not "gir gaya" collapse);
        // on a tie the earlier one wins.
        val kept = hits.filter { h ->
            hits.none { o ->
                o !== h && o.value != h.value && o.start < h.end && h.start < o.end &&
                    (o.length > h.length || (o.length == h.length && o.start < h.start))
            }
        }
        val found = kept.map { it.value }.toSet()
        return crisisPriority.firstOrNull { it in found }
    }

    // ---- headcount (D21) ---------------------------------------------------------------------------------

    private fun headcount(tokens: List<String>, injuryHits: List<Hit<Unit>>): Int {
        val peopleHits = findAll(tokens, v.people)
        // Rule 1: explicit number within 2 tokens of a people word, including the speaker.
        data class Pair(val n: Int, val at: Int, val injuredContext: Boolean)
        val pairs = mutableListOf<Pair>()
        for (p in peopleHits) {
            for (d in 0..2) {
                val before = numberAt(tokens, p.start - d)
                if (before != null) { pairs += Pair(before, p.start - d, nearInjury(p, injuryHits)); break }
            }
        }
        if (pairs.isNotEmpty()) {
            // "hum chaar log hain, do log ghayal hain": the count attached to an injury word is the injured count.
            val head = pairs.firstOrNull { !it.injuredContext } ?: pairs.first()
            return head.n.coerceAtLeast(1)
        }
        // Rule 1b: "हम तीनों" / "we three": a number right after a "we" word.
        for (w in findAll(tokens, v.we)) numberAt(tokens, w.end)?.let { return it.coerceAtLeast(1) }
        // Rule 2: 1 (the speaker) + distinct family members. "do bacche" counts 2.
        val family = familyMentions(tokens)
        if (family.isNotEmpty()) return 1 + family.values.sum()
        // Rule 3: a bare "bachao" (or nothing usable) is the speaker alone.
        return 1
    }

    private fun nearInjury(h: Hit<Unit>, injuryHits: List<Hit<Unit>>): Boolean =
        injuryHits.any { it.start >= h.end && it.start - h.end <= 1 }

    /** Distinct family ids mentioned → count (a number right before the word multiplies it). */
    private fun familyMentions(tokens: List<String>, range: IntRange = tokens.indices): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (h in findAll(tokens, v.family)) {
            if (h.start !in range) continue
            val n = numberAt(tokens, h.start - 1)?.takeIf { it in 2..14 } ?: 1
            out[h.value] = maxOf(out[h.value] ?: 0, n)
        }
        return out
    }

    // ---- injured -----------------------------------------------------------------------------------------

    private fun injured(tokens: List<String>, injuryHits: List<Hit<Unit>>, negHits: List<Hit<Unit>>): Int? {
        if (injuryHits.isEmpty()) return null // rule 5: no injury word → unknown
        val peopleStarts = findAll(tokens, v.people).map { it.start }.toSet()
        val familyHits = findAll(tokens, v.family)
        val speakerHits = findAll(tokens, v.speaker)
        var explicit: Int? = null
        val who = LinkedHashSet<String>()
        var unattributed = false
        var allNegated = true
        for (inj in injuryHits) {
            // Rule 4: negation within 2 tokens after the word ("koi ghayal nahi", "யாருக்கும் காயம் இல்ல").
            val negated = negHits.any { it.start >= inj.end && it.start - inj.end <= 1 } ||
                negHits.any { it.end == inj.start && tokens.getOrNull(inj.start - 2)?.let(::isNobody) == true }
            if (negated) continue
            allNegated = false
            // Rule 1: explicit number just before (allowing a people word / one particle in between).
            var n: Int? = null
            for (d in 1..3) {
                val i = inj.start - d
                if (i < 0) break
                if (familyHits.any { it.start == i } || speakerHits.any { it.start == i }) break
                val c = numberAt(tokens, i)
                if (c != null) { n = c; break }
                if (d >= 2 && i + 1 !in peopleStarts && i !in peopleStarts) break
            }
            if (n != null) { explicit = maxOf(explicit ?: 0, n); continue }
            // Rule 2: distinct family words (or the speaker) within ±3 tokens of the injury word.
            val window = (inj.start - 3)..(inj.end + 2)
            val fam = familyHits.filter { it.start in window }
            val spk = speakerHits.filter { it.start in window && abs(it.start - inj.start) <= 3 }
            if (fam.isEmpty() && spk.isEmpty()) { unattributed = true; continue }
            fam.forEach { f ->
                val mult = numberAt(tokens, f.start - 1)?.takeIf { it in 2..14 } ?: 1
                repeat(mult) { k -> who += "${f.value}#$k" }
            }
            if (spk.isNotEmpty()) who += "speaker"
        }
        if (allNegated) return 0
        val attributed = who.size
        return when {
            explicit != null -> maxOf(explicit, attributed)
            attributed > 0 -> attributed
            unattributed -> 1 // rule 3
            else -> 0
        }
    }

    private fun isNobody(t: String) = t in setOf("कोई", "koi", "யாருக்கும்", "yaarukkum", "yarukkum", "no", "nobody")

    // ---- floor -------------------------------------------------------------------------------------------

    private fun floor(tokens: List<String>): Int? {
        // Rule 3 first when a number qualifies the basement ("doosra basement" → −2).
        for (b in findAll(tokens, v.basement)) {
            val n = (1..2).firstNotNullOfOrNull { d -> tokens.getOrNull(b.start - d)?.let(::ordinal) }
            return -(n?.coerceIn(1, 15) ?: 1)
        }
        // Rule 1: ordinal or number + floor word ("teesri manzil", "3rd floor", "மூணாவது மாடி", "floor 3").
        for (f in findAll(tokens, v.floorWord)) {
            for (d in 1..2) {
                val t = tokens.getOrNull(f.start - d) ?: break
                if (findAll(listOf(t), v.ground).isNotEmpty()) return 0
                ordinal(t)?.let { return it }
                if (d == 1) cardinal(t)?.let { return it } // "teen manzil" (ASR drops the ordinal suffix)
            }
            tokens.getOrNull(f.end)?.let { t -> digitOrdinal.matchEntire(t)?.let { return it.groupValues[1].toInt() } }
        }
        // Rule 2: ground floor.
        if (findAll(tokens, v.ground).isNotEmpty()) return 0
        return null // rule 4: unknown
    }

    // ---- yes / no ----------------------------------------------------------------------------------------

    /** "No" wins over "yes" ("sahi nahi"), because a wrong confirmation is worse than one more question. */
    fun yesNo(text: String): YesNo {
        val tokens = TextNormalizer.tokenize(text)
        if (tokens.isEmpty()) return YesNo.SILENCE
        if (findAll(tokens, v.no).isNotEmpty()) return YesNo.NO
        if (findAll(tokens, v.yes).isNotEmpty()) return YesNo.YES
        return YesNo.SILENCE
    }

    // ---- medical profile (spec §5.7) ---------------------------------------------------------------------

    fun profile(text: String): ProfileExtraction {
        val tokens = TextNormalizer.tokenize(TextNormalizer.expandBloodSigns(text))
        val neg = findAll(tokens, v.negation)
        val flags = LinkedHashSet<MedicalFlag>()
        for (h in findAll(tokens, v.medical)) {
            // "मुझे शुगर नहीं है" → not diabetic. CANNOT_WALK carries its own negation inside the phrase.
            val negated = h.value != MedicalFlag.CANNOT_WALK &&
                neg.any { it.start >= h.end && it.start - h.end <= 2 }
            if (!negated) flags += h.value
        }
        // Age: "70 saal" / "75 years" / "65 வயசு".
        val ageWords = setOf("साल", "वर्ष", "saal", "sal", "years", "year", "yrs", "வயசு", "வயது", "vayasu", "vayathu")
        for (i in 0 until tokens.size - 1) {
            val age = tokens[i].toIntOrNull() ?: continue
            if (tokens[i + 1] in ageWords || tokens[i + 1].startsWith("வயச") || tokens[i + 1].startsWith("வயத")) {
                if (age >= 60) flags += MedicalFlag.ELDERLY
                if (age < 12) flags += MedicalFlag.CHILD
            }
        }
        return ProfileExtraction(flags, bloodGroup(tokens))
    }

    private fun bloodGroup(tokens: List<String>): BloodGroup? {
        val signs = findAll(tokens, v.bloodSign)
        val letters = findAll(tokens, v.bloodLetter)
        for (s in signs) {
            // The letter closest before the sign; AB beats A/B when both end right there.
            val l = letters.filter { it.end <= s.start && s.start - it.end <= 1 }
                .maxWithOrNull(compareBy<Hit<String>>({ it.end }, { it.length })) ?: continue
            return Vocab.bloodGroupOf(l.value, s.value)
        }
        return null
    }
}
