"""
Responder-side analysis of an SOS (runs on the base-station laptop, in the background):
- speech: Whisper (faster-whisper "small", int8, local) detects the language and translates the 10 s message to English;
- tone: loudness, pitch variation and speaking rate -> panicked / distressed / weak / calm;
- issue: keywords in the English text + the phone's own extraction + weather context -> most likely emergency;
- context: Open-Meteo weather + 2-day forecast and USGS earthquakes near the GPS fix (no API keys).
Every function returns plain dicts and never raises.
"""
from __future__ import annotations

import math
import os
import threading
import wave
from typing import Any, Optional

import httpx
import numpy as np

_model = None
_model_lock = threading.Lock()


MODEL_NAME = "small"


def _whisper():
    """large-v3-turbo (much better Hindi/Indic transcription) when downloaded, else small."""
    global _model, MODEL_NAME
    with _model_lock:
        if _model is None:
            from faster_whisper import WhisperModel
            # WHISPER_MODEL pins one model (e.g. "small" on a small cloud instance); default prefers large-v3-turbo if cached.
            pinned = os.environ.get("WHISPER_MODEL", "").strip()
            for name in ((pinned,) if pinned else ("large-v3-turbo", "small")):
                try:
                    _model = WhisperModel(name, device="cpu", compute_type="int8", local_files_only=True)
                    MODEL_NAME = name
                    break
                except Exception:
                    continue
            if _model is None:
                MODEL_NAME = pinned or "small"
                _model = WhisperModel(MODEL_NAME, device="cpu", compute_type="int8")
            print(f"whisper model: {MODEL_NAME}")
        return _model


def translate_to_english(text: str, source: Optional[str]) -> tuple[Optional[str], str]:
    """Proper text translation of the caller's exact words to English (Google Translate web endpoint, no key).
    Returns (None, "unavailable") when the base station is offline; the caller then falls back to Whisper."""
    if not text or not text.strip():
        return None, "none"
    for sl in ([source] if source else []) + ["auto"]:
        try:
            r = httpx.get("https://translate.googleapis.com/translate_a/single", timeout=8,
                          params={"client": "gtx", "sl": sl, "tl": "en", "dt": "t", "q": text})
            if r.status_code == 200:
                out = "".join(part[0] for part in r.json()[0] if part and part[0]).strip()
                if out:
                    return out, "google translate"
        except Exception:
            continue
    return None, "unavailable"


def whisper_loaded() -> bool:
    return _model is not None


def warm_up() -> None:
    try:
        _whisper()
    except Exception as e:  # pragma: no cover
        print(f"whisper unavailable: {e}")


def _read_wav(path: str) -> tuple[np.ndarray, int]:
    with wave.open(path) as w:
        sr = w.getframerate()
        ch = w.getnchannels()
        x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768
    if ch > 1:
        x = x.reshape(-1, ch).mean(axis=1)
    return x, sr


LANG_NAMES = {"hi": "Hindi", "ta": "Tamil", "en": "English", "bn": "Bengali", "te": "Telugu", "mr": "Marathi", "gu": "Gujarati",
              "kn": "Kannada", "ml": "Malayalam", "pa": "Punjabi", "ur": "Urdu", "ne": "Nepali", "or": "Odia"}


def speech(path: str, phone_text: Optional[str] = None, phone_lang: str = "hi") -> dict:
    try:
        x, sr = _read_wav(path)
        m = _whisper()
        # 1) Exact words in the caller's own language (what they actually said).
        osegs, info = m.transcribe(x, task="transcribe", beam_size=1, vad_filter=True, temperature=0.0,
                                   condition_on_previous_text=False)
        osegs = list(osegs)
        original = " ".join(s.text.strip() for s in osegs).strip()
        # 2) English: a real text translation of those exact words (Google). The phone's own transcript is used if the
        #    recording gave nothing; Whisper's built-in translation is only the offline fallback.
        lang = info.language
        source_text = original or (phone_text or "")
        # The phone's on-device Indic model is more accurate for its own language than Whisper: translate that.
        if phone_text and (not original or info.language == phone_lang):
            source_text, lang = phone_text, phone_lang
        alt_english = None
        if original and source_text != original:
            alt_english, _ = translate_to_english(original, info.language)
        english, engine = translate_to_english(source_text, lang)
        segs = osegs
        if english is None and source_text:
            tsegs, _ = m.transcribe(x, task="translate", language=info.language, beam_size=1, vad_filter=True, temperature=0.0,
                                    condition_on_previous_text=False)
            english = " ".join(s.text.strip() for s in tsegs).strip()
            engine = "whisper (offline)"
        words = sum(len(s.text.split()) for s in segs)
        spoken = sum(max(0.0, s.end - s.start) for s in segs)
        return {
            "language": info.language, "language_name": LANG_NAMES.get(info.language, info.language),
            "language_prob": round(float(info.language_probability), 2), "original": original, "english": english,
            "translation_engine": engine, "asr_model": f"whisper {MODEL_NAME}", "alt_english": alt_english,
            "translated_from": "phone transcript" if source_text == (phone_text or None) else "recording",
            "words_per_sec": round(words / spoken, 2) if spoken > 0.5 else None,
        }
    except Exception as e:
        return {"error": f"speech analysis failed: {type(e).__name__}"}


