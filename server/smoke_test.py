"""
API smoke test against a RUNNING server (local uvicorn, Docker, or the AWS instance). No browser needed.

    RESPONDER_PASSWORD=... python server/smoke_test.py http://127.0.0.1:8000 [--wav msg.wav] [--whisper]

Checks: /healthz, dashboard HTML, responder login (wrong + right), caller register, SOS create (+ idempotent retry),
WAV upload, authenticated audio playback (and 403 without login), and with --whisper waits for speech analysis.
Uses a synthetic caller (+91900000xxxx) and a test SOS; it never dials or texts anyone.
Exit code 0 = all checks passed.
"""
import argparse
import io
import math
import os
import struct
import sys
import time
import uuid
import wave

import httpx

results = []


def check(name, cond, detail=""):
    results.append(bool(cond))
    print(("PASS " if cond else "FAIL ") + name + (f"  ({detail})" if detail else ""), flush=True)
    return cond


def synthetic_wav(seconds=2.0, sr=16000) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(sr)
        w.writeframes(b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 220 * i / sr))) for i in range(int(sr * seconds))))
    return buf.getvalue()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("base", nargs="?", default="http://127.0.0.1:8000")
    ap.add_argument("--wav", help="16-bit WAV to upload (default: a 2 s synthetic tone)")
    ap.add_argument("--whisper", action="store_true", help="wait for Whisper analysis to finish (first run downloads the model)")
    ap.add_argument("--sid", help="reuse this SOS id (persistence check: run again after a restart with --expect-existing)")
    ap.add_argument("--expect-existing", action="store_true")
    a = ap.parse_args()
    user = os.environ.get("RESPONDER_USERNAME", "responder")
    pw = os.environ["RESPONDER_PASSWORD"]
    c = httpx.Client(base_url=a.base.rstrip("/"), timeout=30)

    h = c.get("/healthz", params={"deep": 1})
    check("healthz 200", h.status_code == 200 and h.json().get("ok"), h.text[:200])
    check("dashboard HTML loads", c.get("/").status_code == 200 and "<html" in c.get("/").text.lower())
    check("dashboard CSS loads", c.get("/dash.css").status_code == 200)

    check("wrong responder password -> 401", c.post("/api/responder/login", json={"username": user, "password": "wrong-pw-x"}).status_code == 401)
    r = c.post("/api/responder/login", json={"username": user, "password": pw})
    check("responder login 204 + session cookie", r.status_code == 204 and "trata_session" in c.cookies)

    phone = "+91900000" + str(uuid.uuid4().int)[:4]
    r = c.post("/api/auth/register", json={"phone": phone, "password": "pass12345", "name": "Smoke Test", "device_name": "smoke"})
    if not check("caller register", r.status_code in (200, 201) and "token" in r.json(), "" if r.status_code < 300 else r.text[:120]):
        sys.exit(1)
    H = {"Authorization": f"Bearer {r.json()['token']}"}

    sid = a.sid or str(uuid.uuid4())
    if a.expect_existing:
        items = c.get("/api/sos").json().get("items", [])
        check("SOS survived the restart", any(i.get("id") == sid for i in items), sid)
        au = c.get(f"/api/sos/{sid}/audio")
        check("its audio survived the restart", au.status_code == 200 and au.content[:4] == b"RIFF")
        return finish()

    body = {"id": sid, "created_at": "2026-11-30T12:00:00+05:30", "trigger": "screen_button", "language": "hi",
            "transcript": "SMOKE TEST बचाओ", "asr_ok": True, "fields": {"crisis": "other", "headcount": 1},
            "urgency": "low", "location": {"lat": 12.97, "lon": 79.16, "accuracy_m": 20.0, "age_s": 5, "manual": False},
            "battery_pct": 90, "sms_fallback_sent": False}
    check("SOS create 201", c.post("/api/sos", headers=H, json=body).status_code == 201)
    check("SOS retry idempotent 200", c.post("/api/sos", headers=H, json=body).status_code == 200)

    wav = open(a.wav, "rb").read() if a.wav else synthetic_wav()
    r = c.post(f"/api/sos/{sid}/audio", headers={**H, "Content-Type": "audio/wav"}, content=wav)
    check("WAV upload 200", r.status_code == 200, r.text[:120])
    r = c.get(f"/api/sos/{sid}/audio")
    check("responder audio playback = same bytes", r.status_code == 200 and r.content == wav)
    check("audio without responder login -> 403", httpx.get(f"{a.base.rstrip('/')}/api/sos/{sid}/audio").status_code == 403)
    check("unknown SOS audio -> 404", c.get(f"/api/sos/{uuid.uuid4()}/audio").status_code == 404)
    check("dashboard queue lists the SOS", any(i.get("id") == sid for i in c.get("/api/sos").json().get("items", [])))

    if a.whisper:
        st = None
        for _ in range(150):  # up to ~5 min (first run downloads the model)
            st = next((i for i in c.get("/api/sos").json()["items"] if i["id"] == sid), {}).get("analysis") or {}
            if st.get("status") in ("done", "error"):
                break
            time.sleep(2)
        sp = (st or {}).get("speech") or {}
        check("Whisper analysis finished", st and st.get("status") == "done", f"lang={sp.get('language')} model={sp.get('model')} text={str(sp.get('original') or sp.get('text'))[:60]!r}")
    print(f"SOS id: {sid}")
    finish()


def finish():
    print(f"\n{sum(results)}/{len(results)} checks passed")
    sys.exit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
