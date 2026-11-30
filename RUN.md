# Trata MVP: run sheet

## Base station (laptop)

```sh
python3 -m venv server/.venv && server/.venv/bin/pip install fastapi "uvicorn[standard]" faster-whisper numpy httpx   # once
cp server/.env.example server/.env        # set RESPONDER_PASSWORD; RESPONDER_PHONE=+910000000000
server/.venv/bin/python -m uvicorn server.trata_server:app --host 0.0.0.0 --port 8000
```

Dashboard: <http://localhost:8000>. Log in as `responder` with the password from `server/.env`.

The laptop needs internet for weather, the map and the first Whisper download (~480 MB, once).

## Phone (CMF Phone 2 Pro, USB debugging on)

```sh
adb install -r trata-mvp.apk           # or app/phone/build/outputs/apk/debug/phone-debug.apk
app/tools/fetch_models.sh hi && app/tools/push_models.sh     # once
adb reverse tcp:8000 tcp:8000          # phone reaches the laptop at http://127.0.0.1:8000 over USB
adb shell appops set app.trata SYSTEM_ALERT_WINDOW allow     # bubble over other apps
for p in RECORD_AUDIO ACCESS_FINE_LOCATION CALL_PHONE SEND_SMS POST_NOTIFICATIONS; do adb shell pm grant app.trata android.permission.$p; done
adb shell dumpsys deviceidle whitelist +app.trata
```

**In the app:**
1. Log in (server `http://127.0.0.1:8000`).
2. Go to **Setup**: every check should show ✓. Record the medical profile.
3. Tap **Arm Trata**.

## Demo

| Do | See |
|---|---|
| Phone unlocked on any screen: say **"Trata bachao"** close to the phone | The yellow bubble opens: "Calling for help", then "Tell us what happened · 10s" |
| Speak for 10 s, in any language | The phone sends the SOS and calls +910000000000 |
| Dashboard | The card pops up with a voice alert: caller, medical profile, map, live weather and forecast alerts, quakes nearby; then the English translation, detected language, tone and likely issue (~5–10 s after), plus the audio |
| Dashboard → **Send rescue ACK** (ETA + instruction) | The phone shows it and speaks it in Hindi after the call |
| No mobile data (or the server stopped) | An SMS with the summary and the spoken words goes to the responder, then the call; it uploads automatically when data returns |
| **Cancel** on the bubble, or "Trata ruko" | Nothing is sent |
| Demonstration fallback: volume-down ×3 on the app's Home | Plays the recorded Hindi demo sentence through the same pipeline |