def tone(path: str, words_per_sec: Optional[float]) -> dict:
    try:
        x, sr = _read_wav(path)
        frame = int(sr * 0.032)
        rms, pitches = [], []
        for i in range(0, len(x) - 1024, frame):
            f = x[i:i + 1024]
            r = float(np.sqrt((f ** 2).mean()))
            rms.append(r)
            if r < 0.01:
                continue
            f = f - f.mean()
            c = np.correlate(f, f, "full")[1023:]
            lo, hi = int(sr / 400), int(sr / 70)
            k = lo + int(np.argmax(c[lo:hi]))
            if c[k] > 0.3 * c[0]:
                pitches.append(sr / k)
        rms_a = np.array(rms) if rms else np.zeros(1)
        voiced = float((rms_a > 0.02).mean())
        loud_db = 20 * math.log10(max(float(np.percentile(rms_a, 90)), 1e-5))
        pv = float(np.std(pitches) / np.mean(pitches)) if len(pitches) > 5 else 0.0
        score = 0.0
        reasons = []
        if loud_db > -18: score += 1; reasons.append("loud / shouting")
        if pv > 0.22: score += 1; reasons.append("unsteady, rising pitch")
        if words_per_sec and words_per_sec > 3.0: score += 1; reasons.append("fast speech")
        if voiced < 0.15: label = "silent / unable to speak"; reasons.append("almost no speech")
        elif loud_db < -32: label = "weak / faint (possibly injured or trapped)"; reasons.append("very quiet voice")
        elif score >= 2: label = "panicked"
        elif score == 1: label = "distressed"
        else: label = "calm"
        noise_db = 20 * math.log10(max(float(np.percentile(rms_a, 15)), 1e-5))
        if noise_db > -30: noise = "very loud surroundings (crowd, water, wind, machinery or fire)"
        elif noise_db > -42: noise = "noticeable background noise"
        else: noise = "quiet surroundings"
        return {"label": label, "loudness_db": round(loud_db, 1), "pitch_variation": round(pv, 2), "speech_fraction": round(voiced, 2),
                "reasons": reasons, "noise_db": round(noise_db, 1), "noise": noise}
    except Exception as e:
        return {"label": "unknown", "error": type(e).__name__}


ISSUES = [
    ("fire", ["fire", "burning", "smoke", "flames", "burn"]),
    ("gas_leak", ["gas", "smell", "leak", "chemical"]),
    ("flood", ["flood", "water", "drowning", "rising", "rain"]),
    ("collapse", ["collapse", "collapsed", "building fell", "building has fallen", "fell down", "debris", "roof", "wall fell", "rubble", "building"]),
    ("earthquake", ["earthquake", "tremor", "shaking"]),
    ("landslide", ["landslide", "mud", "hill", "mountain fell"]),
    ("trapped", ["trapped", "stuck", "can't get out", "cannot get out", "locked"]),
    ("medical", ["heart", "breath", "breathing", "unconscious", "fainted", "bleeding", "blood", "pain", "injured", "hurt", "pregnant", "sugar", "insulin"]),
    ("cyclone", ["storm", "cyclone", "wind", "typhoon"]),
    ("stampede", ["stampede", "crowd", "crushed"]),
    ("assault", ["attack", "attacked", "beating", "assault", "kidnap", "robbery", "help me he"]),
]


