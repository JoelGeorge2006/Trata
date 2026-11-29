package app.trata.core.text

import java.text.Normalizer

/**
 * Spec §5.3 normalisation, applied before any keyword matching:
 * - strips nukta and maps chandrabindu to anusvara (ज़→ज, ँ→ं)
 * - removes ZWJ / ZWNJ
 * - maps Devanagari and Tamil digits to ASCII
 * - lowercases Latin text
 * - turns punctuation into spaces ("basement-la" → "basement la")
 */
object TextNormalizer {
    private const val NUKTA = '़'
    private const val CHANDRABINDU = 'ँ'
    private const val ANUSVARA = 'ं'
    private const val ZWNJ = '‌'
    private const val ZWJ = '‍'

    fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            when {
                ch == NUKTA || ch == ZWJ || ch == ZWNJ -> Unit
                // ASR sometimes emits both marks ("मांँ"): never two anusvaras in a row.
                ch == CHANDRABINDU || ch == ANUSVARA -> if (sb.lastOrNull() != ANUSVARA) sb.append(ANUSVARA)
                ch in '०'..'९' -> sb.append('0' + (ch - '०'))
                ch in '௦'..'௯' -> sb.append('0' + (ch - '௦'))
                ch in 'A'..'Z' -> sb.append(ch.lowercaseChar())
                isWordChar(ch) -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        // Split ASCII digits from following Indic letters ("3लोग"), but keep "3rd".
        val spaced = Normalizer.normalize(sb.toString(), Normalizer.Form.NFC)
            .replace(Regex("(?<=[0-9])(?=[\\u0900-\\u0DFF])"), " ")
        return spaced.trim().replace(Regex("\\s+"), " ")
    }

    private fun isWordChar(ch: Char): Boolean =
        ch.isLetterOrDigit() || Character.getType(ch) == Character.NON_SPACING_MARK.toInt() ||
            Character.getType(ch) == Character.COMBINING_SPACING_MARK.toInt()

    fun tokenize(input: String): List<String> = normalize(input).split(' ').filter { it.isNotEmpty() }

    /**
     * "o+" / "AB-" / "B +ve" become words before punctuation is stripped (blood groups in the profile).
     */
    fun expandBloodSigns(input: String): String = input
        .replace(Regex("(?i)\\b(ab|a|b|o)\\s*\\+\\s*(ve\\b)?"), "$1 positive ")
        .replace(Regex("(?i)\\b(ab|a|b|o)\\s*[-−–]\\s*(ve\\b)?"), "$1 negative ")
}
