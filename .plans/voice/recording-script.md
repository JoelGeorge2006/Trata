# Trata voice recording script (Hindi and Tamil speakers)

**Record Session A only (~20 min per speaker).** Session B is **deferred**: the phone reads back with Android text-to-speech for now. Keep the Session B tables for later. Each speaker records **only their own language**.

## How to record

| | Session A: test and backup clips (do first, needed by hour 7) | Session B: phone voice clips (needed by hour 16) |
|---|---|---|
| Device | **The CMF Phone 2 Pro** (the demo phone). Use the lavalier mic if you have it, else hold the phone 20–30 cm from your mouth | Any good mic or phone, in the **quietest** room available |
| Voice | Natural and slightly urgent, like a real emergency. Don't act or shout | **Calm, clear, reassuring.** This is the phone talking *to* a victim |
| Speed | Normal speaking speed | A little slower than normal |
| Takes | As listed per section | 1 good take per line (redo it if you stumble) |

**For every file:**
- **One file per line.** Leave about ½ second of silence before and after.
- **Use the file names exactly as given.** The app finds clips by name.
- WAV is best, but M4A from a recorder app is fine (we convert).
- If a line sounds unnatural in your language, **change the wording but keep the meaning**, and write the new wording next to the file name in a note.
- Don't say the file name aloud.

**Deliver:** one folder per language, `hi/` or `ta/`, with the subfolders below, zipped, sent by AirDrop or Drive, plus the note of any wording changes.

---

## Session A: test and backup clips (~20 min)

### A1. Test sentences: 3 takes each

Two takes in a quiet room, plus one take with people chatting in the background (to imitate the hackathon hall).
File names: `gate/H0_quiet_1`, `gate/H0_quiet_2`, `gate/H0_noisy_1`, and so on.

**Hindi (`hi/gate/`)**

| ID | Say |
|---|---|
| H0 | बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल। |
| H1 | बचाओ, घर में पानी भर गया, हम पाँच लोग हैं, कोई घायल नहीं, ग्राउंड फ्लोर। |
| H2 | मदद करो! आग लगी है, दो लोग हैं, पापा को चोट लगी है, दूसरी मंज़िल। |
| H3 | पहाड़ गिर गया, लैंडस्लाइड हुआ, हम चार लोग हैं, दो लोग घायल हैं। |
| H4 | बिल्डिंग कोलैप्स हो गई, मैं और मेरी बेटी बेसमेंट में फँसे हैं, बेटी को चोट लगी। |
| H5 | हेल्प! थर्ड फ्लोर पे आग लगी, छह लोग हैं। |

**Tamil (`ta/gate/`)**

| ID | Say |
|---|---|
| T0 | காப்பாத்துங்க! பில்டிங் இடிஞ்சிடுச்சு, நாங்க மூணு பேரு இருக்கோம், அம்மாக்கு காயம், மூணாவது மாடி. |
| T1 | காப்பாத்துங்க, வீட்டுக்குள்ள தண்ணி வருது, நாங்க அஞ்சு பேரு, யாருக்கும் காயம் இல்ல, கிரவுண்ட் ஃப்ளோர். |
| T2 | உதவி! தீ பிடிச்சிடுச்சு, ரெண்டு பேரு இருக்கோம், அப்பாவுக்கு அடிபட்டுடுச்சு, ரெண்டாவது மாடி. |
| T3 | மண் சரிவு ஆயிடுச்சு, நாங்க நாலு பேரு, ரெண்டு பேருக்கு காயம். |
| T4 | பில்டிங் விழுந்துடுச்சு, நானும் என் மகளும் பேஸ்மென்ட்ல மாட்டிக்கிட்டோம், மகளுக்கு காயம். |
| T5 | ஹெல்ப்! தேர்ட் ஃப்ளோர்ல நெருப்பு, ஆறு பேர் இருக்கோம். |

### A2. Yes and no: 3 takes each, quiet room

`yesno/yes_1`…`yes_3`, `yesno/no_1`…`no_3`

| | Hindi | Tamil |
|---|---|---|
| yes | हाँ | ஆமா |
| no | नहीं | இல்ல |

### A3. Golden clip: 5 takes, quiet room, best quality

`golden/golden_1`…`golden_5`. Say **H0** (Hindi) or **T0** (Tamil) from A1. This is the on-stage backup if live speech recognition fails, so make it clear and natural with no stumbles.

---

## Session B: phone voice clips (~45–60 min, 85 lines). DEFERRED: do not record yet

Folder: `hi/clips/` or `ta/clips/`. One take per line, with a calm voice.

### B1. Number of people (15)

