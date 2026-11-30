"""Turn stored victim rows into dashboard view models and spoken phrases (EN + HI).

Pure functions only: everything takes ``now`` explicitly so tests are deterministic.
Unknown values (``None``) are always shown as "?", never as 0.
"""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional, Tuple

import trata_packet as tp

SIGNAL_LOST_S = 600.0  # spec section 7: no packet for more than 10 min

MED_INSULIN, MED_CANNOT_WALK, MED_ALLERGY = 0b100, 0b010, 0b001

URGENCY = {
    0: ("Unknown", "अज्ञात"),
    1: ("Low", "कम"),
    2: ("High", "उच्च"),
    3: ("Critical", "गंभीर"),
}

BLOOD = {1: "A+", 2: "A−", 3: "B+", 4: "B−", 5: "AB+", 6: "AB−", 7: "O+", 8: "O−"}
AGE = {1: ("Child", "बच्चा"), 2: ("Teen", "किशोर"), 4: ("Elder", "बुज़ुर्ग")}  # adult is not shown
ALLERGEN = {
    1: ("penicillin", "पेनिसिलिन"), 2: ("sulfa drugs", "सल्फ़ा दवाएँ"), 3: ("nuts", "मेवे"),
    4: ("insect sting", "कीड़े का डंक"), 5: ("latex", "लेटेक्स"), 6: ("other drug", "अन्य दवा"),
    255: ("other", "अन्य"),
}
FLAG_TEXT = [  # (flag, en, hi); diabetic / insulin are handled together
    (tp.MedFlag.CANNOT_WALK, "Cannot walk", "चल नहीं सकते"),
    (tp.MedFlag.SEVERE_ALLERGY, "Severe allergy", "गंभीर एलर्जी"),
    (tp.MedFlag.CARDIAC, "Cardiac", "हृदय रोग"),
    (tp.MedFlag.PREGNANT, "Pregnant", "गर्भवती"),
    (tp.MedFlag.RESPIRATORY, "Asthma / respiratory", "दमा / साँस की तकलीफ़"),
    (tp.MedFlag.EPILEPSY, "Epilepsy", "मिर्गी"),
    (tp.MedFlag.HEARING_IMPAIRED, "Hearing impaired", "सुनने में कठिनाई"),
    (tp.MedFlag.VISUALLY_IMPAIRED, "Visually impaired", "दृष्टिबाधित"),
    (tp.MedFlag.DIALYSIS, "Dialysis", "डायलिसिस"),
    (tp.MedFlag.BLOOD_THINNERS, "On blood thinners", "खून पतला करने की दवा"),
]

INSTRUCTIONS = {
    0: ("(none)", "(कोई नहीं)"),
    1: ("Help is on the way. Stay where you are.", "मदद आ रही है। जहाँ हैं वहीं रहें।"),
    2: ("Tap on pipes or walls when you hear rescuers.", "बचाव दल की आवाज़ सुनें तो पाइप या दीवार पर ठोकें।"),
    3: ("Cover your nose and mouth with cloth.", "नाक और मुँह कपड़े से ढकें।"),
    4: ("Move to a higher floor or the roof if it is safe.", "सुरक्षित हो तो ऊपर की मंज़िल या छत पर जाएँ।"),
    5: ("Stay away from windows and glass.", "खिड़कियों और काँच से दूर रहें।"),
    6: ("Do not use the lift.", "लिफ़्ट का इस्तेमाल न करें।"),
    7: ("Save your phone battery. Keep the screen off.", "फ़ोन की बैटरी बचाएँ। स्क्रीन बंद रखें।"),
    8: ("Shout or make noise when you hear rescuers.", "बचाव दल की आवाज़ सुनें तो चिल्लाएँ या शोर करें।"),
}

EN_NUM = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
          "eleven", "twelve", "thirteen", "fourteen", "fifteen"]
HI_NUM = ["शून्य", "एक", "दो", "तीन", "चार", "पाँच", "छह", "सात", "आठ", "नौ", "दस",
          "ग्यारह", "बारह", "तेरह", "चौदह", "पंद्रह"]
EN_DIGIT = {**{str(i): EN_NUM[i] for i in range(10)}, "A": "A", "B": "B", "C": "C", "D": "D", "E": "E", "F": "F"}
HI_DIGIT = {**{str(i): HI_NUM[i] for i in range(10)},
            "A": "ए", "B": "बी", "C": "सी", "D": "डी", "E": "ई", "F": "एफ"}


def dev_hex(device_id: int) -> str:
    return f"{device_id:04X}"


def dev_spoken(device_id: int, lang: str = "en") -> str:
    table = HI_DIGIT if lang == "hi" else EN_DIGIT
    return "-".join(table[c] for c in dev_hex(device_id))


