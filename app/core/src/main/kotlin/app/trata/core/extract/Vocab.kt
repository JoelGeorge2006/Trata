package app.trata.core.extract

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.Language
import app.trata.core.alert.MedicalFlag
import app.trata.core.text.TextNormalizer

/**
 * Keyword vocabulary per language: spec §5.5 (native script) plus the romanised / code-mixed forms the brief
 * requires ("3 log", "teen log", "moonu per", "ground floor", "teesri manzil") and common English words.
 *
 * Matching rules are in [Term]. Every entry is normalised the same way as transcripts.
 * TO CHECK by the native speakers before M3 is final (spec open item 4).
 */
class Vocab(
    val crisis: List<Pair<CrisisType, Term>>,
    cardinals: Map<String, Int>,
    ordinals: Map<String, Int>,
    val people: List<Pair<Unit, Term>>,
    /** "we" words: a number right after one is the headcount ("हम तीनों", "naanga moonu"). */
    val we: List<Pair<Unit, Term>>,
    val family: List<Pair<String, Term>>,
    val speaker: List<Pair<Unit, Term>>,
    val injury: List<Pair<Unit, Term>>,
    val negation: List<Pair<Unit, Term>>,
    val floorWord: List<Pair<Unit, Term>>,
    val ground: List<Pair<Unit, Term>>,
    val basement: List<Pair<Unit, Term>>,
    val yes: List<Pair<Unit, Term>>,
    val no: List<Pair<Unit, Term>>,
    val critical: List<Pair<Unit, Term>>,
    val waterRising: List<Pair<Unit, Term>>,
    val medical: List<Pair<MedicalFlag, Term>>,
    val bloodLetter: List<Pair<String, Term>>,
    val bloodSign: List<Pair<Boolean, Term>>,
) {
    val cardinals: Map<String, Int> = cardinals.mapKeys { TextNormalizer.normalize(it.key) }
    val ordinals: Map<String, Int> = ordinals.mapKeys { TextNormalizer.normalize(it.key) }

    companion object {
        fun forLanguage(lang: Language): Vocab = when (lang) {
            Language.HINDI -> HINDI
            Language.TAMIL -> TAMIL
        }

        // ---- shared English (code-mixed speech) -------------------------------------------------------------

        private val EN_CRISIS = terms(CrisisType.COLLAPSE, "collapse*", "collapsed", "building*") +
            terms(CrisisType.FLOOD, "flood*") +
            terms(CrisisType.FIRE, "fire*", "smoke") +
            terms(CrisisType.EARTHQUAKE, "earthquake*") +
            terms(CrisisType.LANDSLIDE, "landslide*", "land slide*") +
            terms(CrisisType.TRAPPED, "trapped", "stuck") +
            terms(CrisisType.MEDICAL, "heart attack", "unconscious") +
            terms(CrisisType.CYCLONE, "cyclone*", "storm") +
            terms(CrisisType.STAMPEDE, "stampede*") +
            terms(CrisisType.GAS_LEAK, "gas$", "gas leak*")

        private val EN_CARDINALS = mapOf(
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
            "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
            "fourteen" to 14, "fifteen" to 15, "twenty" to 20,
        )
        private val EN_ORDINALS = mapOf(
            "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6,
            "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10,
        )
        private val EN_FAMILY = terms("mother", "mother", "mom", "mummy") + terms("father", "father", "dad", "papa") +
            terms("child", "child", "children", "kid", "kids", "baby") + terms("son", "son") +
            terms("daughter", "daughter") + terms("wife", "wife") + terms("husband", "husband") +
            terms("brother", "brother") + terms("sister", "sister") +
            terms("grandmother", "grandmother", "grandma") + terms("grandfather", "grandfather", "grandpa")
        private val U = Unit

        // ---- Hindi --------------------------------------------------------------------------------------------

        val HINDI = Vocab(
            crisis = EN_CRISIS +
                terms(CrisisType.COLLAPSE, "गिर गई", "गिर गयी", "गिर गया", "गिर गए", "गिरी", "ढह", "मलबा", "मलबे",
                    "बिल्डिंग", "इमारत", "कोलैप्स", "कोलेप्स", "gir gayi", "gir gai", "gir gaya", "gir gaye", "giri$", "dhah*", "malba*",
                    "malbe*", "imarat*", "bilding*") +
                terms(CrisisType.FLOOD, "बाढ़", "पानी भर", "पानी बढ़", "डूब", "फ्लड", "baadh", "baarh", "paani bhar*", "pani bhar*",
                    "paani badh*", "pani badh*", "doob*", "dub rahe") +
                terms(CrisisType.FIRE, "आग$", "फायर", "जल रहा", "जल रही", "जल रहे", "धुआं", "धुंआ", "aag$", "jal raha*",
                    "jal rahi*", "jal rahe*", "dhuan*", "dhuaan*", "dhuaa$", "dhua$") +
                terms(CrisisType.EARTHQUAKE, "भूकंप", "भूकम्प", "भूचाल", "अर्थक्वेक", "bhukamp*", "bhookamp*", "bhukump*",
                    "bhuchal*", "bhoochal*") +
                terms(CrisisType.LANDSLIDE, "भूस्खलन", "लैंडस्लाइड", "लैंडस्ला", "लैंडसला", "पहाड़ गिर", "पहाड़ खिसक", "मिट्टी धंस", "मिट्टी गिर", "bhuskhalan*",
                    "pahad gir*", "pahaad gir*", "pahar gir*", "pahaar gir*", "mitti dhas*", "mitti dhans*", "mitti gir*") +
                terms(CrisisType.TRAPPED, "फंस", "फसे$", "निकल नहीं", "phans*", "phas*", "fans*", "fasa$", "fase$",
                    "fasi$", "nikal nahi*") +
                terms(CrisisType.MEDICAL, "दिल का दौरा", "बेहोश", "सांस नहीं", "हार्ट अटैक", "dil ka daura", "behosh*",
                    "saans nahi*", "sans nahi*") +
                terms(CrisisType.CYCLONE, "तूफान", "तूफ़ान", "चक्रवात", "आंधी", "toofan*", "tufan*", "toofaan*",
                    "chakravat*", "aandhi*") +
                terms(CrisisType.STAMPEDE, "भगदड़", "bhagdad*", "bhagdar*") +
                terms(CrisisType.GAS_LEAK, "गैस", "बदबू", "gais$", "badbu*", "badboo*"),
            cardinals = EN_CARDINALS + mapOf(
                "एक" to 1, "दो" to 2, "तीन" to 3, "चार" to 4, "पांच" to 5, "पाँच" to 5, "छह" to 6, "छः" to 6, "छे" to 6,
                "सात" to 7, "आठ" to 8, "नौ" to 9, "दस" to 10, "ग्यारह" to 11, "बारह" to 12, "तेरह" to 13,
                "चौदह" to 14, "पंद्रह" to 15, "बीस" to 20, "तीनों" to 3, "दोनों" to 2, "चारों" to 4,
                "ek" to 1, "do" to 2, "teen" to 3, "tin" to 3, "char" to 4, "chaar" to 4, "paanch" to 5, "panch" to 5,
                "chhe" to 6, "chhah" to 6, "chah" to 6, "che" to 6, "saat" to 7, "aath" to 8, "aat" to 8, "nau" to 9,
                "das" to 10, "dus" to 10, "gyarah" to 11, "gyaarah" to 11, "barah" to 12, "baarah" to 12,
                "terah" to 13, "chaudah" to 14, "pandrah" to 15, "bees" to 20, "teeno" to 3, "teenon" to 3,
                "dono" to 2, "donon" to 2,
            ),
            ordinals = EN_ORDINALS + mapOf(
                "पहली" to 1, "पहला" to 1, "पहले" to 1, "दूसरी" to 2, "दूसरा" to 2, "दूसरे" to 2, "तीसरी" to 3,
                "तीसरा" to 3, "तीसरे" to 3, "चौथी" to 4, "चौथा" to 4, "चौथे" to 4, "पांचवीं" to 5, "पांचवी" to 5,
                "पांचवा" to 5, "पांचवें" to 5, "छठी" to 6, "छठा" to 6, "छठे" to 6, "सातवीं" to 7, "सातवी" to 7,
                "सातवा" to 7, "आठवीं" to 8, "आठवी" to 8, "आठवा" to 8, "नौवीं" to 9, "नौवी" to 9, "दसवीं" to 10,
                "दसवी" to 10,
                "फर्स्ट" to 1, "सेकंड" to 2, "सेकेंड" to 2, "थर्ड" to 3, "फोर्थ" to 4, "फिफ्थ" to 5,
                "pehli" to 1, "pahli" to 1, "pehla" to 1, "pahla" to 1, "pehle" to 1, "doosri" to 2, "dusri" to 2,
                "doosra" to 2, "dusra" to 2, "doosre" to 2, "dusre" to 2, "teesri" to 3, "tisri" to 3,
                "teesra" to 3, "tisra" to 3, "teesre" to 3, "tisre" to 3, "chauthi" to 4, "chautha" to 4,
                "chauthe" to 4, "paanchvi" to 5, "panchvi" to 5, "paanchvin" to 5, "paanchva" to 5, "chhathi" to 6,
                "chhatha" to 6, "saatvi" to 7, "satvi" to 7, "aathvi" to 8, "athvi" to 8, "nauvi" to 9, "dasvi" to 10,
            ),
            we = terms(U, "हम$", "hum$", "ham$", "we$"),
            people = terms(U, "लोग", "जन$", "आदमी", "व्यक्ति", "log$", "logo$", "logon$", "logg$", "jan$", "aadmi",
                "admi", "vyakti", "people", "persons", "person", "members", "member"),
            family = EN_FAMILY +
                terms("mother", "मां$", "मम्मी", "माता", "अम्मी", "अम्मा", "maa$", "maan$", "mummy", "mummi", "mammi",
                    "mata$", "mataji", "ammi", "amma") +
                terms("father", "पापा", "पिता", "अब्बू", "papa$", "pita$", "pitaji", "abbu") +
                terms("child", "बच्च", "बेबी", "baccha*", "bachcha*", "bacha$", "bacche*", "bachche*", "bachchi*",
                    "bacchi*", "bachon", "bachchon", "bachho*") +
                terms("son", "बेटा$", "बेटे$", "beta$", "bete$") +
                terms("daughter", "बेटी", "beti*") +
                terms("grandmother", "दादी", "नानी", "dadi$", "daadi$", "nani$", "naani$") +
                terms("grandfather", "दादा$", "नाना$", "dada$", "daada$", "nana$", "naana$") +
                terms("wife", "पत्नी", "बीवी", "patni", "biwi", "bivi") +
                terms("husband", "पति$", "शौहर", "pati$", "shauhar") +
                terms("brother", "भाई", "भैया", "bhai$", "bhaiya", "bhaiyya") +
                terms("sister", "बहन", "दीदी", "behen", "bahan", "behan", "didi"),
            speaker = terms(U, "मुझे", "मुझको", "मैं$", "mujhe", "mujhko", "main$", "mai$"),
            injury = terms(U, "घायल", "चोट", "जख्मी", "ज़ख़्मी", "खून", "हड्डी टूट", "बेहोश", "ghayal*", "ghayel*",
                "ghaayal*", "ghayl", "chot$", "chotein", "zakhmi", "jakhmi", "khoon", "khun$", "haddi toot*",
                "haddi tut*", "behosh*", "injured", "injury", "hurt", "bleeding", "fracture"),
            negation = terms(U, "नहीं", "नही$", "ना$", "न$", "nahi*", "nai$", "na$", "no$", "not$"),
            floorWord = terms(U, "मंजिल", "मंज़िल", "माला$", "माले$", "फ्लोर", "manzil*", "manjil*", "mazil*",
                "maala$", "mala$", "maale$", "floor*", "flor$", "storey"),
            ground = terms(U, "ग्राउंड", "भूतल", "ground*", "graund*"),
            basement = terms(U, "बेसमेंट", "बेसमेन्ट", "तहखाना", "तहखाने", "basement*", "tehkhana*", "tahkhana*", "tehkhane"),
            yes = terms(U, "हां", "हा$", "जी$", "सही", "ठीक", "haan*", "han$", "ha$", "haa$", "ji$", "jee$", "sahi",
                "theek", "thik", "yes", "yeah", "yep", "ok", "okay", "correct", "right"),
            no = terms(U, "नहीं", "नही$", "ना$", "गलत", "nahi*", "nai$", "na$", "naa$", "galat*", "no$", "nope",
                "wrong"),
            critical = terms(U, "बेहोश", "सांस नहीं", "बहुत खून", "behosh*", "saans nahi*", "sans nahi*",
                "bahut khoon", "bahut khun", "unconscious", "not breathing"),
            waterRising = terms(U, "पानी बढ़", "paani badh*", "pani badh*", "paani upar*", "water rising"),
            medical = terms(MedicalFlag.DIABETIC_INSULIN, "शुगर", "डायबिटीज", "डायबिटीज़", "मधुमेह", "इंसुलिन",
                "इन्सुलिन", "sugar", "diabetes", "diabetic", "insulin") +
                terms(MedicalFlag.CANNOT_WALK, "चल नहीं", "चल नही", "व्हीलचेयर", "chal nahi*", "wheelchair",
                    "cannot walk", "can't walk") +
                terms(MedicalFlag.SEVERE_ALLERGY, "एलर्जी", "allergy", "allergic", "elarji") +
                terms(MedicalFlag.CARDIAC, "दिल की बीमारी", "दिल का मरीज", "हार्ट", "पेसमेकर", "heart", "pacemaker",
                    "dil ki bimari", "dil ka mareez") +
                terms(MedicalFlag.PREGNANT, "गर्भवती", "प्रेग्नेंट", "प्रेगनेंट", "pregnant", "garbhvati") +
                terms(MedicalFlag.ELDERLY, "बुजुर्ग", "बूढ़ा", "बूढ़ी", "बूढे", "elderly", "senior citizen", "buzurg",
                    "budha", "boodha", "budhi") +
                terms(MedicalFlag.CHILD, "बच्चा", "बच्ची", "child", "baccha", "bachcha") +
                terms(MedicalFlag.DIALYSIS, "डायलिसिस", "किडनी", "dialysis", "kidney"),
            bloodLetter = terms("AB", "एबी", "ए बी", "ab", "a b") + terms("A", "ए$", "a$") + terms("B", "बी$", "b$") +
                terms("O", "ओ$", "o$"),
            bloodSign = terms(true, "पॉजिटिव", "पॉज़िटिव", "पोजिटिव", "पॉजीटिव", "पॉसिटिव", "positive", "pos$",
                "plus", "positiv*") +
                terms(false, "नेगेटिव", "नेगटिव", "negative", "neg$", "minus", "negativ*"),
        )

        // ---- Tamil --------------------------------------------------------------------------------------------

        val TAMIL = Vocab(
            crisis = EN_CRISIS +
                terms(CrisisType.COLLAPSE, "இடிந்து", "இடிஞ்சு", "இடிஞ்சிடுச்சு", "இடிஞ்ச", "இடிந்த", "விழுந்துச்சு",
                    "விழுந்த", "கட்டிடம்", "கட்டிட", "பில்டிங்", "idinj*", "idind*", "idinth*", "vizhund*", "vizhunth*",
                    "vilund*", "kattidam*") +
                terms(CrisisType.FLOOD, "வெள்ளம்", "தண்ணி", "தண்ணீர்", "மூழ்கி", "vellam*", "thanni*", "thanneer*",
                    "moozhg*", "moozhk*") +
                terms(CrisisType.FIRE, "தீ$", "தீப்பிடி", "நெருப்பு", "புகை", "thee$", "thee pidi*", "theepidi*", "theeppidi*", "theppidi*",
                    "neruppu*", "pugai*") +
                terms(CrisisType.EARTHQUAKE, "நிலநடுக்கம்", "நில நடுக்கம்", "nilanadukkam*", "nila nadukkam*") +
                terms(CrisisType.LANDSLIDE, "நிலச்சரிவு", "மண் சரிவு", "மண்சரிவு", "லேண்ட்ஸ்லைடு", "nilacharivu*", "nila sarivu*",
                    "mann sarivu*", "man sarivu*", "mansarivu*") +
                terms(CrisisType.TRAPPED, "மாட்டி", "சிக்கி", "maatti*", "matti*", "sikki*") +
                terms(CrisisType.MEDICAL, "மாரடைப்பு", "மயக்கம்", "மூச்சு இல்ல", "maaradaippu*", "maradaippu*",
                    "mayakkam*", "moochu illa*") +
                terms(CrisisType.CYCLONE, "புயல்", "சூறாவளி", "puyal*", "sooravali*", "suravali*") +
                terms(CrisisType.STAMPEDE, "நெரிசல்", "கூட்ட நெரிசல்", "nerisal*") +
                terms(CrisisType.GAS_LEAK, "கேஸ்", "வாயு கசிவு", "vaayu kasivu*", "vayu kasivu*"),
            cardinals = EN_CARDINALS + mapOf(
                "ஒன்று" to 1, "ஒன்னு" to 1, "ஒரு" to 1, "ஒருத்தர்" to 1, "ஒருவர்" to 1, "இரண்டு" to 2, "ரெண்டு" to 2,
                "மூன்று" to 3, "மூணு" to 3, "நான்கு" to 4, "நாலு" to 4, "ஐந்து" to 5, "அஞ்சு" to 5, "ஆறு" to 6,
                "ஏழு" to 7, "எட்டு" to 8, "ஒன்பது" to 9, "பத்து" to 10, "பதினொன்று" to 11, "பன்னிரண்டு" to 12,
                "பதிமூன்று" to 13, "பதினான்கு" to 14, "பதினைந்து" to 15, "இருபது" to 20,
                "onnu" to 1, "ondru" to 1, "oru" to 1, "oruthar" to 1, "oruvar" to 1, "rendu" to 2, "irandu" to 2,
                "randu" to 2, "moonu" to 3, "munu" to 3, "moondru" to 3, "moonru" to 3, "naalu" to 4, "nalu" to 4,
                "naangu" to 4, "anju" to 5, "ainthu" to 5, "aindhu" to 5, "aaru" to 6, "ezhu" to 7, "yezhu" to 7,
                "ettu" to 8, "onbathu" to 9, "ombathu" to 9, "pathu" to 10, "padhu" to 10,
            ),
            ordinals = EN_ORDINALS + mapOf(
                "முதல்" to 1, "முதலாவது" to 1, "முதலாம்" to 1, "இரண்டாவது" to 2, "ரெண்டாவது" to 2, "இரண்டாம்" to 2,
                "ரெண்டாம்" to 2, "மூன்றாவது" to 3, "மூணாவது" to 3, "மூன்றாம்" to 3, "மூணாம்" to 3, "நான்காவது" to 4,
                "நாலாவது" to 4, "நான்காம்" to 4, "நாலாம்" to 4, "ஐந்தாவது" to 5, "அஞ்சாவது" to 5, "ஐந்தாம்" to 5,
                "ஆறாவது" to 6, "ஆறாம்" to 6, "ஏழாவது" to 7, "ஏழாம்" to 7, "எட்டாவது" to 8, "எட்டாம்" to 8,
                "ஒன்பதாவது" to 9, "பத்தாவது" to 10, "பத்தாம்" to 10,
                "ஃபர்ஸ்ட்" to 1, "செகண்ட்" to 2, "தேர்ட்" to 3, "தர்ட்" to 3, "ஃபோர்த்" to 4, "ஃபிஃப்த்" to 5,
                "mudhal" to 1, "muthal" to 1, "mudhalaavathu" to 1, "rendaavathu" to 2, "rendavathu" to 2,
                "irandaavathu" to 2, "randaavathu" to 2, "rendaam" to 2, "moonaavathu" to 3, "moonavathu" to 3,
                "moondraavathu" to 3, "munavathu" to 3, "moonaam" to 3, "naalaavathu" to 4, "nalavathu" to 4,
                "naangaavathu" to 4, "anjaavathu" to 5, "ainthaavathu" to 5, "aaraavathu" to 6, "ezhaavathu" to 7,
                "ettaavathu" to 8, "onbathaavathu" to 9, "pathaavathu" to 10,
            ),
            we = terms(U, "நாங்க", "நாங்கள்", "நாம", "naanga*", "naangal*", "naama$", "we$"),
            people = terms(U, "பேர்", "பேரு", "நபர்", "ஆள்", "ஆட்கள்", "ஒருத்தர்", "ஒருவர்", "per$", "peru$",
                "perum$", "perukku$", "paer$", "nabar*", "aalu$", "aal$", "aatkal*", "oruthar", "oruvar",
                "people", "persons", "person", "members"),
            family = EN_FAMILY +
                terms("mother", "அம்மா", "amma*") +
                terms("father", "அப்பா", "appa$", "appaa*", "appav*", "appak*") +
                terms("child", "குழந்தை", "kuzhandh*", "kuzhanth*", "kozhandh*", "kolandh*") +
                terms("son", "பையன்", "மகன்", "paiyan*", "magan*", "makan*") +
                terms("daughter", "பொண்ணு", "மகள்", "ponnu*", "magal*", "makal*") +
                terms("grandmother", "பாட்டி", "paati*", "patti*") +
                terms("grandfather", "தாத்தா", "thatha*", "thaatha*") +
                terms("wife", "மனைவி", "manaivi*") +
                terms("husband", "கணவர்", "கணவன்", "kanavar*", "kanavan*") +
                terms("brother", "அண்ணா", "அண்ணன்", "தம்பி", "annan*", "anna$", "annaa*", "thambi*") +
                terms("sister", "அக்கா", "தங்கை", "தங்கச்சி", "akka*", "thangai*", "thangach*"),
            speaker = terms(U, "எனக்கு", "நான்", "enakku", "enaku", "naan$"),
            injury = terms(U, "காயம்", "அடிபட்ட", "அடிபட்டு", "அடி பட்ட", "ரத்தம்", "இரத்தம்", "எலும்பு முறி",
                "மயக்கம்", "kaayam*", "kayam*", "adipatt*", "adi patt*", "raththam*", "ratham*", "rattham*",
                "elumbu muri*", "mayakkam*", "injured", "injury", "hurt", "bleeding", "fracture"),
            negation = terms(U, "இல்லை", "இல்ல", "illai*", "illa$", "illae", "ille", "no$", "not$"),
            floorWord = terms(U, "மாடி", "தளம்", "தளத்", "ஃப்ளோர்", "ப்ளோர்", "புளோர்", "maadi*", "madi$",
                "madila", "thalam*", "thalath*", "floor*"),
            ground = terms(U, "தரை தளம்", "தரைத்தள", "கிரவுண்ட்", "tharai thalam*", "tharaithalam*", "ground*"),
            basement = terms(U, "அடித்தளம்", "அடித்தள", "பேசமெண்ட", "பேசுமென்ட", "பேஸ்மென்ட்", "பேஸ்மெண்ட்", "adithalam*", "adi thalam*", "basement*"),
            yes = terms(U, "ஆமா", "ஆம்$", "சரி", "aama*", "aamaa*", "aamam", "sari$", "seri$", "aam$", "yes",
                "yeah", "ok", "okay", "correct", "right"),
            no = terms(U, "இல்லை", "இல்ல", "வேண்டாம்", "தப்பு", "சரியில்ல", "illai*", "illa$", "illae", "ille",
                "vendaam*", "vendam*", "thappu*", "no$", "nope", "wrong"),
            critical = terms(U, "மயக்கம்", "மூச்சு இல்ல", "நிறைய ரத்த", "நிறைய இரத்த", "mayakkam*", "moochu illa*",
                "niraiya rath*", "niraya rath*", "unconscious", "not breathing"),
            waterRising = terms(U, "தண்ணி ஏறு", "தண்ணீர் ஏறு", "thanni eru*", "thanni yeru*", "water rising"),
            medical = terms(MedicalFlag.DIABETIC_INSULIN, "சுகர்", "சர்க்கரை", "நீரிழிவு", "இன்சுலின்", "sugar",
                "sakkarai*", "sarkarai*", "diabetes", "diabetic", "insulin") +
                terms(MedicalFlag.CANNOT_WALK, "நடக்க முடியா", "நடக்க முடியல", "வீல்சேர்", "nadakka mudiya*",
                    "wheelchair", "cannot walk", "can't walk") +
                terms(MedicalFlag.SEVERE_ALLERGY, "அலர்ஜி", "ஒவ்வாமை", "allergy", "allergic", "alarji") +
                terms(MedicalFlag.CARDIAC, "இதய நோய்", "இதயம்", "ஹார்ட்", "heart", "pacemaker", "idhaya*") +
                terms(MedicalFlag.PREGNANT, "கர்ப்ப", "பிரக்னன்ட்", "pregnant", "karppam*", "karbam*") +
                terms(MedicalFlag.ELDERLY, "வயசான", "முதியவர்", "elderly", "senior citizen", "vayasaana*") +
                terms(MedicalFlag.CHILD, "குழந்தை", "சிறுவன்", "சிறுமி", "child", "kuzhandhai*") +
                terms(MedicalFlag.DIALYSIS, "டயாலிசிஸ்", "கிட்னி", "dialysis", "kidney"),
            bloodLetter = terms("AB", "ஏபி", "ஏ பி", "ab", "a b") + terms("A", "ஏ$", "a$") + terms("B", "பி$", "b$") +
                terms("O", "ஓ$", "o$"),
            bloodSign = terms(true, "பாசிட்டிவ்", "பாசிடிவ்", "பாஸிட்டிவ்", "பாசிட்டீவ்", "positive", "pos$", "plus",
                "positiv*") +
                terms(false, "நெகட்டிவ்", "நெகடிவ்", "negative", "neg$", "minus", "negativ*"),
        )

        fun bloodGroupOf(letter: String, positive: Boolean): BloodGroup = when (letter) {
            "A" -> if (positive) BloodGroup.A_POS else BloodGroup.A_NEG
            "B" -> if (positive) BloodGroup.B_POS else BloodGroup.B_NEG
            "AB" -> if (positive) BloodGroup.AB_POS else BloodGroup.AB_NEG
            else -> if (positive) BloodGroup.O_POS else BloodGroup.O_NEG
        }
    }
}
