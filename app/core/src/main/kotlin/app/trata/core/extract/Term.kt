package app.trata.core.extract

import app.trata.core.text.TextNormalizer

/**
 * A keyword or phrase to match against normalised tokens.
 *
 * Written as a space-separated string. Per token:
 * - Latin tokens match **exactly** unless they end in `*` (prefix).
 * - Indic tokens match as a **prefix** (Hindi/Tamil inflect by suffix: "अम्मावுக்கு", "लोगों") when they have
 *   ≥3 code points, else exactly. A trailing `$` forces exact.
 */
class Term private constructor(val source: String, private val parts: List<Part>) {
    private class Part(val text: String, val prefix: Boolean)

    val size: Int get() = parts.size

    /** True if the phrase matches starting at token [i]. */
    fun matchesAt(tokens: List<String>, i: Int): Boolean {
        if (i + parts.size > tokens.size) return false
        for ((k, p) in parts.withIndex()) {
            val t = tokens[i + k]
            if (if (p.prefix) !t.startsWith(p.text) else t != p.text) return false
        }
        return true
    }

    override fun toString(): String = source

    companion object {
        fun of(source: String): Term {
            val parts = source.trim().split(Regex("\\s+")).flatMap { raw ->
                val marker = raw.lastOrNull()?.takeIf { it == '$' || it == '*' }
                val body = if (marker != null) raw.dropLast(1) else raw
                // Vocabulary goes through the same normaliser as transcripts (ज़→ज, ँ→ं, lowercase).
                val words = TextNormalizer.tokenize(body)
                words.mapIndexed { idx, w ->
                    val last = idx == words.lastIndex
                    when {
                        last && marker == '$' -> Part(w, prefix = false)
                        last && marker == '*' -> Part(w, prefix = true)
                        w.any { it.code in 0x0900..0x0DFF } && w.codePointCount(0, w.length) >= 3 ->
                            // Suffixes replace a final virama (மகன் + உக்கு → மகனுக்கு), so match without it.
                            Part(w.trimEnd('्', '்'), prefix = true)
                        w.any { it.code in 0x0900..0x0DFF } -> Part(w, prefix = false)
                        else -> Part(w, prefix = false)
                    }
                }
            }
            require(parts.isNotEmpty()) { "empty term '$source'" }
            return Term(source, parts)
        }
    }
}

/** A match of a term in a token list: token span [start, end). */
data class Hit<T>(val value: T, val start: Int, val end: Int, val term: String) {
    val length: Int get() = end - start
}

/** Find every match of every term (all positions). */
fun <T> findAll(tokens: List<String>, table: List<Pair<T, Term>>): List<Hit<T>> {
    val out = ArrayList<Hit<T>>()
    for (i in tokens.indices) for ((v, term) in table) {
        if (term.matchesAt(tokens, i)) out += Hit(v, i, i + term.size, term.source)
    }
    return out
}

fun <T> terms(value: T, vararg words: String): List<Pair<T, Term>> = words.map { value to Term.of(it) }
