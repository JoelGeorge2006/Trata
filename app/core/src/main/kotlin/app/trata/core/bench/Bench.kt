package app.trata.core.bench

import app.trata.core.alert.CrisisType
import app.trata.core.alert.Language
import app.trata.core.extract.Extraction
import app.trata.core.text.TextNormalizer

/** One M2 gate sentence: what the speaker reads (native script + romanised prompt) and the fields it must give. */
data class BenchSentence(
    val id: String,
    val lang: Language,
    val native: String,
    val romanised: String,
    val crisis: CrisisType?,
    val headcount: Int,
    val injured: Int?,
    val floor: Int?,
)

object BenchSentences {
    val ALL = listOf(
        BenchSentence("H0", Language.HINDI, "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।",
            "Bachao! Building gir gayi, hum teen log hain, maa ghayal hai, teesri manzil.", CrisisType.COLLAPSE, 3, 1, 3),
        BenchSentence("H1", Language.HINDI, "बचाओ, घर में पानी भर गया, हम पांच लोग हैं, कोई घायल नहीं, ग्राउंड फ्लोर।",
            "Bachao, ghar mein paani bhar gaya, hum paanch log hain, koi ghayal nahi, ground floor.", CrisisType.FLOOD, 5, 0, 0),
        BenchSentence("H2", Language.HINDI, "मदद करो! आग लगी है, दो लोग हैं, पापा को चोट लगी है, दूसरी मंज़िल।",
            "Madad karo! Aag lagi hai, 2 log hain, papa ko chot lagi hai, doosri manzil.", CrisisType.FIRE, 2, 1, 2),
        BenchSentence("H3", Language.HINDI, "पहाड़ गिर गया, लैंडस्लाइड हुआ, हम चार लोग हैं, दो लोग घायल हैं।",
            "Pahad gir gaya, landslide hua, hum chaar log hain, do log ghayal hain.", CrisisType.LANDSLIDE, 4, 2, null),
        BenchSentence("H4", Language.HINDI, "बिल्डिंग कोलैप्स हो गई, मैं और मेरी बेटी बेसमेंट में फंसे हैं, बेटी को चोट लगी।",
            "Building collapse ho gayi, main aur meri beti basement mein phanse hain, beti ko chot lagi.", CrisisType.COLLAPSE, 2, 1, -1),
        BenchSentence("H5", Language.HINDI, "हेल्प! थर्ड फ्लोर पे आग लगी, छह लोग हैं।",
            "Help! 3rd floor pe aag lagi, 6 log hain.", CrisisType.FIRE, 6, null, 3),
        BenchSentence("T0", Language.TAMIL, "காப்பாத்துங்க! பில்டிங் இடிஞ்சிடுச்சு, நாங்க மூணு பேரு இருக்கோம், அம்மாக்கு காயம், மூணாவது மாடி.",
            "Kaappaathunga! Building idinjiduchu, naanga moonu peru irukkom, ammaavukku kaayam, moonaavathu maadi.", CrisisType.COLLAPSE, 3, 1, 3),
        BenchSentence("T1", Language.TAMIL, "காப்பாத்துங்க, வீட்டுக்குள்ள தண்ணி வருது, நாங்க அஞ்சு பேரு, யாருக்கும் காயம் இல்ல, கிரவுண்ட் ஃப்ளோர்.",
            "Kaappaathunga, veettukulla thanni varuthu, naanga anju peru, yaarukkum kaayam illa, ground floor.", CrisisType.FLOOD, 5, 0, 0),
        BenchSentence("T2", Language.TAMIL, "உதவி! தீ பிடிச்சிடுச்சு, ரெண்டு பேரு இருக்கோம், அப்பாவுக்கு அடிபட்டுடுச்சு, ரெண்டாவது மாடி.",
            "Udhavi! Thee pidichiduchu, rendu peru irukkom, appaavukku adipattuduchu, rendaavathu maadi.", CrisisType.FIRE, 2, 1, 2),
        BenchSentence("T3", Language.TAMIL, "மண் சரிவு ஆயிடுச்சு, நாங்க நாலு பேரு, ரெண்டு பேருக்கு காயம்.",
            "Mann sarivu aayiduchu, naanga naalu peru, rendu perukku kaayam.", CrisisType.LANDSLIDE, 4, 2, null),
        BenchSentence("T4", Language.TAMIL, "பில்டிங் விழுந்துடுச்சு, நானும் என் மகளும் பேஸ்மென்ட்ல மாட்டிக்கிட்டோம், மகளுக்கு காயம்.",
            "Building vizhunthuduchu, naanum en magalum basement-la maattikittom, magalukku kaayam.", CrisisType.COLLAPSE, 2, 1, -1),
        BenchSentence("T5", Language.TAMIL, "ஹெல்ப்! தேர்ட் ஃப்ளோர்ல நெருப்பு, ஆறு பேரு இருக்கோம்.",
            "Help! 3rd floor-la neruppu, aaru per irukkom.", CrisisType.FIRE, 6, null, 3),
    )

    fun forLanguage(lang: Language) = ALL.filter { it.lang == lang }
}

object Metrics {
    /** Word accuracy = 1 − WER on normalised tokens (Levenshtein over words). */
    fun wordAccuracy(reference: String, hypothesis: String): Double {
        val r = TextNormalizer.tokenize(reference)
        val h = TextNormalizer.tokenize(hypothesis)
        if (r.isEmpty()) return if (h.isEmpty()) 1.0 else 0.0
        val d = IntArray(h.size + 1) { it }
        for (i in 1..r.size) {
            var prev = d[0]
            d[0] = i
            for (j in 1..h.size) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (r[i - 1] == h[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return 1.0 - d[h.size].toDouble() / r.size
    }

    /** How many of the 4 fields (crisis, headcount, injured, floor) match. */
    fun fieldsCorrect(s: BenchSentence, e: Extraction): Int =
        listOf(s.crisis == e.crisis, s.headcount == e.headcount, s.injured == e.injured, s.floor == e.floor).count { it }
}
