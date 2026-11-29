package app.trata.core.extract

import app.trata.core.alert.CrisisType
import app.trata.core.alert.CrisisType.COLLAPSE
import app.trata.core.alert.CrisisType.CYCLONE
import app.trata.core.alert.CrisisType.EARTHQUAKE
import app.trata.core.alert.CrisisType.FIRE
import app.trata.core.alert.CrisisType.FLOOD
import app.trata.core.alert.CrisisType.GAS_LEAK
import app.trata.core.alert.CrisisType.LANDSLIDE
import app.trata.core.alert.CrisisType.MEDICAL
import app.trata.core.alert.CrisisType.STAMPEDE
import app.trata.core.alert.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * ≥30 transcripts per language (spec §10). Each row: transcript → crisis, headcount, injured, floor.
 * Native script = what IndicConformer emits; romanised = Hinglish/Tanglish and Whisper-style output.
 * Rows marked "ASR" are spellings the recogniser actually produces; extend them with every M2 observation.
 */
class ExtractorTest {
    private data class Case(val text: String, val crisis: CrisisType?, val people: Int, val injured: Int?, val floor: Int?)

    private fun c(text: String, crisis: CrisisType?, people: Int, injured: Int?, floor: Int?) = Case(text, crisis, people, injured, floor)

    private val hindi = listOf(
        // spec §5.5 demo utterance + brief H0..H5 (native and romanised)
        c("बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।", COLLAPSE, 3, 1, 3),
        c("Bachao! Building gir gayi, hum teen log hain, maa ghayal hai, teesri manzil.", COLLAPSE, 3, 1, 3),
        c("बचाओ, घर में पानी भर गया, हम पांच लोग हैं, कोई घायल नहीं, ग्राउंड फ्लोर", FLOOD, 5, 0, 0),
        c("Bachao, ghar mein paani bhar gaya, hum paanch log hain, koi ghayal nahi, ground floor.", FLOOD, 5, 0, 0),
        c("मदद करो! आग लगी है, 2 लोग हैं, पापा को चोट लगी है, दूसरी मंज़िल", FIRE, 2, 1, 2),
        c("Madad karo! Aag lagi hai, 2 log hain, papa ko chot lagi hai, doosri manzil.", FIRE, 2, 1, 2),
        c("पहाड़ गिर गया, लैंडस्लाइड हुआ, हम चार लोग हैं, दो लोग घायल हैं", LANDSLIDE, 4, 2, null),
        c("Pahad gir gaya, landslide hua, hum chaar log hain, do log ghayal hain.", LANDSLIDE, 4, 2, null),
        c("बिल्डिंग कोलैप्स हो गई, मैं और मेरी बेटी बेसमेंट में फंसे हैं, बेटी को चोट लगी", COLLAPSE, 2, 1, -1),
        c("Building collapse ho gayi, main aur meri beti basement mein phanse hain, beti ko chot lagi.", COLLAPSE, 2, 1, -1),
        c("हेल्प! थर्ड फ्लोर पे आग लगी, 6 लोग हैं", FIRE, 6, null, 3),
        c("Help! 3rd floor pe aag lagi, 6 log hain.", FIRE, 6, null, 3),
        // bare SOS (D21 rule 3)
        c("बचाओ", null, 1, null, null),
        c("bachao bachao", null, 1, null, null),
        // more crisis types, family counting, negation, digits, basements
        c("भूकंप आया है, हम दस लोग फंसे हैं, बहुत खून बह रहा है", EARTHQUAKE, 10, 1, null),
        c("गैस लीक हो गया है, बदबू आ रही है, मेरे बच्चे बेहोश हैं", GAS_LEAK, 2, 1, null),
        c("बाढ़ आ गई है, पानी बढ़ रहा है, हम तीनों छत पर हैं", FLOOD, 3, null, null),
        c("तूफान से घर टूट गया, मैं और मेरी पत्नी और दो बच्चे हैं", CYCLONE, 4, null, null),
        c("भगदड़ मच गई, मेरी मां को चोट लगी है और मुझे भी चोट लगी है", STAMPEDE, 2, 2, null),
        c("दिल का दौरा पड़ा है, पापा बेहोश हैं, पहली मंज़िल", MEDICAL, 2, 1, 1),
        c("हम 4 लोग हैं, बिल्डिंग में फंसे हैं, चौथी मंजिल", COLLAPSE, 4, null, 4),
        c("ground floor pe paani bhar gaya hai, hum 3 log hain", FLOOD, 3, null, 0),
        c("teen log, ek ghayal, teesri manzil", null, 3, 1, 3),
        c("aag lag gayi hai ghar mein, koi ghayal nahi hai, hum do log hain", FIRE, 2, 0, null),
        c("मलबे में दबे हैं, हम छह लोग हैं, दो घायल, दूसरा बेसमेंट", COLLAPSE, 6, 2, -2),
        c("gas leak ho raha hai, saans nahi aa rahi", GAS_LEAK, 1, null, null),
        c("बिल्डिंग गिरी है, 15 लोग फंसे हैं, 5 लोग घायल हैं, ग्राउंड फ्लोर", COLLAPSE, 15, 5, 0),
        c("बेसमेंट में पानी भर गया है, मेरी दादी चल नहीं सकती", FLOOD, 2, null, -1),
        c("help building collapse three people one injured third floor", COLLAPSE, 3, 1, 3),
        c("Bachao! Imarat dhah gayi, hum 2 log, beta ghayal, 5th floor", COLLAPSE, 2, 1, 5),
        c("आग आग! मेरे भाई को जलने से चोट लगी, सातवीं मंजिल", FIRE, 2, 1, 7),
        c("pahli manzil par aag hai, hum paanch log hain, sab theek hain", FIRE, 5, null, 1),
        // ASR: dropped anusvara on माँ, no punctuation, singular verb
        c("बचाओ बिल्डिंग गिर गई हम तीन लोग है मा घायल है तीसरी मंजिल", COLLAPSE, 3, 1, 3),
        // ASR: Devanagari digits
        c("हम ३ लोग हैं, आग लगी है, ५ मंजिल", FIRE, 3, null, 5),
    )