| File | Hindi | Tamil |
|---|---|---|
| people_01 | एक व्यक्ति | ஒருத்தர் |
| people_02 | दो लोग | ரெண்டு பேர் |
| people_03 | तीन लोग | மூணு பேர் |
| people_04 | चार लोग | நாலு பேர் |
| people_05 | पाँच लोग | அஞ்சு பேர் |
| people_06 | छह लोग | ஆறு பேர் |
| people_07 | सात लोग | ஏழு பேர் |
| people_08 | आठ लोग | எட்டு பேர் |
| people_09 | नौ लोग | ஒன்பது பேர் |
| people_10 | दस लोग | பத்து பேர் |
| people_11 | ग्यारह लोग | பதினொரு பேர் |
| people_12 | बारह लोग | பன்னெண்டு பேர் |
| people_13 | तेरह लोग | பதிமூணு பேர் |
| people_14 | चौदह लोग | பதினாலு பேர் |
| people_14plus | चौदह से ज़्यादा लोग | பதினாலு பேருக்கு மேல |

### B2. Number injured (16)

| File | Hindi | Tamil |
|---|---|---|
| injured_00 | कोई घायल नहीं | யாருக்கும் காயம் இல்ல |
| injured_01 | एक घायल | ஒருத்தருக்கு காயம் |
| injured_02 | दो घायल | ரெண்டு பேருக்கு காயம் |
| injured_03 | तीन घायल | மூணு பேருக்கு காயம் |
| injured_04 | चार घायल | நாலு பேருக்கு காயம் |
| injured_05 | पाँच घायल | அஞ்சு பேருக்கு காயம் |
| injured_06 | छह घायल | ஆறு பேருக்கு காயம் |
| injured_07 | सात घायल | ஏழு பேருக்கு காயம் |
| injured_08 | आठ घायल | எட்டு பேருக்கு காயம் |
| injured_09 | नौ घायल | ஒன்பது பேருக்கு காயம் |
| injured_10 | दस घायल | பத்து பேருக்கு காயம் |
| injured_11 | ग्यारह घायल | பதினொரு பேருக்கு காயம் |
| injured_12 | बारह घायल | பன்னெண்டு பேருக்கு காயம் |
| injured_13 | तेरह घायल | பதிமூணு பேருக்கு காயம் |
| injured_14 | चौदह घायल | பதினாலு பேருக்கு காயம் |
| injured_14plus | चौदह से ज़्यादा घायल | பதினாலு பேருக்கு மேல காயம் |

### B3. Floor (18)

| File | Hindi | Tamil |
|---|---|---|
| floor_m2 | दूसरा बेसमेंट | ரெண்டாவது பேஸ்மென்ட் |
| floor_m1 | बेसमेंट | பேஸ்மென்ட் |
| floor_00 | ग्राउंड फ्लोर | கிரவுண்ட் ஃப்ளோர் |
| floor_01 | पहली मंज़िल | முதல் மாடி |
| floor_02 | दूसरी मंज़िल | ரெண்டாவது மாடி |
| floor_03 | तीसरी मंज़िल | மூணாவது மாடி |
| floor_04 | चौथी मंज़िल | நாலாவது மாடி |
| floor_05 | पाँचवीं मंज़िल | அஞ்சாவது மாடி |
| floor_06 | छठी मंज़िल | ஆறாவது மாடி |
| floor_07 | सातवीं मंज़िल | ஏழாவது மாடி |
| floor_08 | आठवीं मंज़िल | எட்டாவது மாடி |
| floor_09 | नौवीं मंज़िल | ஒன்பதாவது மாடி |
| floor_10 | दसवीं मंज़िल | பத்தாவது மாடி |
| floor_11 | ग्यारहवीं मंज़िल | பதினொண்ணாவது மாடி |
| floor_12 | बारहवीं मंज़िल | பன்னெண்டாவது மாடி |
| floor_13 | तेरहवीं मंज़िल | பதிமூணாவது மாடி |
| floor_14 | चौदहवीं मंज़िल | பதினாலாவது மாடி |
| floor_15 | पंद्रहवीं मंज़िल | பதினஞ்சாவது மாடி |

### B4. Crisis type (11)

| File | Hindi | Tamil |
|---|---|---|
| crisis_01 | इमारत गिर गई | கட்டிடம் இடிஞ்சிடுச்சு |
| crisis_02 | बाढ़ | வெள்ளம் |
| crisis_03 | आग | தீ விபத்து |
| crisis_04 | भूकंप | நிலநடுக்கம் |
| crisis_05 | भूस्खलन | நிலச்சரிவு |
| crisis_06 | फँसे हुए हैं | மாட்டிக்கிட்டிருக்கீங்க |
| crisis_07 | मेडिकल इमरजेंसी | மருத்துவ அவசரம் |
| crisis_08 | तूफ़ान | புயல் |
| crisis_09 | भगदड़ | கூட்ட நெரிசல் |
| crisis_10 | गैस लीक | கேஸ் கசிவு |
| crisis_15 | दूसरी आपात स्थिति | வேற அவசர நிலை |

### B5. Conversation (4)

| File | Hindi | Tamil |
|---|---|---|
| prompt_listen | बोलिए, क्या हुआ? | சொல்லுங்க, என்ன ஆச்சு? |
| confirm_q | सही? | சரியா? |
| say_again | कृपया फिर से बोलिए। | தயவுசெய்து மறுபடியும் சொல்லுங்க. |
| confirmed_ok | ठीक है, आपकी जानकारी भेज दी गई है। | சரி, உங்க தகவல் அனுப்பப்பட்டுடுச்சு. |