def issue(english: str, phone_crisis: Optional[str], ctx: dict) -> dict:
    text = (english or "").lower()
    scores: dict[str, float] = {}
    reasons: dict[str, list] = {}
    for label, kws in ISSUES:
        hits = [k for k in kws if k in text]
        if hits:
            scores[label] = scores.get(label, 0) + len(hits)
            reasons.setdefault(label, []).append("said: " + ", ".join(hits[:3]))
    if phone_crisis:
        scores[phone_crisis] = scores.get(phone_crisis, 0) + 1.5
        reasons.setdefault(phone_crisis, []).append("phone keyword extraction")
    w = (ctx or {}).get("weather") or {}
    if w.get("heavy_rain_risk"):
        scores["flood"] = scores.get("flood", 0) + (0.8 if "flood" in scores else 0.3)
        reasons.setdefault("flood", []).append("heavy rain at location")
    if (ctx or {}).get("quakes"):
        scores["earthquake"] = scores.get("earthquake", 0) + (1.0 if "earthquake" in scores or "collapse" in scores else 0.4)
        reasons.setdefault("earthquake", []).append("recent earthquake nearby")
    if not scores:
        return {"label": "unclear", "confidence": 0.0, "reasons": ["no clear keywords"]}
    best = max(scores, key=scores.get)
    total = sum(scores.values())
    return {"label": best, "confidence": round(scores[best] / total, 2), "reasons": reasons[best],
            "others": sorted([k for k in scores if k != best], key=lambda k: -scores[k])[:2]}


WMO = {0: "clear", 1: "mainly clear", 2: "partly cloudy", 3: "overcast", 45: "fog", 48: "fog", 51: "drizzle", 53: "drizzle", 55: "drizzle",
       61: "light rain", 63: "rain", 65: "heavy rain", 66: "freezing rain", 67: "freezing rain", 71: "snow", 73: "snow", 75: "heavy snow",
       80: "rain showers", 81: "heavy showers", 82: "violent showers", 95: "thunderstorm", 96: "thunderstorm + hail", 99: "severe thunderstorm"}


def address(lat: float, lon: float) -> Optional[str]:
    """Nearest street address (OpenStreetMap Nominatim)."""
    try:
        r = httpx.get("https://nominatim.openstreetmap.org/reverse", timeout=8,
                      params={"lat": lat, "lon": lon, "format": "jsonv2", "zoom": 18, "addressdetails": 0},
                      headers={"User-Agent": "trata-base-station/1.0"})
        return r.json().get("display_name")
    except Exception:
        return None


def context(lat: float, lon: float) -> dict:
    out: dict[str, Any] = {"lat": lat, "lon": lon, "address": address(lat, lon)}
    out["place"] = place_name(lat, lon)
    out["news"] = news(out["place"])
    out["gdacs"] = gdacs(lat, lon)
    try:
        r = httpx.get("https://api.open-meteo.com/v1/forecast", timeout=8, params={
            "latitude": lat, "longitude": lon, "timezone": "auto", "forecast_days": 2,
            "current": "temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,surface_pressure",
            "daily": "weather_code,precipitation_sum,precipitation_probability_max,wind_gusts_10m_max,temperature_2m_max,temperature_2m_min",
        })
        d = r.json()
        c, day = d.get("current", {}), d.get("daily", {})
        rain2d = sum(x or 0 for x in day.get("precipitation_sum", [])[:2])
        gust = max([x or 0 for x in day.get("wind_gusts_10m_max", [])[:2]] or [0])
        codes = day.get("weather_code", [])[:2]
        alerts = []
        if rain2d >= 50: alerts.append(f"Heavy rain forecast: {rain2d:.0f} mm in 48 h (flood risk)")
        if gust >= 70: alerts.append(f"Strong wind gusts up to {gust:.0f} km/h (storm risk)")
        if any(code in (95, 96, 99) for code in codes): alerts.append("Thunderstorm forecast")
        if (c.get("temperature_2m") or 0) >= 42: alerts.append("Extreme heat")
        out["weather"] = {
            "now": WMO.get(c.get("weather_code"), str(c.get("weather_code"))), "temp_c": c.get("temperature_2m"),
            "feels_like_c": c.get("apparent_temperature"), "humidity": c.get("relative_humidity_2m"), "precip_mm": c.get("precipitation"),
            "wind_kmh": c.get("wind_speed_10m"), "gust_kmh": c.get("wind_gusts_10m"), "pressure_hpa": c.get("surface_pressure"),
            "forecast_48h_rain_mm": round(rain2d, 1), "forecast_max_gust_kmh": gust,
            "forecast": [WMO.get(x, str(x)) for x in codes], "alerts": alerts, "heavy_rain_risk": rain2d >= 50,
        }
    except Exception as e:
        out["weather"] = {"error": f"weather unavailable ({type(e).__name__})"}
    try:
        from datetime import datetime, timedelta, timezone
        since = (datetime.now(timezone.utc) - timedelta(days=2)).strftime("%Y-%m-%dT%H:%M:%S")
        r = httpx.get("https://earthquake.usgs.gov/fdsnws/event/1/query", timeout=8, params={
            "format": "geojson", "latitude": lat, "longitude": lon, "maxradiuskm": 500, "minmagnitude": 3.0, "starttime": since,
        })
        feats = r.json().get("features", [])[:5]
        out["quakes"] = [{"mag": f["properties"]["mag"], "place": f["properties"]["place"], "time_ms": f["properties"]["time"]} for f in feats]
    except Exception:
        out["quakes"] = []
    return out


