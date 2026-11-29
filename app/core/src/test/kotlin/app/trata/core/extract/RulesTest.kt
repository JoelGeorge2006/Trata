package app.trata.core.extract

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.Language
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import app.trata.core.readback.ReadBack
import app.trata.core.text.TextNormalizer
import app.trata.core.urgency.UrgencyRule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class RulesTest {
    private val hi = Extractor(Language.HINDI)
    private val ta = Extractor(Language.TAMIL)

    @Test
    fun `normaliser strips nukta chandrabindu zwj and maps digits`() {
        assertEquals("मंजिल", TextNormalizer.normalize("मंज़िल"))
        assertEquals("मां", TextNormalizer.normalize("माँ"))
        assertEquals("3 लोग", TextNormalizer.normalize("३ लोग"))
        assertEquals("3 பேர்", TextNormalizer.normalize("௩ பேர்"))
        assertEquals("building gir gayi", TextNormalizer.normalize("Building, gir gayi!"))
        assertEquals("க்ஷ", TextNormalizer.normalize("க்‍ஷ"))
    }

    @ParameterizedTest
    @CsvSource(
        "हां, YES", "हाँ सही है, YES", "जी, YES", "haan, YES", "haan ji, YES", "theek hai, YES", "yes, YES",
        "नहीं, NO", "nahi, NO", "galat, NO", "सही नहीं, NO", "no, NO",
        "'', SILENCE", "उम्म, SILENCE", "kya, SILENCE",
    )
    fun `hindi yes no`(text: String, expected: YesNo) = assertEquals(expected, hi.yesNo(text))

    @ParameterizedTest
    @CsvSource(
        "ஆமா, YES", "ஆமாம், YES", "சரி, YES", "aamaa, YES", "sari, YES", "yes, YES",
        "இல்லை, NO", "இல்ல, NO", "வேண்டாம், NO", "தப்பு, NO", "illai, NO", "சரியில்ல, NO",
        "'', SILENCE", "என்ன, SILENCE",
    )
    fun `tamil yes no`(text: String, expected: YesNo) = assertEquals(expected, ta.yesNo(text))

    @Test
    fun `hindi profile`() {
        val p = hi.profile("मुझे शुगर है, इंसुलिन लेता हूँ, ब्लड ग्रुप O पॉज़िटिव")
        assertEquals(setOf(MedicalFlag.DIABETIC_INSULIN), p.flags)
        assertEquals(BloodGroup.O_POS, p.bloodGroup)
        val q = hi.profile("main 72 saal ka hoon, chal nahi sakta, heart ka problem hai, blood group B negative")
        assertEquals(setOf(MedicalFlag.ELDERLY, MedicalFlag.CANNOT_WALK, MedicalFlag.CARDIAC), q.flags)
        assertEquals(BloodGroup.B_NEG, q.bloodGroup)
        assertEquals(BloodGroup.AB_POS, hi.profile("blood group AB+").bloodGroup)
        assertEquals(BloodGroup.A_NEG, hi.profile("ब्लड ग्रुप ए नेगेटिव").bloodGroup)
        assertEquals(emptySet<MedicalFlag>(), hi.profile("मुझे शुगर नहीं है").flags)
        assertEquals(setOf(MedicalFlag.PREGNANT, MedicalFlag.SEVERE_ALLERGY), hi.profile("मैं प्रेग्नेंट हूं, पेनिसिलिन से एलर्जी है").flags)
        assertEquals(setOf(MedicalFlag.DIALYSIS), hi.profile("हफ्ते में दो बार डायलिसिस होता है").flags)
    }

    @Test
    fun `tamil profile`() {
        val p = ta.profile("எனக்கு சுகர் இருக்கு, இன்சுலின் போடுறேன், பிளட் குரூப் ஓ பாசிட்டிவ்")
        assertEquals(setOf(MedicalFlag.DIABETIC_INSULIN), p.flags)
        assertEquals(BloodGroup.O_POS, p.bloodGroup)
        val q = ta.profile("எனக்கு 70 வயசு, நடக்க முடியாது, blood group A positive")
        assertEquals(setOf(MedicalFlag.ELDERLY, MedicalFlag.CANNOT_WALK), q.flags)
        assertEquals(BloodGroup.A_POS, q.bloodGroup)
        assertEquals(BloodGroup.AB_NEG, ta.profile("ஏபி நெகட்டிவ்").bloodGroup)
    }

    private fun urgency(lang: Language, text: String, med: Set<MedicalFlag> = emptySet()) =
        UrgencyRule.score(Extractor(lang).extract(text), med)

    @Test
    fun `urgency spec 5_6`() {
        // The demo: collapse + insulin from the profile → critical.
        assertEquals(Urgency.CRITICAL, urgency(Language.HINDI, "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।", setOf(MedicalFlag.DIABETIC_INSULIN)))
        assertEquals(Urgency.HIGH, urgency(Language.HINDI, "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।"))
        assertEquals(Urgency.CRITICAL, urgency(Language.HINDI, "आग लगी है"))
        assertEquals(Urgency.CRITICAL, urgency(Language.HINDI, "gas leak"))
        assertEquals(Urgency.CRITICAL, urgency(Language.HINDI, "बाढ़ है, पानी बढ़ रहा है"))
        assertEquals(Urgency.HIGH, urgency(Language.HINDI, "बाढ़ है"))
        assertEquals(Urgency.CRITICAL, urgency(Language.HINDI, "पापा बेहोश हैं"))
        assertEquals(Urgency.HIGH, urgency(Language.HINDI, "मुझे चोट लगी है"))
        assertEquals(Urgency.LOW, urgency(Language.HINDI, "बचाओ"))
        assertEquals(Urgency.LOW, urgency(Language.HINDI, "हम पांच लोग हैं, कोई घायल नहीं"))
        assertEquals(Urgency.CRITICAL, urgency(Language.TAMIL, "கட்டிடம் இடிஞ்சிடுச்சு", setOf(MedicalFlag.CANNOT_WALK)))
        assertEquals(Urgency.CRITICAL, urgency(Language.TAMIL, "தண்ணி ஏறுது, வெள்ளம்"))
        assertEquals(Urgency.CRITICAL, urgency(Language.TAMIL, "நிறைய ரத்தம் போகுது"))
        assertEquals(Urgency.LOW, urgency(Language.TAMIL, "காப்பாத்துங்க"))
        // Insulin + fire is already critical; insulin + flood (no rising water) stays high.
        assertEquals(Urgency.HIGH, urgency(Language.HINDI, "बाढ़ है", setOf(MedicalFlag.DIABETIC_INSULIN)))
    }

    @Test
    fun `readback hindi demo`() {
        val a = TrataAlert(crisisType = CrisisType.COLLAPSE, headcount = 3, injured = 1, floor = 3)
        assertEquals("तीन लोग, एक घायल, तीसरी मंज़िल, सही?", ReadBack.build(a, Language.HINDI).text(Language.HINDI))
        assertEquals(listOf("num_3", "people", "num_1", "injured", "ord_3", "floor", "correct_q"), ReadBack.build(a, Language.HINDI).keys)
    }

    @Test
    fun `readback tamil demo`() {
        val a = TrataAlert(headcount = 3, injured = 1, floor = 3)
        assertEquals("மூன்று பேர், ஒருவருக்கு காயம், மூன்றாவது மாடி, சரியா?", ReadBack.build(a, Language.TAMIL).text(Language.TAMIL))
        val b = TrataAlert(headcount = 5, injured = 2, floor = 0)
        assertEquals("ஐந்து பேர், இரண்டு பேருக்கு காயம், தரை தளம், சரியா?", ReadBack.build(b, Language.TAMIL).text(Language.TAMIL))
    }

    @Test
    fun `readback skips unknowns and handles zero, basement, 14 plus`() {
        assertEquals("एक लोग, सही?", ReadBack.build(TrataAlert(headcount = 1), Language.HINDI).text(Language.HINDI))
        assertEquals(
            "चौदह से ज़्यादा लोग, कोई घायल नहीं, बेसमेंट, सही?",
            ReadBack.build(TrataAlert(headcount = 20, injured = 0, floor = -1), Language.HINDI).text(Language.HINDI),
        )
        assertEquals(
            "दो लोग, दूसरा बेसमेंट, सही?",
            ReadBack.build(TrataAlert(headcount = 2, floor = -2), Language.HINDI).text(Language.HINDI),
        )
    }
}
