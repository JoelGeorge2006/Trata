package app.trata.core.extract

import app.trata.core.bench.BenchSentences
import app.trata.core.bench.Metrics
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Real IndicConformer int8 output (sherpa-onnx 2.0.3) for the bench sentences.
 * Source "mac-tts": macOS voices Lekha (hi) / Vani (ta) at 16 kHz, decoded on the laptop, 2026-11-29.
 * Synthetic voices are only a proxy: add the native speakers' recordings (Bench screen CSV) as they come in.
 * Expected fields are what the SPEAKER said, so ASR damage shows up as lost fields, not as wrong test data.
 */
class AsrObservedTest {
    private val observed = listOf(
        "H0" to "बचाओ बिल्डिंग गिर गई हम तीन लोग हैं मांँ घायल है तीसरी मंजिल",
        "H1" to "बचाओ घर में पानी भर गया हम पांच लोग हैं कोई घायल नहीं ग्राउंड फ्लोर",
        "H2" to "मदद करो आग लगी है दो लोग हैं पापा को चोट लगी है दूसरी मंजिल",
        "H3" to "बहार गिर गया लैगसलाइव हुआ हम चार लोग हैं दो लोग घायल हैं",
        "H4" to "बिल्डिंग कोलैटस हो गय मैं और मेरी बेटी बेसमेंट में फसे हैं बेटी को चोट लगी",
        "H5" to "हेल थर्ड फ्लोर पे आग लगी छः लोग हैं",
        "T0" to "காப்பாத்துங்க பில்டிங் இடி இடிச்சு நாங்க மூணு பேரு இருக்கோம் அம்மாக்கு காயம் மூணாவது மாடி",
        "T1" to "காப்பாத்துங்க வீட்டுக்குள்ள தண்ணீ வருது நாங்க அந்தயூ பெரு யாருக்கும் காயம் இல்ல கிரகுளோர்",
        "T2" to "உதவித்தீ பிடிச்சிடுச்சு ரெண்டு பேர் இருக்கோ அப்பாவுக்கு அடிபட்டுடுச்சு ரெண்டாவது மாடி",
        "T3" to "மண் சரிவு ஆயிடுச்சு நாங்க நாலு பேரு ரெண்டு பேருக்கு காயம்",
        "T4" to "பில்டிங் விழுந்துடுச்சு நானும் என் மகளும் பேசமெண்ட்ல மாட்டிக்கிட்டோம் மகளளுக்கு காயம்",
        "T5" to "ஹெலல உள்ள நெருப்பு ஆறு பேர் இருக்கும்",
    )

    @Test
    fun `field accuracy on observed ASR output`() {
        var correct = 0
        val byLang = mutableMapOf<String, IntArray>()
        for ((id, text) in observed) {
            val s = BenchSentences.ALL.first { it.id == id }
            val n = Metrics.fieldsCorrect(s, Extractor(s.lang).extract(text))
            val wa = Metrics.wordAccuracy(s.native, text)
            println("ASR-OBSERVED $id fields=$n/4 wordAcc=${"%.2f".format(wa)}")
            correct += n
            byLang.getOrPut(id.take(1)) { IntArray(2) }.let { it[0] += n; it[1] += 4 }
        }
        byLang.forEach { (l, a) -> println("ASR-OBSERVED $l total fields=${a[0]}/${a[1]}") }
        // Regression floor: today's number. Raise it as vocabulary improves; never lower it silently.
        assertTrue(correct >= 40, "field accuracy fell to $correct/48")
    }

    @Test
    fun `the two demo utterances survive real ASR exactly`() {
        for (id in listOf("H0", "T0")) {
            val s = BenchSentences.ALL.first { it.id == id }
            assertTrue(Metrics.fieldsCorrect(s, Extractor(s.lang).extract(observed.toMap().getValue(id))) == 4, id)
        }
    }
}