DISASTER_WORDS = ["flood", "fire", "earthquake", "landslide", "collapse", "cyclone", "storm", "stampede", "gas leak", "explosion",
                  "heavy rain", "cloudburst", "accident", "blast", "tsunami"]


def news(place: Optional[str]) -> list:
    """Recent disaster headlines for the caller's area (Google News RSS, no key)."""
    if not place:
        return []
    try:
        import xml.etree.ElementTree as ET
        from email.utils import parsedate_to_datetime
        from datetime import datetime, timezone, timedelta
        q = f'"{place}" (' + " OR ".join(DISASTER_WORDS[:11]) + ") when:2d"
        r = httpx.get("https://news.google.com/rss/search", timeout=8, params={"q": q, "hl": "en-IN", "gl": "IN", "ceid": "IN:en"})
        out = []
        for it in ET.fromstring(r.text).iter("item"):
            title = (it.findtext("title") or "").strip()
            when = it.findtext("pubDate")
            try:
                if datetime.now(timezone.utc) - parsedate_to_datetime(when) > timedelta(days=2):
                    continue
            except Exception:
                pass
            if any(w in title.lower() for w in DISASTER_WORDS):
                out.append({"title": title, "link": it.findtext("link"), "at": when})
            if len(out) >= 5:
                break
        return out
    except Exception:
        return []


def gdacs(lat: float, lon: float) -> list:
    """Active global disaster alerts (GDACS) within ~700 km."""
    try:
        r = httpx.get("https://www.gdacs.org/gdacsapi/api/events/geteventlist/MAP", timeout=8)
        out = []
        for f in r.json().get("features", []):
            x, y = f["geometry"]["coordinates"][:2]
            d = math.dist((lat, lon), (y, x)) * 111
            if d < 700:
                p = f["properties"]
                out.append({"type": p.get("eventtype"), "name": p.get("name") or p.get("eventname"), "level": p.get("alertlevel"),
                            "km": round(d)})
        return out[:5]
    except Exception:
        return []


def place_name(lat: float, lon: float) -> Optional[str]:
    try:
        r = httpx.get("https://nominatim.openstreetmap.org/reverse", timeout=8, headers={"User-Agent": "trata-base-station/1.0"},
                      params={"lat": lat, "lon": lon, "format": "jsonv2", "zoom": 10})
        a = r.json().get("address", {})
        return a.get("city") or a.get("town") or a.get("county") or a.get("state_district") or a.get("state")
    except Exception:
        return None


CRITICAL_WORDS = ["unconscious", "not breathing", "can't breathe", "cannot breathe", "bleeding", "blood", "trapped", "fire", "drowning",
                  "dying", "heart attack", "crushed", "stuck", "pregnant", "child", "baby", "collapsed", "gas"]