def _num(n: int) -> str:
    return "14+" if n >= 14 else str(n)


def _minus(n: int) -> str:
    return f"−{abs(n)}" if n < 0 else str(n)


# --- card text ---------------------------------------------------------------

def counts_line(headcount: Optional[int], injured: Optional[int], floor: Optional[int]) -> Dict[str, str]:
    if headcount is None:
        hc_en, hc_hi = "? people", "? लोग"
    elif headcount == 1:
        hc_en, hc_hi = "1 person", "1 व्यक्ति"
    else:
        hc_en, hc_hi = f"{_num(headcount)} people", f"{_num(headcount)} लोग"
    inj = "?" if injured is None else _num(injured)
    if floor is None:
        fl_en, fl_hi = "Floor ?", "मंज़िल ?"
    elif floor == 0:
        fl_en, fl_hi = "Ground floor", "भूतल"
    else:
        fl_en, fl_hi = f"Floor {_minus(floor)}", f"मंज़िल {_minus(floor)}"
    return {"en": f"{hc_en} · {inj} injured · {fl_en}", "hi": f"{hc_hi} · {inj} घायल · {fl_hi}"}


def _profile(v: Dict[str, Any]) -> Optional[Dict[str, int]]:
    raw = v.get("profile_json")
    if not raw:
        return None
    try:
        return json.loads(raw)
    except ValueError:
        return None


def med_items(med_bits: Optional[int], profile: Optional[Dict[str, int]]) -> List[Tuple[str, str]]:
    """Medical phrases as (en, hi) pairs, from the PROFILE when present, else from the SOS bits."""
    bits = med_bits or 0
    flags = int(profile.get("med_flags", 0)) if profile else 0
    diabetic = bool(flags & tp.MedFlag.DIABETIC)
    insulin = bool(flags & tp.MedFlag.INSULIN_DEPENDENT)
    if bits & MED_INSULIN and not (diabetic or insulin):
        diabetic = insulin = True  # the SOS bit means "diabetic or insulin-dependent"
    if bits & MED_CANNOT_WALK:
        flags |= tp.MedFlag.CANNOT_WALK
    if bits & MED_ALLERGY:
        flags |= tp.MedFlag.SEVERE_ALLERGY
    items: List[Tuple[str, str]] = []
    if diabetic and insulin:
        items.append(("Diabetic – needs insulin", "मधुमेह – इंसुलिन चाहिए"))
    elif diabetic:
        items.append(("Diabetic", "मधुमेह"))
    elif insulin:
        items.append(("Needs insulin", "इंसुलिन चाहिए"))
    allergen = int(profile.get("allergen", 0)) if profile else 0
    for flag, en, hi in FLAG_TEXT:
        if flags & flag:
            if flag == tp.MedFlag.SEVERE_ALLERGY and allergen in ALLERGEN:
                a_en, a_hi = ALLERGEN[allergen]
                en, hi = f"{en} ({a_en})", f"{hi} ({a_hi})"
            items.append((en, hi))
    if allergen in ALLERGEN and not flags & tp.MedFlag.SEVERE_ALLERGY:
        a_en, a_hi = ALLERGEN[allergen]
        items.append((f"Allergy: {a_en}", f"एलर्जी: {a_hi}"))
    if profile:
        age = AGE.get(int(profile.get("age_band", 0)))
        if age:
            items.append(age)
        bg = BLOOD.get(int(profile.get("blood_group", 0)))
        if bg:
            items.append((bg, bg))
    return items


def med_line(v: Dict[str, Any]) -> Optional[Dict[str, str]]:
    items = med_items(v.get("med_bits"), _profile(v))
    if not items:
        return None
    return {"en": " · ".join(e for e, _ in items), "hi": " · ".join(h for _, h in items)}


def _ago(seconds: float, lang: str) -> str:
    s = max(0, int(seconds))
    if s < 60:
        return f"{s}s" if lang == "en" else f"{s} सेकंड"
    m = s // 60
    if m < 60:
        return f"{m}m" if lang == "en" else f"{m} मिनट"
    return f"{m // 60}h {m % 60}m" if lang == "en" else f"{m // 60} घंटे {m % 60} मिनट"


