package app.trata.core.readback

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.Language
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.TrataAlert

/**
 * A spoken utterance as phrase keys, grouped (groups are separated by a short pause / comma).
 * Keys double as clip file names for the stage clip player: `<lang>/<key>.wav` (spec §5.4, D18).
 */
data class Utterance(val groups: List<List<String>>) {
    val keys: List<String> get() = groups.flatten()
    fun text(lang: Language): String = groups.joinToString(", ") { g -> g.joinToString(" ") { PhraseBook.text(lang, it) } }

    companion object {
        fun of(vararg keys: String) = Utterance(listOf(keys.toList()))
    }
}

object Keys {
    const val PROMPT = "prompt"
    const val SAY_AGAIN = "say_again"
    const val CORRECT_Q = "correct_q"
    const val PEOPLE = "people"
    const val PEOPLE_DAT = "people_dat" // Tamil "பேருக்கு"
    const val ONE_PERSON = "one_person" // Tamil "ஒருவர்"
    const val ONE_PERSON_DAT = "one_person_dat" // Tamil "ஒருவருக்கு"
    const val INJURED = "injured"
    const val NO_INJURED = "no_injured"
    const val FLOOR = "floor"
    const val GROUND = "ground"
    const val BASEMENT = "basement"
    const val NUM_14_PLUS = "num_14_plus"
    const val RECEIVED = "received"
    const val RESCUE_ACK = "rescue_ack"
    const val MINUTES = "minutes"
    const val TRYING_AGAIN = "trying_again"
    const val BATTERY_LOW = "battery_low"
    const val NOT_DELIVERED = "not_delivered"
    const val PROFILE_SAVED = "profile_saved"
    // Online flow (online spec §3)
    const val SMS_SENT = "sms_sent"
    const val CLOSED = "closed"
    const val SAFE_NOTED = "safe_noted"
    const val COUNTDOWN = "countdown"
    const val CANCELLED = "cancelled"
    fun num(n: Int) = "num_$n"
    fun ord(n: Int) = "ord_$n"
    fun instr(n: Int) = "instr_$n"
    /** Basement level n ≥ 2 as one clip ("दूसरा बेसमेंट"): basement is masculine, floors are feminine. */
    fun basement(n: Int) = "basement_$n"
}

/** Spec §5.4 read-back templates. Unknown fields are skipped. */
object ReadBack {
    fun build(a: TrataAlert, lang: Language): Utterance {
        val g = mutableListOf<List<String>>()
        a.headcount?.let { n ->
            g += when {
                lang == Language.TAMIL && n == 1 -> listOf(Keys.ONE_PERSON)
                n >= 14 -> listOf(Keys.NUM_14_PLUS, Keys.PEOPLE)
                else -> listOf(Keys.num(n), Keys.PEOPLE)
            }
        }
        a.injured?.let { m ->
            g += when {
                m == 0 -> listOf(Keys.NO_INJURED)
                lang == Language.TAMIL && m == 1 -> listOf(Keys.ONE_PERSON_DAT, Keys.INJURED)
                lang == Language.TAMIL -> listOf(if (m >= 14) Keys.NUM_14_PLUS else Keys.num(m), Keys.PEOPLE_DAT, Keys.INJURED)
                else -> listOf(if (m >= 14) Keys.NUM_14_PLUS else Keys.num(m), Keys.INJURED)
            }
        }
        a.floor?.let { f ->
            g += when {
                f == 0 -> listOf(Keys.GROUND)
                f == -1 -> listOf(Keys.BASEMENT)
                f < 0 -> listOf(Keys.basement(minOf(-f, 15)))
                else -> listOf(Keys.ord(minOf(f, 15)), Keys.FLOOR)
            }
        }
        g += listOf(Keys.CORRECT_Q)
        return Utterance(g)
    }