    private val tamil = listOf(
        // spec §5.5 demo utterance + brief T0..T5 (native and romanised)
        c("காப்பாத்துங்க! பில்டிங் இடிஞ்சிடுச்சு, நாங்க மூணு பேரு இருக்கோம், அம்மாக்கு காயம், மூணாவது மாடி.", COLLAPSE, 3, 1, 3),
        c("Kaappaathunga! Building idinjiduchu, naanga moonu peru irukkom, ammaavukku kaayam, moonaavathu maadi.", COLLAPSE, 3, 1, 3),
        c("காப்பாத்துங்க, வீட்டுக்குள்ள தண்ணி வருது, நாங்க அஞ்சு பேர், யாருக்கும் காயம் இல்ல, கிரவுண்ட் ஃப்ளோர்", FLOOD, 5, 0, 0),
        c("Kaappaathunga, veettukulla thanni varuthu, naanga anju peru, yaarukkum kaayam illa, ground floor.", FLOOD, 5, 0, 0),
        c("உதவி! தீ பிடிச்சிடுச்சு, ரெண்டு பேர் இருக்கோம், அப்பாவுக்கு அடிபட்டுடுச்சு, ரெண்டாவது மாடி", FIRE, 2, 1, 2),
        c("Udhavi! Thee pidichiduchu, rendu peru irukkom, appaavukku adipattuduchu, rendaavathu maadi.", FIRE, 2, 1, 2),
        c("மண் சரிவு ஆயிடுச்சு, நாங்க நாலு பேரு, ரெண்டு பேருக்கு காயம்", LANDSLIDE, 4, 2, null),
        c("Mann sarivu aayiduchu, naanga naalu peru, rendu perukku kaayam.", LANDSLIDE, 4, 2, null),
        c("பில்டிங் விழுந்துடுச்சு, நானும் என் மகளும் பேஸ்மென்ட்ல மாட்டிக்கிட்டோம், மகளுக்கு காயம்", COLLAPSE, 2, 1, -1),
        c("Building vizhunthuduchu, naanum en magalum basement-la maattikittom, magalukku kaayam.", COLLAPSE, 2, 1, -1),
        c("ஹெல்ப்! தேர்ட் ஃப்ளோர்ல நெருப்பு, ஆறு பேர் இருக்கோம்", FIRE, 6, null, 3),
        c("Help! 3rd floor-la neruppu, aaru per irukkom.", FIRE, 6, null, 3),
        // bare SOS
        c("காப்பாத்துங்க", null, 1, null, null),
        c("kaappaathunga kaappaathunga", null, 1, null, null),
        // more crisis types, family counting, negation, digits, basements
        c("வெள்ளம் வந்துடுச்சு, தண்ணி ஏறுது, நாங்க மூணு பேரு மாடியில இருக்கோம்", FLOOD, 3, null, null),
        c("நிலநடுக்கம், கட்டிடம் இடிஞ்சு போச்சு, எனக்கு காயம், நான் தனியா இருக்கேன்", COLLAPSE, 1, 1, null),
        c("கேஸ் கசிவு, அம்மா மயக்கம் ஆயிட்டாங்க", GAS_LEAK, 2, 1, null),
        c("புயல், வீடு உடைஞ்சு போச்சு, நான், என் மனைவி, ரெண்டு குழந்தைங்க", CYCLONE, 4, null, null),
        c("கூட்ட நெரிசல், என் அப்பாவுக்கு அடிபட்டிருக்கு", STAMPEDE, 2, 1, null),
        c("மாரடைப்பு, தாத்தா மூச்சு இல்லாம இருக்காரு, முதல் மாடி", MEDICAL, 2, null, 1),
        c("நாங்க 4 பேர், கட்டிடத்துல மாட்டிக்கிட்டோம், நாலாவது மாடி", COLLAPSE, 4, null, 4),
        c("ground floor-la thanni vanthuduchu, naanga 3 per", FLOOD, 3, null, 0),
        c("moonu per, oruthar-ukku kaayam, moonaavathu maadi", null, 3, 1, 3),
        c("theeppidichiduchu, yaarukkum kaayam illa, naanga rendu per", FIRE, 2, 0, null),
        c("மண் சரிவு, ஆறு பேர் மாட்டிக்கிட்டோம், மூணு பேருக்கு காயம்", LANDSLIDE, 6, 3, null),
        c("கட்டிடம் இடிஞ்சிடுச்சு, பதினைந்து பேர் இருக்கோம், அஞ்சு பேருக்கு காயம், தரை தளம்", COLLAPSE, 15, 5, 0),
        c("அடித்தளத்துல தண்ணி, என் பாட்டி நடக்க முடியாது", FLOOD, 2, null, -1),
        c("help, building collapse, three people, one injured, third floor", COLLAPSE, 3, 1, 3),
        c("Kaappaathunga! Kattidam idinju pochu, naanga 2 per, magan-ukku kaayam, 5th floor", COLLAPSE, 2, 1, 5),
        c("நெருப்பு நெருப்பு! என் தம்பிக்கு காயம், ஏழாவது மாடி", FIRE, 2, 1, 7),
        c("முதல் மாடியில தீ, நாங்க அஞ்சு பேர், எல்லாரும் நல்லா இருக்கோம்", FIRE, 5, null, 1),
        // ASR: formal numerals, no punctuation
        c("காப்பாத்துங்க பில்டிங் இடிஞ்சுடுச்சு நாங்க மூன்று பேர் இருக்கோம் அம்மாவுக்கு காயம் மூன்றாவது மாடி", COLLAPSE, 3, 1, 3),
        c("naanga moonu peru", null, 3, null, null),
        // ASR: Tamil digits
        c("நாங்க ௩ பேர், தீ, ௨ மாடி", FIRE, 3, null, 2),
    )

    private fun run(lang: Language, cases: List<Case>) = cases.map { k ->
        DynamicTest.dynamicTest("${lang.name}: ${k.text}") {
            val e = Extractor(lang).extract(k.text)
            assertEquals(
                listOf<Any?>(k.crisis, k.people, k.injured, k.floor),
                listOf<Any?>(e.crisis, e.headcount, e.injured, e.floor),
                "crisis, headcount, injured, floor for tokens ${e.tokens}",
            )
        }
    }

    @TestFactory fun hindi() = run(Language.HINDI, hindi).also { check(hindi.size >= 30) }
    @TestFactory fun tamil() = run(Language.TAMIL, tamil).also { check(tamil.size >= 30) }
}