def status(v: Dict[str, Any], now: float) -> Dict[str, str]:
    idle = now - float(v["last_seen"])
    if idle > SIGNAL_LOST_S:
        return {"code": "signal_lost",
                "en": f"Signal lost (last heard {int(idle // 60)}m ago)",
                "hi": f"सिग्नल खोया ({int(idle // 60)} मिनट पहले सुना)"}
    lt = v.get("last_type")
    if lt in (tp.PacketType.SOS, tp.PacketType.SOS_CONFIRMED):
        return {"code": "phone_active", "en": "Phone active", "hi": "फ़ोन सक्रिय"}
    if lt == tp.PacketType.BEACON:
        if v.get("phone_alive"):
            return {"code": "case_following", "en": "Phone active · case following",
                    "hi": "फ़ोन सक्रिय · केस साथ में"}
        return {"code": "beacon", "en": "Phone offline – case beacon active", "hi": "फ़ोन बंद – केस बीकन सक्रिय"}
    return {"code": "profile_only", "en": "Profile received – no SOS yet", "hi": "प्रोफ़ाइल मिली – अभी SOS नहीं"}


def location(v: Dict[str, Any], now: float, base_lat: float, base_lon: float) -> Dict[str, Any]:
    if v.get("lat") is not None and v.get("lon") is not None:
        age = now - float(v["loc_first_seen_at"] or now)
        return {"known": True, "lat": v["lat"], "lon": v["lon"], "age_s": age,
                "age": {"en": f"location {_ago(age, 'en')} old", "hi": f"स्थान {_ago(age, 'hi')} पुराना"},
                "badge": None}
    return {"known": False, "lat": base_lat, "lon": base_lon, "age_s": None, "age": None,
            "badge": {"en": "Location unknown", "hi": "स्थान अज्ञात"}}


def ack_view(v: Dict[str, Any]) -> Dict[str, Any]:
    op = v.get("operator_status")
    eta = v.get("eta")
    state = {"ack_sent": "sent", "delivered": "delivered", "cleared": "cleared"}.get(op or "", "none")
    return {"state": state, "eta": None if eta in (None, 255) else eta, "instr": v.get("instr"),
            "received": int(v.get("rescue_ack_level") or 0) >= 1,
            "rescue_delivered": int(v.get("rescue_ack_level") or 0) >= 2}