    /** Spec §5.8: "Rescue team acknowledged", then "ETA N minutes" if known, then the instruction clip. */
    fun rescueAck(etaMin: Int?, instruction: Int): Utterance {
        val g = mutableListOf(listOf(Keys.RESCUE_ACK))
        if (etaMin != null) g += listOf(Keys.num(etaMin), Keys.MINUTES)
        if (instruction in 1..8) g += listOf(Keys.instr(instruction))
        return Utterance(g)
    }
}

/** TTS text per key. Native speakers to check wording (they also record the clips with these exact lines). */
object PhraseBook {
    private val hiNums = listOf("शून्य", "एक", "दो", "तीन", "चार", "पांच", "छह", "सात", "आठ", "नौ", "दस", "ग्यारह", "बारह", "तेरह", "चौदह")
    private val taNums = listOf("பூஜ்யம்", "ஒன்று", "இரண்டு", "மூன்று", "நான்கு", "ஐந்து", "ஆறு", "ஏழு", "எட்டு", "ஒன்பது",
        "பத்து", "பதினொன்று", "பன்னிரண்டு", "பதிமூன்று", "பதினான்கு")
    private val hiOrd = listOf("", "पहली", "दूसरी", "तीसरी", "चौथी", "पांचवीं", "छठी", "सातवीं", "आठवीं", "नौवीं", "दसवीं",
        "ग्यारहवीं", "बारहवीं", "तेरहवीं", "चौदहवीं", "पंद्रहवीं")
    private val hiOrdM = listOf("", "पहला", "दूसरा", "तीसरा", "चौथा", "पांचवां", "छठा", "सातवां", "आठवां", "नौवां", "दसवां",
        "ग्यारहवां", "बारहवां", "तेरहवां", "चौदहवां", "पंद्रहवां")
    private val taOrd = listOf("", "முதல்", "இரண்டாவது", "மூன்றாவது", "நான்காவது", "ஐந்தாவது", "ஆறாவது", "ஏழாவது",
        "எட்டாவது", "ஒன்பதாவது", "பத்தாவது", "பதினொன்றாவது", "பன்னிரண்டாவது", "பதிமூன்றாவது", "பதினான்காவது", "பதினைந்தாவது")

    private val hi = mapOf(
        Keys.PROMPT to "मदद बुला रहे हैं। बोलिए, क्या हुआ?",
        Keys.SAY_AGAIN to "फिर से बोलिए।",
        Keys.CORRECT_Q to "सही?",
        Keys.PEOPLE to "लोग",
        Keys.INJURED to "घायल",
        Keys.NO_INJURED to "कोई घायल नहीं",
        Keys.FLOOR to "मंज़िल",
        Keys.GROUND to "ग्राउंड फ्लोर",
        Keys.BASEMENT to "बेसमेंट",
        Keys.NUM_14_PLUS to "चौदह से ज़्यादा",
        Keys.RECEIVED to "संदेश बचाव दल को मिल गया।",
        Keys.RESCUE_ACK to "बचाव दल ने संदेश देख लिया है। मदद आ रही है।",
        Keys.MINUTES to "मिनट में",
        Keys.TRYING_AGAIN to "फिर से कोशिश कर रहे हैं।",
        Keys.BATTERY_LOW to "केस की बैटरी कम है।",
        Keys.NOT_DELIVERED to "संदेश अभी नहीं पहुंचा। आपका केस मदद के लिए बुलाता रहेगा।",
        Keys.PROFILE_SAVED to "प्रोफ़ाइल सेव हो गई।",
        Keys.SMS_SENT to "इंटरनेट नहीं मिला। SMS भेज दिया गया है।",
        Keys.CLOSED to "बचाव दल ने आपका SOS बंद कर दिया है।",
        Keys.SAFE_NOTED to "ठीक है, बचाव दल को बता दिया कि आप सुरक्षित हैं।",
        // Must NOT contain "त्राता रुको": the wake listener would hear the phone cancel itself.
        Keys.COUNTDOWN to "दस सेकंड में मदद बुलाई जाएगी।",
        Keys.CANCELLED to "रोक दिया गया।",
        Keys.instr(1) to "मदद आ रही है। जहां हैं वहीं रहिए।",
        Keys.instr(2) to "बचाव दल की आवाज़ सुनें तो पाइप या दीवार पर ठोकिए।",
        Keys.instr(3) to "नाक और मुंह कपड़े से ढकिए।",
        Keys.instr(4) to "सुरक्षित हो तो ऊपर की मंज़िल या छत पर जाइए।",
        Keys.instr(5) to "खिड़की और कांच से दूर रहिए।",
        Keys.instr(6) to "लिफ्ट का इस्तेमाल मत कीजिए।",
        Keys.instr(7) to "फोन की बैटरी बचाइए। स्क्रीन बंद रखिए।",
        Keys.instr(8) to "बचाव दल की आवाज़ सुनें तो चिल्लाइए या आवाज़ कीजिए।",
    )