def severity(phone_urgency: Optional[str], fields: dict, english: str, tone: dict, medical: list, ctx: dict, nearby: list) -> dict:
    """0-100 severity from what was said, background noise, emotion, injuries, medical needs, weather, news and nearby SOS."""
    score, why = 0.0, []
    base = {"critical": 45, "high": 30, "low": 12}.get(phone_urgency or "", 15)
    score += base; why.append(f"phone urgency {phone_urgency or '?'} (+{base})")
    t = (english or "").lower()
    hits = [w for w in CRITICAL_WORDS if w in t]
    if hits:
        add = min(20, 6 * len(hits)); score += add; why.append("said: " + ", ".join(hits[:4]) + f" (+{add})")
    inj = fields.get("injured")
    if isinstance(inj, int) and inj > 0:
        add = min(12, 4 * inj); score += add; why.append(f"{inj} injured (+{add})")
    hc = fields.get("headcount")
    if isinstance(hc, int) and hc >= 3:
        score += 4; why.append(f"{hc} people (+4)")
    lab = (tone or {}).get("label", "")
    if lab.startswith("panicked"): score += 8; why.append("panicked voice (+8)")
    elif lab.startswith("weak") or lab.startswith("silent"): score += 10; why.append("weak / no voice (+10)")
    elif lab == "distressed": score += 4; why.append("distressed voice (+4)")
    if (tone or {}).get("noise_db", -99) > -30: score += 4; why.append("loud surroundings (+4)")
    risky = [m for m in medical or [] if m in ("diabetic_insulin", "cannot_walk", "cardiac", "pregnant", "dialysis", "elderly", "child")]
    if risky: add = min(10, 3 * len(risky)); score += add; why.append("medical: " + ", ".join(risky) + f" (+{add})")
    w = (ctx or {}).get("weather") or {}
    if w.get("alerts"): score += 6; why.append("weather alert at location (+6)")
    if (ctx or {}).get("news"): score += 5; why.append("disaster news nearby (+5)")
    if (ctx or {}).get("gdacs"): score += 5; why.append("GDACS alert nearby (+5)")
    if nearby: add = min(12, 4 * len(nearby)); score += add; why.append(f"{len(nearby)} other SOS within 2 km (+{add})")
    score = int(min(100, round(score)))
    level = "critical" if score >= 70 else "high" if score >= 45 else "moderate" if score >= 25 else "low"
    return {"score": score, "level": level, "reasons": why}


def disaster(issue_label: Optional[str], ctx: dict, nearby: list) -> dict:
    """Is this part of a wider disaster? Climate data + news + GDACS + other SOS at the same place."""
    signals = []
    w = (ctx or {}).get("weather") or {}
    for a in w.get("alerts", []): signals.append("weather: " + a)
    for n in (ctx or {}).get("news", [])[:3]: signals.append("news: " + n["title"])
    for g in (ctx or {}).get("gdacs", [])[:3]: signals.append(f"GDACS {g['level']} {g['type']}: {g['name']} ({g['km']} km)")
    for q in (ctx or {}).get("quakes", [])[:2]: signals.append(f"earthquake M{q['mag']} {q['place']}")
    if nearby: signals.append(f"{len(nearby)} other SOS within 2 km in 24 h: " + ", ".join(sorted({n or 'unclear' for n in nearby})))
    wide = len(signals) >= 2 or len(nearby) >= 2
    return {"wider_event_likely": wide, "signals": signals,
            "summary": ("Possible wider disaster around the caller" if wide else "Looks like an individual emergency") +
                       (f" ({issue_label})" if issue_label and issue_label != "unclear" else "")}


def translate(text: str, target: str, source: str = "auto") -> Optional[str]:
    """Text translation to [target] (responder -> caller's language)."""
    if not text or not text.strip():
        return None
    try:
        r = httpx.get("https://translate.googleapis.com/translate_a/single", timeout=8,
                      params={"client": "gtx", "sl": source, "tl": target, "dt": "t", "q": text})
        return "".join(part[0] for part in r.json()[0] if part and part[0]).strip() or None
    except Exception:
        return None


def decode_any(path: str) -> np.ndarray:
    """Any audio file (wav / browser webm-opus / ogg / m4a) -> 16 kHz mono float32."""
    if path.endswith(".wav"):
        x, sr = _read_wav(path)
        if sr != 16000:
            x = np.interp(np.arange(0, len(x), sr / 16000), np.arange(len(x)), x).astype(np.float32)
        return x
    import av
    out = []
    with av.open(path) as c:
        rs = av.AudioResampler(format="s16", layout="mono", rate=16000)
        for frame in c.decode(audio=0):
            for o in rs.resample(frame):
                out.append(o.to_ndarray().reshape(-1))
        for o in rs.resample(None):
            out.append(o.to_ndarray().reshape(-1))
    return (np.concatenate(out).astype(np.float32) / 32768) if out else np.zeros(0, np.float32)


def transcribe_any(path: str) -> str:
    """Responder voice note (webm/ogg/wav) -> text in the spoken language."""
    try:
        segs, _ = _whisper().transcribe(decode_any(path), task="transcribe", beam_size=1, vad_filter=True, condition_on_previous_text=False)
        return " ".join(x.text.strip() for x in segs).strip()
    except Exception:
        return ""
