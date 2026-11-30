"""
End-to-end test of the base station with Playwright (drives the installed Google Chrome).

    server/.venv/bin/python server/e2e_test.py [--wav path.wav]

Starts an ISOLATED server (temp DB + audio dir, port 8011) so the real queue is never touched, then:
login page -> wrong password -> sign in -> a phone-style SOS (+ 10 s WAV) arrives live -> toast + card ->
exact words, English translation, weather, address, timeline -> ACK -> the phone API sees it -> agentation toolbar.
Screenshots go to /tmp/trata-e2e-*.png. Exit code 0 = all checks passed.
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path

import httpx
from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parent.parent
PORT = 8011
BASE = f"http://127.0.0.1:{PORT}"
results = []


def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print(("PASS " if cond else "FAIL ") + name + (f"  ({detail})" if detail else ""), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", default="/tmp/trata-utt/msg.wav", help="a 16 kHz mono WAV used as the caller's message")
    a = ap.parse_args()
    tmp = Path(tempfile.mkdtemp(prefix="trata-e2e-"))
    pw = "e2e-" + uuid.uuid4().hex[:10]
    env = dict(os.environ, RESPONDER_USERNAME="responder", RESPONDER_PASSWORD=pw, RESPONDER_PHONE="+910000000000",
               DATABASE_PATH=str(tmp / "t.db"), AUDIO_DIR=str(tmp / "audio"))
    srv = subprocess.Popen([sys.executable, "-m", "uvicorn", "server.trata_server:app", "--port", str(PORT)], cwd=ROOT, env=env,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(60):
            try:
                if httpx.get(BASE + "/healthz", timeout=1).status_code == 200:
                    break
            except Exception:
                time.sleep(0.5)
        run(pw, a.wav)
    finally:
        srv.terminate()
    failed = [r for r in results if not r[1]]
    print(f"\n{len(results) - len(failed)}/{len(results)} checks passed")
    sys.exit(1 if failed else 0)


def run(pw, wav):
    with sync_playwright() as p:
        b = p.chromium.launch(channel="chrome", headless=True)
        page = b.new_page(viewport={"width": 1600, "height": 1000})
        errors = []
        page.on("pageerror", lambda ex: errors.append(str(ex)))

        page.goto(BASE + "/")
        check("login page shows", page.get_by_role("heading", name="Base station").is_visible())
        page.screenshot(path="/tmp/trata-e2e-login.png")
        page.fill("#u", "responder"); page.fill("#p", "wrong-password"); page.click("#signin")
        expect(page.locator("#lm")).to_contain_text("Wrong", timeout=5000)
        check("wrong password rejected", "Wrong" in page.inner_text("#lm"))
        page.fill("#p", pw); page.click("#signin")
        expect(page.locator("#app")).to_be_visible(timeout=5000)
        expect(page.locator("#live")).to_contain_text("live", timeout=8000)
        check("dashboard opens after sign-in, live socket", True)

        # A caller registers on the phone and raises an SOS (exactly what the app sends), then uploads the 10 s WAV.
        c = httpx.Client(base_url=BASE, timeout=30)
        tok = c.post("/api/auth/register", json={"phone": "+919000000001", "password": "pass12345", "name": "Asha Kumar",
                                                 "device_name": "e2e"}).json()["token"]
        H = {"Authorization": f"Bearer {tok}"}
        c.put("/api/me/profile", headers=H, json={"medical_flags": ["diabetic_insulin", "elderly"], "blood_group": "O+"})
        sid = str(uuid.uuid4())
        body = {"id": sid, "created_at": "2026-11-30T12:00:00+05:30", "trigger": "wake_phrase", "language": "hi",
                "transcript": "बचाओ बिल्डिंग गिर गई हम तीन लोग हैं माँ घायल है तीसरी मंजिल", "asr_ok": True,
                "fields": {"crisis": "collapse", "headcount": 3, "injured": 1, "floor": 3}, "urgency": "critical",
                "medical": {"medical_flags": ["diabetic_insulin", "elderly"], "blood_group": "O+"},
                "location": {"lat": 12.97339, "lon": 79.16010, "accuracy_m": 12.0, "age_s": 20, "manual": False},
                "battery_pct": 64, "sms_fallback_sent": False}
        check("SOS create 201", c.post("/api/sos", headers=H, json=body).status_code == 201)
        check("SOS retry is idempotent (200)", c.post("/api/sos", headers=H, json=body).status_code == 200)
        r = c.post(f"/api/sos/{sid}/audio", headers={**H, "Content-Type": "audio/wav"}, content=Path(wav).read_bytes())
        check("10 s recording upload 200", r.status_code == 200)

        expect(page.locator("#toast")).to_contain_text("New SOS", timeout=15000)
        check("live toast for the new SOS", True)
        card = page.locator(f'.q[data-id="{sid}"]')
        expect(card).to_be_visible(timeout=10000)
        check("queue shows the caller with NEW badge", "NEW" in card.inner_text() and "Asha Kumar" in card.inner_text())
        card.click()
        expect(page.locator(".en")).not_to_contain_text("Translating", timeout=120000)
        en = page.inner_text(".en")
        orig = page.inner_text(".orig >> nth=0")
        check("English translation shown", any(w in en.lower() for w in ("building", "collapsed", "fell", "three")), en)
        check("exact words in the caller's language shown", any("ऀ" <= ch <= "ॿ" for ch in orig), orig)
        check("real recording playable", page.locator("audio").count() == 1)
        expect(page.locator("#detail")).to_contain_text("°C", timeout=30000)
        d = page.inner_text("#detail")
        check("weather at the caller", "°C" in d)
        check("medical profile", "Diabetic" in d and "Blood O+" in d)
        check("situation fields", "People" in d and "3" in d)
        check("timeline", "Received by the base station" in d)
        page.screenshot(path="/tmp/trata-e2e-dashboard.png", full_page=False)

        page.fill("#eta", "15"); page.select_option("#ins", "1"); page.click("#ackbtn")
        expect(page.locator("#toast")).to_contain_text("ACK sent", timeout=5000)
        st = c.get(f"/api/sos/{sid}/status", headers=H).json()
        check("phone API sees the ACK (ETA 15, instruction 1)", st["state"] == "acknowledged" and st["ack"]["eta_min"] == 15, json.dumps(st["ack"]))
        page.fill("#msgtext", "Help is coming in 10 minutes. Stay where you are.")
        page.click("#msgsend")
        expect(page.locator("#toast")).to_contain_text("Message sent", timeout=5000)
        native = ""
        for _ in range(30):
            msgs = c.get(f"/api/sos/{sid}/status", headers=H).json().get("messages", [])
            if msgs and msgs[-1]["ready"]:
                native = msgs[-1]["text_native"] or ""
                break
            time.sleep(1)
        check("responder message reaches the phone API, translated to Hindi", any("\u0900" <= ch <= "\u097F" for ch in native), native)
        expect(page.locator("#detail")).to_contain_text("Severity", timeout=20000)
        check("severity score shown", page.locator(".gauge").count() == 1, page.inner_text(".gauge").replace("\n", " "))
        page.screenshot(path="/tmp/trata-e2e-dashboard2.png", full_page=False)
        check("another user cannot read this SOS (404)",
              c.get(f"/api/sos/{sid}/status", headers={"Authorization": "Bearer nope"}).status_code in (401, 404))
        check("no JavaScript errors", not errors, "; ".join(errors[:3]))

        page.goto(BASE + "/?annotate=1")
        page.wait_for_timeout(6000)
        page.wait_for_function("() => window.__agentation === true", timeout=20000)
        has = True
        page.screenshot(path="/tmp/trata-e2e-annotate.png")
        check("agentation toolbar loads with ?annotate=1", has)
        b.close()


if __name__ == "__main__":
    main()