    private val ta = mapOf(
        Keys.PROMPT to "சொல்லுங்க, என்ன ஆச்சு?",
        Keys.SAY_AGAIN to "மறுபடியும் சொல்லுங்க.",
        Keys.CORRECT_Q to "சரியா?",
        Keys.PEOPLE to "பேர்",
        Keys.PEOPLE_DAT to "பேருக்கு",
        Keys.ONE_PERSON to "ஒருவர்",
        Keys.ONE_PERSON_DAT to "ஒருவருக்கு",
        Keys.INJURED to "காயம்",
        Keys.NO_INJURED to "யாருக்கும் காயம் இல்லை",
        Keys.FLOOR to "மாடி",
        Keys.GROUND to "தரை தளம்",
        Keys.BASEMENT to "அடித்தளம்",
        Keys.NUM_14_PLUS to "பதினான்குக்கு மேல்",
        Keys.RECEIVED to "உங்கள் செய்தி மீட்புக் குழுவுக்குக் கிடைத்தது.",
        Keys.RESCUE_ACK to "மீட்புக் குழு உறுதி செய்தது. உதவி வருகிறது.",
        Keys.MINUTES to "நிமிடங்களில்",
        Keys.TRYING_AGAIN to "மீண்டும் முயற்சிக்கிறோம்.",
        Keys.BATTERY_LOW to "கேஸ் பேட்டரி குறைவாக உள்ளது.",
        Keys.NOT_DELIVERED to "செய்தி இன்னும் சேரவில்லை. உங்கள் கேஸ் தொடர்ந்து உதவிக்கு அழைக்கும்.",
        Keys.PROFILE_SAVED to "சுயவிவரம் சேமிக்கப்பட்டது.",
        Keys.instr(1) to "உதவி வருகிறது. இருக்கும் இடத்திலேயே இருங்கள்.",
        Keys.instr(2) to "மீட்புக் குழுவின் சத்தம் கேட்டால் குழாய் அல்லது சுவரில் தட்டுங்கள்.",
        Keys.instr(3) to "மூக்கையும் வாயையும் துணியால் மூடுங்கள்.",
        Keys.instr(4) to "பாதுகாப்பாக இருந்தால் மேல் மாடிக்கு அல்லது கூரைக்குச் செல்லுங்கள்.",
        Keys.instr(5) to "ஜன்னல் மற்றும் கண்ணாடியிலிருந்து விலகி இருங்கள்.",
        Keys.instr(6) to "லிஃப்ட் பயன்படுத்த வேண்டாம்.",
        Keys.instr(7) to "போன் பேட்டரியைச் சேமியுங்கள். திரையை அணைத்து வையுங்கள்.",
        Keys.instr(8) to "மீட்புக் குழுவின் சத்தம் கேட்டால் கத்துங்கள் அல்லது சத்தம் எழுப்புங்கள்.",
    )