### B6. Status (5)

| File | Hindi | Tamil |
|---|---|---|
| status_received | आपका संदेश बचाव दल तक पहुँच गया है। | உங்க செய்தி மீட்புக் குழுவுக்கு கிடைச்சிடுச்சு. |
| status_rescue_ack | बचाव दल ने आपकी जानकारी स्वीकार कर ली है। | மீட்புக் குழு உங்க தகவலை ஏத்துக்கிட்டாங்க. |
| status_trying_again | फिर से कोशिश कर रहे हैं। | மறுபடியும் முயற்சி பண்றோம். |
| status_not_delivered | संदेश अभी नहीं पहुँचा। आपका केस मदद के लिए बुलाता रहेगा। | செய்தி இன்னும் போய் சேரல. உங்க கேஸ் தொடர்ந்து உதவிக்கு அழைச்சுட்டே இருக்கும். |
| status_battery_low | केस की बैटरी कम है। | கேஸ் பேட்டரி குறைவா இருக்கு. |

### B7. Rescue arrival time (8)

| File | Hindi | Tamil |
|---|---|---|
| eta_05 | लगभग पाँच मिनट में पहुँचेंगे। | சுமார் அஞ்சு நிமிஷத்துல வந்துடுவாங்க. |
| eta_10 | लगभग दस मिनट में पहुँचेंगे। | சுமார் பத்து நிமிஷத்துல வந்துடுவாங்க. |
| eta_15 | लगभग पंद्रह मिनट में पहुँचेंगे। | சுமார் பதினஞ்சு நிமிஷத்துல வந்துடுவாங்க. |
| eta_20 | लगभग बीस मिनट में पहुँचेंगे। | சுமார் இருபது நிமிஷத்துல வந்துடுவாங்க. |
| eta_30 | लगभग आधे घंटे में पहुँचेंगे। | சுமார் அரை மணி நேரத்துல வந்துடுவாங்க. |
| eta_45 | लगभग पैंतालीस मिनट में पहुँचेंगे। | சுமார் நாப்பத்தஞ்சு நிமிஷத்துல வந்துடுவாங்க. |
| eta_60 | लगभग एक घंटे में पहुँचेंगे। | சுமார் ஒரு மணி நேரத்துல வந்துடுவாங்க. |
| eta_60plus | एक घंटे से ज़्यादा लग सकता है। | ஒரு மணி நேரத்துக்கு மேல ஆகலாம். |

### B8. Rescue instructions (8)

| File | Hindi | Tamil |
|---|---|---|
| instr_1 | मदद आ रही है। जहाँ हैं वहीं रहिए। | உதவி வந்துட்டு இருக்கு. இருக்கிற இடத்துலயே இருங்க. |
| instr_2 | बचाव दल की आवाज़ सुनें तो पाइप या दीवार पर ठोकिए। | மீட்புக் குழு சத்தம் கேட்டா, பைப்பையோ சுவரையோ தட்டுங்க. |
| instr_3 | नाक और मुँह कपड़े से ढक लीजिए। | மூக்கையும் வாயையும் துணியால மூடிக்கோங்க. |
| instr_4 | अगर सुरक्षित हो तो ऊपर वाली मंज़िल या छत पर जाइए। | பாதுகாப்பா இருந்தா, மேல் மாடிக்கோ மொட்டை மாடிக்கோ போங்க. |
| instr_5 | खिड़कियों और काँच से दूर रहिए। | ஜன்னல், கண்ணாடி பக்கத்துல இருந்து தள்ளி இருங்க. |
| instr_6 | लिफ़्ट का इस्तेमाल मत कीजिए। | லிஃப்ட் பயன்படுத்தாதீங்க. |
| instr_7 | फ़ोन की बैटरी बचाइए। स्क्रीन बंद रखिए। | ஃபோன் பேட்டரியை சேமிங்க. ஸ்கிரீனை அணைச்சு வைங்க. |
| instr_8 | बचाव दल की आवाज़ सुनें तो ज़ोर से आवाज़ कीजिए। | மீட்புக் குழு சத்தம் கேட்டா, சத்தமா கத்துங்க. |

---

## For the app agent (not for the speakers)

- **Read-back** = `crisis_NN`? (optional) → `people_NN` → `injured_NN` → `floor_XX` → `confirm_q`. Unknown fields are skipped.
- People and injured counts are recorded **as whole phrases**, so there's no number + "log" concatenation and the grammar stays correct. Floors −3…−15 have no clip and fall back to TTS.
- **ETA:** round `eta_min` **up** to the next bucket (5, 10, 15, 20, 30, 45, 60). Above 60 → `eta_60plus`. `eta_min = 0` → play `instr_1` only. Unknown → play nothing.
- Wording changes from the speakers' notes win over this file. Update the tables when the recordings arrive.