def victim_view(v: Dict[str, Any], now: float, base_lat: float, base_lon: float,
                radio: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
    crisis = v.get("crisis") or 0
    urgency = v.get("urgency") or 0
    return {
        "key": f"r:{v['device_id']}",
        "source": "radio",
        "device_id": v["device_id"],
        "dev_hex": dev_hex(v["device_id"]),
        "crisis": crisis,
        "crisis_label": {"en": tp.crisis_label(crisis, "en"), "hi": tp.crisis_label(crisis, "hi")},
        "urgency": urgency,
        "urgency_label": {"en": URGENCY[urgency][0], "hi": URGENCY[urgency][1]},
        "headcount": v.get("headcount"),
        "injured": v.get("injured"),
        "floor": v.get("floor"),
        "counts_line": counts_line(v.get("headcount"), v.get("injured"), v.get("floor")),
        "med_line": med_line(v),
        "confirmed": bool(v.get("confirmed")),
        "status": status(v, now),
        "signs_of_life": bool(v.get("signs_of_life")),
        "rssi": radio.get("rssi") if radio else None,
        "snr": radio.get("snr") if radio else None,
        "first_seen": v["first_seen"],
        "last_seen": v["last_seen"],
        "last_heard_s": now - float(v["last_seen"]),
        "location": location(v, now, base_lat, base_lon),
        "ack": ack_view(v),
    }


def sort_queue(views: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    """Critical first, then most recent (spec section 7)."""
    return sorted(views, key=lambda x: (bool(x.get("closed")), -x["urgency"], -x["last_seen"], x.get("key", "")))


# --- speech ------------------------------------------------------------------

@dataclass
class Announcement:
    device_id: int
    triggers: List[str]
    en: str
    hi: str
    extra: Dict[str, Any] = field(default_factory=dict)

    def text(self, lang: str) -> str:
        return self.hi if lang == "hi" else self.en


def _spoken_counts(v: Dict[str, Any], lang: str) -> Optional[str]:
    nums = HI_NUM if lang == "hi" else EN_NUM
    parts = []
    hc, inj, fl = v.get("headcount"), v.get("injured"), v.get("floor")
    if hc is not None:
        if lang == "hi":
            parts.append("चौदह या अधिक लोग" if hc >= 14 else ("एक व्यक्ति" if hc == 1 else f"{nums[hc]} लोग"))
        else:
            parts.append("fourteen or more people" if hc >= 14 else ("one person" if hc == 1 else f"{nums[hc]} people"))
    if inj is not None:
        if lang == "hi":
            parts.append("कोई घायल नहीं" if inj == 0 else f"{'चौदह या अधिक' if inj >= 14 else nums[inj]} घायल")
        else:
            parts.append("no one injured" if inj == 0 else f"{'fourteen or more' if inj >= 14 else nums[inj]} injured")
    if fl is not None:
        if fl == 0:
            parts.append("भूतल" if lang == "hi" else "ground floor")
        elif fl > 0:
            parts.append(f"मंज़िल {nums[fl]}" if lang == "hi" else f"floor {nums[fl]}")
        else:
            parts.append(f"मंज़िल माइनस {nums[-fl]}" if lang == "hi" else f"floor minus {nums[-fl]}")
    if not parts:
        return None
    s = ", ".join(parts)
    return s[0].upper() + s[1:]


def _spoken_med(v: Dict[str, Any], lang: str) -> List[str]:
    out = []
    for en, hi in med_items(v.get("med_bits"), _profile(v)):
        if en in BLOOD.values():
            continue  # blood group is on the card, not worth speaking
        if en == "Diabetic – needs insulin":
            en, hi = "Diabetic, needs insulin", "मधुमेह, इंसुलिन चाहिए"
        out.append(hi if lang == "hi" else en)
    return out


URGENCY_SPOKEN = {
    1: ("Low urgency", "कम प्राथमिकता"),
    2: ("High urgency", "उच्च प्राथमिकता"),
    3: ("Critical", "गंभीर"),
}


def _sentences(parts: List[str], lang: str) -> str:
    stop = "।" if lang == "hi" else "."
    return " ".join(p if p.endswith((".", "।", ":")) else p + stop for p in parts if p)


def build_announcement(v: Dict[str, Any], triggers: List[str]) -> Announcement:
    """Compose one utterance for all triggers fired by one packet."""
    dev = v["device_id"]
    texts = {}
    for lang in ("en", "hi"):
        hi = lang == "hi"
        parts: List[str] = []
        if "new_victim" in triggers or "first_sos" in triggers:
            if "first_sos" in triggers:
                parts.append(f"पीड़ित {dev_spoken(dev, 'hi')} से नया एस ओ एस" if hi
                             else f"New SOS from victim {dev_spoken(dev)}")
            elif v.get("last_type") == tp.PacketType.BEACON:
                parts.append("नया बीकन" if hi else "New beacon")
                parts.append((f"पीड़ित {dev_spoken(dev, 'hi')}" if hi else f"Victim {dev_spoken(dev)}"))
            else:
                parts.append("नया एस ओ एस" if hi else "New SOS")
            crisis = v.get("crisis") or 0
            if crisis:
                parts.append(tp.crisis_label(crisis, lang))
            c = _spoken_counts(v, lang)
            if c:
                parts.append(c)
            parts.extend(_spoken_med(v, lang))
            u = v.get("urgency") or 0
            if u in URGENCY_SPOKEN:
                parts.append(URGENCY_SPOKEN[u][1 if hi else 0])
            if v.get("last_type") == tp.PacketType.BEACON and "new_victim" in triggers:
                if not v.get("phone_alive"):
                    parts += (["फ़ोन बंद", "केस बीकन सक्रिय"] if hi else ["Phone offline", "Case beacon active"])
                else:
                    parts.append("केस फ़ोन के साथ" if hi else "Case following phone")
            if "confirmed" in triggers:
                parts.append("पीड़ित ने पुष्टि की" if hi else "Victim confirmed")
            if "signs_of_life" in triggers:
                parts.append("जीवन के संकेत मिले" if hi else "Signs of life detected")
            texts[lang] = _sentences(parts, lang)
            continue
        if "forced_beacon" in triggers:
            parts += (["फ़ोन बंद", "केस बीकन सक्रिय"] if hi else ["phone offline", "Case beacon active"])
        if "signs_of_life" in triggers:
            parts.append("जीवन के संकेत मिले" if hi else "Signs of life detected")
        if "urgency_up" in triggers:
            u = v.get("urgency") or 0
            label = URGENCY_SPOKEN.get(u, ("Unknown", "अज्ञात"))
            parts.append(f"अब {label[1]}" if hi else f"Urgency now {label[0].lower()}")
        if "confirmed" in triggers:
            parts.append("पीड़ित ने एस ओ एस की पुष्टि की" if hi else "SOS confirmed by victim")
        if parts and not hi and parts[0][1:2].islower():
            parts[0] = parts[0][0].lower() + parts[0][1:]  # "Victim four-A-two-F: phone offline."
        head = f"पीड़ित {dev_spoken(dev, 'hi')}:" if hi else f"Victim {dev_spoken(dev)}:"
        texts[lang] = head + " " + _sentences(parts, lang)
    return Announcement(device_id=dev, triggers=list(triggers), en=texts["en"], hi=texts["hi"])