    fun text(lang: Language, key: String): String {
        val nums = if (lang == Language.HINDI) hiNums else taNums
        val ords = if (lang == Language.HINDI) hiOrd else taOrd
        Regex("^num_(\\d+)$").matchEntire(key)?.let { m ->
            val n = m.groupValues[1].toInt()
            return nums.getOrNull(n) ?: n.toString()
        }
        Regex("^ord_(\\d+)$").matchEntire(key)?.let { m -> return ords.getOrNull(m.groupValues[1].toInt()) ?: m.groupValues[1] }
        Regex("^basement_(\\d+)$").matchEntire(key)?.let { m ->
            val n = m.groupValues[1].toInt()
            return if (lang == Language.HINDI) "${hiOrdM.getOrElse(n) { n.toString() }} बेसमेंट"
            else "${taOrd.getOrElse(n) { n.toString() }} அடித்தளம்"
        }
        return (if (lang == Language.HINDI) hi else ta)[key] ?: key
    }

    private val flagHi = mapOf(
        MedicalFlag.DIABETIC_INSULIN to "शुगर, इंसुलिन", MedicalFlag.CANNOT_WALK to "चल नहीं सकते",
        MedicalFlag.SEVERE_ALLERGY to "गंभीर एलर्जी", MedicalFlag.CARDIAC to "दिल की बीमारी", MedicalFlag.PREGNANT to "गर्भवती",
        MedicalFlag.ELDERLY to "बुज़ुर्ग", MedicalFlag.CHILD to "बच्चा", MedicalFlag.DIALYSIS to "डायलिसिस",
    )
    private val flagTa = mapOf(
        MedicalFlag.DIABETIC_INSULIN to "சர்க்கரை நோய், இன்சுலின்", MedicalFlag.CANNOT_WALK to "நடக்க முடியாது",
        MedicalFlag.SEVERE_ALLERGY to "கடுமையான அலர்ஜி", MedicalFlag.CARDIAC to "இதய நோய்", MedicalFlag.PREGNANT to "கர்ப்பிணி",
        MedicalFlag.ELDERLY to "முதியவர்", MedicalFlag.CHILD to "குழந்தை", MedicalFlag.DIALYSIS to "டயாலிசிஸ்",
    )
    private fun bloodSpoken(lang: Language, b: BloodGroup): String {
        val hi = lang == Language.HINDI
        val letter = when (b) {
            BloodGroup.A_POS, BloodGroup.A_NEG -> if (hi) "ए" else "ஏ"
            BloodGroup.B_POS, BloodGroup.B_NEG -> if (hi) "बी" else "பி"
            BloodGroup.AB_POS, BloodGroup.AB_NEG -> if (hi) "एबी" else "ஏபி"
            BloodGroup.O_POS, BloodGroup.O_NEG -> if (hi) "ओ" else "ஓ"
        }
        val pos = b.label.endsWith("+")
        val sign = if (hi) (if (pos) "पॉज़िटिव" else "नेगेटिव") else (if (pos) "பாசிட்டிவ்" else "நெகட்டிவ்")
        return (if (hi) "ब्लड ग्रुप " else "இரத்த வகை ") + "$letter $sign"
    }

    /** Setup-time spoken confirmation of the voice medical profile (spec §5.7). */
    fun profileText(lang: Language, p: MedicalProfile): String {
        val names = if (lang == Language.HINDI) flagHi else flagTa
        val parts = MedicalFlag.entries.filter { it in p.flags }.map { names.getValue(it) }.toMutableList()
        p.bloodGroup?.let { parts += bloodSpoken(lang, it) }
        if (parts.isEmpty()) parts += if (lang == Language.HINDI) "कोई मेडिकल जानकारी नहीं" else "மருத்துவ தகவல் இல்லை"
        return parts.joinToString(", ") + ". " + text(lang, Keys.PROFILE_SAVED)
    }

    /** Every key a clip recording session needs for [lang] (spec §5.4, ≈70 clips). */
    fun allKeys(lang: Language): List<String> {
        val base = (if (lang == Language.HINDI) hi else ta).keys
        return (0..14).map(Keys::num) + (1..15).map(Keys::ord) + (2..3).map(Keys::basement) + base
    }
}
