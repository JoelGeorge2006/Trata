"""
Trata online backend: implements app/API.md v1 (phone app <-> server <-> responder dashboard).

    pip install -r server/requirements.txt
    cp server/.env.example server/.env    # set the responder password + phone
    python -m uvicorn server.trata_server:app --host 0.0.0.0 --port 8000

SQLite, hashed passwords (PBKDF2), hashed device tokens, responder session cookie, login rate limit,
ownership checks on every SOS route, no bodies / tokens / personal data in logs.
"""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Optional

from fastapi import FastAPI, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse, Response

try:
    from . import analysis, storage
except ImportError:  # run as a plain module
    import analysis  # type: ignore
    import storage  # type: ignore

HERE = Path(__file__).resolve().parent


def _load_env(path: Path) -> None:
    if not path.is_file():
        return
    for line in path.read_text().splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


_load_env(HERE / ".env")
_load_env(HERE.parent / ".env")  # repo-root .env (the same file docker compose reads)

EMERGENCY = {"112", "100", "101", "102", "108"}
RESPONDER_USERNAME = os.environ.get("RESPONDER_USERNAME", "responder")
RESPONDER_PASSWORD = os.environ.get("RESPONDER_PASSWORD", "")
RESPONDER_PHONE = os.environ.get("RESPONDER_PHONE", "")
DATABASE_PATH = os.environ.get("DATABASE_PATH", str(HERE / "trata.db"))


def _check_config() -> None:
    global RESPONDER_PASSWORD, RESPONDER_PHONE
    if not RESPONDER_PASSWORD:
        # Zero-config start (`docker compose up`): generate a strong one-time password and print it once.
        RESPONDER_PASSWORD = secrets.token_urlsafe(12)
        print(f"RESPONDER_PASSWORD is not set. Generated dashboard password for this run: {RESPONDER_PASSWORD}", flush=True)
    elif RESPONDER_PASSWORD in {"change-me", "changeme", "password"} or len(RESPONDER_PASSWORD) < 8:
        raise SystemExit("RESPONDER_PASSWORD must be 8+ characters and not a placeholder")
    if not RESPONDER_PHONE:
        print("RESPONDER_PHONE is not set: phones will send SOS over the internet only (no call / SMS fallback).", flush=True)
        return
    digits = re.sub(r"\D", "", RESPONDER_PHONE)
    if digits in EMERGENCY or (digits.startswith("91") and digits[2:] in EMERGENCY):
        raise SystemExit("RESPONDER_PHONE must not be an emergency number (112/100/101/102/108)")
    if not re.fullmatch(r"\+[1-9]\d{7,14}", RESPONDER_PHONE):
        raise SystemExit("RESPONDER_PHONE must be E.164, e.g. +910000000000")


_check_config()


def now() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="milliseconds")


# ---- storage ---------------------------------------------------------------------------------------------------

_db_lock = threading.Lock()
_db = sqlite3.connect(DATABASE_PATH, check_same_thread=False)
_db.row_factory = sqlite3.Row
_db.executescript(
    """
    PRAGMA journal_mode=WAL;
    CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, phone TEXT UNIQUE NOT NULL, name TEXT NOT NULL,
        pw_salt BLOB NOT NULL, pw_hash BLOB NOT NULL, created_at TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS tokens (token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL, device TEXT,
        created_at TEXT NOT NULL, revoked INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE IF NOT EXISTS profiles (user_id TEXT PRIMARY KEY, medical_flags TEXT NOT NULL, blood_group TEXT,
        updated_at TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS sos (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, request TEXT NOT NULL,
        state TEXT NOT NULL, received_at TEXT NOT NULL, user_safe INTEGER NOT NULL DEFAULT 0, ack TEXT,
        closed_at TEXT, close_reason TEXT, updated_at TEXT NOT NULL, last_location TEXT, last_battery_pct INTEGER,
        last_update_at TEXT, sms_fallback_sent INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE IF NOT EXISTS extra (sos_id TEXT PRIMARY KEY, audio_path TEXT, analysis TEXT, context TEXT);
    CREATE TABLE IF NOT EXISTS messages (id TEXT PRIMARY KEY, sos_id TEXT NOT NULL, at TEXT NOT NULL, kind TEXT NOT NULL,
        text TEXT, text_native TEXT, lang TEXT, audio_path TEXT, ready INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE IF NOT EXISTS updates (id TEXT PRIMARY KEY, sos_id TEXT NOT NULL, body TEXT NOT NULL,
        received_at TEXT NOT NULL);
    """
)

# Migrations (after the tables exist, so a fresh database gets them too).
for _sql in ("ALTER TABLE extra ADD COLUMN assessment TEXT",):
    try:
        _db.execute(_sql)
    except sqlite3.OperationalError:
        pass  # column already there


def q(sql: str, args: tuple = (), one: bool = False):
    with _db_lock:
        cur = _db.execute(sql, args)
        _db.commit()
        rows = cur.fetchall()
    return (rows[0] if rows else None) if one else rows


def hash_pw(pw: str, salt: Optional[bytes] = None) -> tuple[bytes, bytes]:
    salt = salt or secrets.token_bytes(16)
    return salt, hashlib.pbkdf2_hmac("sha256", pw.encode(), salt, 200_000)


def sha(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


# ---- helpers ---------------------------------------------------------------------------------------------------

def err(code: str, msg: str, status: int, headers: Optional[dict] = None) -> JSONResponse:
    return JSONResponse({"error": {"code": code, "message": msg}}, status_code=status, headers=headers)


PHONE_RE = re.compile(r"\+[1-9]\d{7,14}")
CRISIS = {"collapse", "flood", "fire", "earthquake", "landslide", "trapped", "medical", "cyclone", "stampede", "gas_leak", "other"}
URGENCY = {"low", "high", "critical"}
_fails: dict[str, list[float]] = {}


def rate_limited(*keys: str) -> bool:
    t = time.time()
    for k in keys:
        _fails[k] = [x for x in _fails.get(k, []) if t - x < 900]
        if len(_fails[k]) >= 5:
            return True
    return False


def record_fail(*keys: str) -> None:
    for k in keys:
        _fails.setdefault(k, []).append(time.time())


def client_ip(req: Request) -> str:
    return req.headers.get("cf-connecting-ip") or (req.client.host if req.client else "?")


def user_from(req: Request) -> Optional[sqlite3.Row]:
    auth = req.headers.get("authorization", "")
    if not auth.lower().startswith("bearer "):
        return None
    t = q("SELECT user_id FROM tokens WHERE token_hash=? AND revoked=0", (sha(auth[7:].strip()),), one=True)
    return q("SELECT * FROM users WHERE id=?", (t["user_id"],), one=True) if t else None


_sessions: dict[str, float] = {}  # responder session token hash -> expiry


def responder_ok(req_or_ws: Any) -> bool:
    tok = req_or_ws.cookies.get("trata_session")
    if not tok:
        return False
    exp = _sessions.get(sha(tok))
    return exp is not None and exp > time.time()


def user_json(u: sqlite3.Row) -> dict:
    return {"id": u["id"], "phone": u["phone"], "name": u["name"]}


def profile_json(user_id: str) -> Optional[dict]:
    p = q("SELECT * FROM profiles WHERE user_id=?", (user_id,), one=True)
    if not p:
        return None
    return {"medical_flags": json.loads(p["medical_flags"]), "blood_group": p["blood_group"], "updated_at": p["updated_at"]}


def messages_json(sid: str) -> list:
    return [{"id": m["id"], "at": m["at"], "kind": m["kind"], "text": m["text"], "text_native": m["text_native"],
             "lang": m["lang"], "has_audio": bool(m["audio_path"]), "ready": bool(m["ready"])}
            for m in q("SELECT * FROM messages WHERE sos_id=? ORDER BY at", (sid,))]


def status_json(s: sqlite3.Row) -> dict:
    return {"messages": messages_json(s["id"]),
        "id": s["id"], "state": s["state"], "received_at": s["received_at"], "user_safe": bool(s["user_safe"]),
        "ack": json.loads(s["ack"]) if s["ack"] else None, "closed_at": s["closed_at"], "close_reason": s["close_reason"],
        "updated_at": s["updated_at"],
    }


AUDIO_DIR = Path(os.environ.get("AUDIO_DIR", str(HERE / "audio")))
AUDIO_DIR.mkdir(parents=True, exist_ok=True)


def extra(sid: str) -> dict:
    e = q("SELECT * FROM extra WHERE sos_id=?", (sid,), one=True)
    if not e:
        return {"has_audio": False, "analysis": None, "context": None, "assessment": None}
    return {"has_audio": bool(e["audio_path"]), "analysis": json.loads(e["analysis"]) if e["analysis"] else None,
            "context": json.loads(e["context"]) if e["context"] else None,
            "assessment": json.loads(e["assessment"]) if e["assessment"] else None}


def nearby_cases(sid: str) -> list:
    """Crisis labels of OTHER SOS within ~2 km in the last 24 h."""
    me = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not me:
        return []
    loc = json.loads(me["request"]).get("location") or {}
    if not isinstance(loc.get("lat"), (int, float)):
        return []
    out = []
    since = datetime.fromtimestamp(time.time() - 86400, timezone.utc).astimezone().isoformat()
    for o in q("SELECT * FROM sos WHERE id<>? AND received_at>?", (sid, since)):
        r = json.loads(o["request"])
        l2 = r.get("location") or {}
        if isinstance(l2.get("lat"), (int, float)) and abs(l2["lat"] - loc["lat"]) < 0.018 and abs(l2["lon"] - loc["lon"]) < 0.018:
            ex = extra(o["id"])
            out.append(((ex.get("analysis") or {}).get("issue") or {}).get("label") or (r.get("fields") or {}).get("crisis"))
    return out


def assess(sid: str) -> None:
    s = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not s:
        return
    req, ex = json.loads(s["request"]), extra(sid)
    an, ctx = ex.get("analysis") or {}, ex.get("context") or {}
    near = nearby_cases(sid)
    med = (req.get("medical") or {}).get("medical_flags") or ((profile_json(s["user_id"]) or {}).get("medical_flags") or [])
    sev = analysis.severity(req.get("urgency"), req.get("fields") or {}, (an.get("speech") or {}).get("english", ""),
                            an.get("tone") or {}, med, ctx, near)
    dis = analysis.disaster((an.get("issue") or {}).get("label") or (req.get("fields") or {}).get("crisis"), ctx, near)
    set_extra(sid, assessment={"severity": sev, "disaster": dis, "nearby": near})


def set_extra(sid: str, **kv) -> None:
    q("INSERT OR IGNORE INTO extra(sos_id) VALUES(?)", (sid,))
    for k, v in kv.items():
        q(f"UPDATE extra SET {k}=? WHERE sos_id=?", (v if isinstance(v, (str, type(None))) else json.dumps(v, ensure_ascii=False), sid))


def push(kind: str, sid: str) -> None:
    """Broadcast from a worker thread."""
    if _loop:
        asyncio.run_coroutine_threadsafe(broadcast(kind, sid), _loop)


def bg_context(sid: str, lat: float, lon: float) -> None:
    set_extra(sid, context=analysis.context(lat, lon))
    assess(sid)
    push("sos.updated", sid)


def bg_audio(sid: str, ref: str) -> None:
    s = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not s:
        return
    req = json.loads(s["request"])
    set_extra(sid, analysis={"status": "analysing"})
    push("sos.updated", sid)
    with storage.local_copy(ref) as path:  # S3: temp download, always removed
        if not path:
            set_extra(sid, analysis={"status": "error", "error": "audio unavailable"})
            push("sos.updated", sid)
            return
        sp = analysis.speech(path, req.get("transcript"), req.get("language") or "hi")
        tn = analysis.tone(path, sp.get("words_per_sec"))
    ctx = extra(sid).get("context") or {}
    isu = analysis.issue(sp.get("english", ""), (req.get("fields") or {}).get("crisis"), ctx)
    set_extra(sid, analysis={"status": "done", "speech": sp, "tone": tn, "issue": isu})
    assess(sid)
    print(f"{now()} SOS {sid[:6]} analysed: {sp.get('language')} tone={tn.get('label')} issue={isu.get('label')}")
    push("sos.updated", sid)


def card_json(s: sqlite3.Row) -> dict:
    u = q("SELECT * FROM users WHERE id=?", (s["user_id"],), one=True)
    req = json.loads(s["request"])
    return {**extra(s["id"]), "profile": profile_json(s["user_id"]),
        **req, **status_json(s), "source": "internet",
        "user": {"name": u["name"], "phone": u["phone"]} if u else None,
        "last_location": json.loads(s["last_location"]) if s["last_location"] else req.get("location"),
        "last_battery_pct": s["last_battery_pct"], "last_update_at": s["last_update_at"],
        "sms_fallback_sent": bool(s["sms_fallback_sent"]),
        "timeline": timeline(s),
    }


def timeline(s: sqlite3.Row) -> list:
    """What happened to this SOS, in order (for the dashboard)."""
    req = json.loads(s["request"])
    ev = [{"at": req.get("created_at"), "what": f"SOS raised on the phone ({req.get('trigger', '?').replace('_', ' ')})"},
          {"at": s["received_at"], "what": "Received by the base station over the internet"}]
    if s["sms_fallback_sent"]:
        ev.append({"at": req.get("created_at"), "what": "No internet at first: summary + words sent by SMS"})
    ups = q("SELECT body, received_at FROM updates WHERE sos_id=? ORDER BY received_at", (s["id"],))
    locs = [u for u in ups if json.loads(u["body"]).get("location")]
    if locs:
        ev.append({"at": locs[-1]["received_at"], "what": f"{len(locs)} live location update(s)"})
    for u in ups:
        b = json.loads(u["body"])
        if b.get("user_safe"):
            ev.append({"at": u["received_at"], "what": "Caller reported: I am safe"})
    if s["ack"]:
        a = json.loads(s["ack"])
        ev.append({"at": a.get("at"), "what": f"Rescue ACK sent · ETA {a.get('eta_min') if a.get('eta_min') is not None else '?'} min"})
    if s["closed_at"]:
        ev.append({"at": s["closed_at"], "what": f"Closed ({s['close_reason']})"})
    return sorted([e for e in ev if e["at"]], key=lambda e: e["at"])


URG_RANK = {"critical": 0, "high": 1, "low": 2}

# ---- app -------------------------------------------------------------------------------------------------------

app = FastAPI(title="Trata API", version="1", docs_url=None, redoc_url=None, openapi_url=None)
_sockets: set[WebSocket] = set()
_loop: Optional[asyncio.AbstractEventLoop] = None


@app.on_event("startup")
async def _startup() -> None:
    global _loop
    _loop = asyncio.get_running_loop()
    threading.Thread(target=analysis.warm_up, daemon=True).start()
    print(f"Trata API ready. Responder login '{RESPONDER_USERNAME}', responder phone ends ...{RESPONDER_PHONE[-4:] or 'unset'}")


async def broadcast(kind: str, sos_id: str) -> None:
    s = q("SELECT * FROM sos WHERE id=?", (sos_id,), one=True)
    if not s:
        return
    msg = json.dumps({"type": kind, "sos": card_json(s)}, ensure_ascii=False)
    for ws in list(_sockets):
        try:
            await ws.send_text(msg)
        except Exception:
            _sockets.discard(ws)


async def body(req: Request) -> Any:
    try:
        return await req.json()
    except Exception:
        return None


# ---- user auth -------------------------------------------------------------------------------------------------

def auth_response(u: sqlite3.Row, device: str, status: int) -> JSONResponse:
    tok = secrets.token_urlsafe(32)
    q("INSERT INTO tokens(token_hash,user_id,device,created_at) VALUES(?,?,?,?)", (sha(tok), u["id"], device[:80], now()))
    return JSONResponse({"token": tok, "user": user_json(u), "responder_phone": RESPONDER_PHONE or None}, status_code=status)


@app.post("/api/auth/register")
async def register(req: Request):
    b = await body(req) or {}
    phone, pw, name = str(b.get("phone", "")), str(b.get("password", "")), str(b.get("name", "")).strip()
    if not PHONE_RE.fullmatch(phone) or len(pw) < 8 or not name or len(name) > 80:
        return err("validation_error", "phone (E.164), password (8+) and name are required", 422)
    if q("SELECT 1 FROM users WHERE phone=?", (phone,), one=True):
        return err("phone_taken", "this phone number is already registered", 409)
    salt, h = hash_pw(pw)
    uid = "u_" + secrets.token_hex(4)
    q("INSERT INTO users VALUES(?,?,?,?,?,?)", (uid, phone, name, salt, h, now()))
    return auth_response(q("SELECT * FROM users WHERE id=?", (uid,), one=True), str(b.get("device_name", "")), 201)


@app.post("/api/auth/login")
async def login(req: Request):
    b = await body(req) or {}
    phone, pw = str(b.get("phone", "")), str(b.get("password", ""))
    keys = (f"p:{phone}", f"ip:{client_ip(req)}")
    if rate_limited(*keys):
        return err("rate_limited", "too many attempts", 429, {"Retry-After": "900"})
    u = q("SELECT * FROM users WHERE phone=?", (phone,), one=True)
    if not u or not hmac.compare_digest(hash_pw(pw, u["pw_salt"])[1], u["pw_hash"]):
        record_fail(*keys)
        return err("unauthorized", "wrong phone number or password", 401)
    return auth_response(u, str(b.get("device_name", "")), 200)


@app.post("/api/auth/logout")
async def logout(req: Request):
    u = user_from(req)
    if not u:
        return err("unauthorized", "missing or bad token", 401)
    q("UPDATE tokens SET revoked=1 WHERE token_hash=?", (sha(req.headers["authorization"][7:].strip()),))
    return Response(status_code=204)


@app.get("/api/me")
async def me(req: Request):
    u = user_from(req)
    if not u:
        return err("unauthorized", "missing or bad token", 401)
    return {"user": user_json(u), "profile": profile_json(u["id"]), "responder_phone": RESPONDER_PHONE or None}


@app.put("/api/me/profile")
async def put_profile(req: Request):
    u = user_from(req)
    if not u:
        return err("unauthorized", "missing or bad token", 401)
    b = await body(req) or {}
    flags = [str(f) for f in (b.get("medical_flags") or [])][:16]
    q("INSERT OR REPLACE INTO profiles VALUES(?,?,?,?)", (u["id"], json.dumps(flags), b.get("blood_group"), now()))
    return profile_json(u["id"])


# ---- SOS (user) ------------------------------------------------------------------------------------------------

@app.post("/api/sos")
async def create_sos(req: Request):
    u = user_from(req)
    if not u:
        return err("unauthorized", "missing or bad token", 401)
    b = await body(req)
    if not isinstance(b, dict) or not re.fullmatch(r"[0-9a-fA-F-]{8,64}", str(b.get("id", ""))):
        return err("validation_error", "id (uuid) required", 422)
    f = b.get("fields") or {}
    if b.get("urgency") not in URGENCY or (f.get("crisis") is not None and f.get("crisis") not in CRISIS):
        return err("validation_error", "bad urgency or crisis", 422)
    sid = b["id"]
    existing = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if existing:
        if existing["user_id"] != u["id"]:
            return err("id_conflict", "id belongs to another user", 409)
        return JSONResponse(status_json(existing), status_code=200)  # idempotent: first write wins
    t = now()
    q(
        "INSERT INTO sos(id,user_id,request,state,received_at,updated_at,last_battery_pct,sms_fallback_sent) VALUES(?,?,?,?,?,?,?,?)",
        (sid, u["id"], json.dumps(b, ensure_ascii=False), "open", t, t, b.get("battery_pct"), int(bool(b.get("sms_fallback_sent")))),
    )
    print(f"{t} NEW SOS {sid[:6]} urgency={b.get('urgency')} crisis={f.get('crisis')}")
    loc = b.get("location") or {}
    if isinstance(loc.get("lat"), (int, float)) and isinstance(loc.get("lon"), (int, float)):
        threading.Thread(target=bg_context, args=(sid, float(loc["lat"]), float(loc["lon"])), daemon=True).start()
    else:
        threading.Thread(target=lambda: (assess(sid), push("sos.updated", sid)), daemon=True).start()
    await broadcast("sos.created", sid)
    return JSONResponse(status_json(q("SELECT * FROM sos WHERE id=?", (sid,), one=True)), status_code=201)


def owned(req: Request, sid: str):
    u = user_from(req)
    if not u:
        return None, err("unauthorized", "missing or bad token", 401)
    s = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not s or s["user_id"] != u["id"]:
        return None, err("not_found", "no such SOS", 404)
    return s, None


@app.post("/api/sos/{sid}/updates")
async def sos_update(sid: str, req: Request):
    s, e = owned(req, sid)
    if e:
        return e
    b = await body(req) or {}
    uid = str(b.get("id", ""))
    if not uid:
        return err("validation_error", "update id required", 422)
    if not q("SELECT 1 FROM updates WHERE id=?", (uid,), one=True):
        t = now()
        q("INSERT INTO updates VALUES(?,?,?,?)", (uid, sid, json.dumps(b), t))
        sets, args = ["updated_at=?", "last_update_at=?"], [t, t]
        if b.get("location"):
            sets.append("last_location=?"); args.append(json.dumps(b["location"]))
        if b.get("battery_pct") is not None:
            sets.append("last_battery_pct=?"); args.append(int(b["battery_pct"]))
        if b.get("user_safe"):
            sets.append("user_safe=1")
            print(f"{t} SOS {sid[:6]} user reports SAFE")
        if b.get("sms_fallback_sent"):
            sets.append("sms_fallback_sent=1")
        q(f"UPDATE sos SET {', '.join(sets)} WHERE id=?", (*args, sid))
        await broadcast("sos.updated", sid)
    return status_json(q("SELECT * FROM sos WHERE id=?", (sid,), one=True))


@app.post("/api/sos/{sid}/audio")
async def sos_audio(sid: str, req: Request):
    """The 10 s SOS message (16-bit WAV). Stored, then translated + analysed in the background."""
    s, e = owned(req, sid)
    if e:
        return e
    data = await req.body()
    if len(data) < 44 or len(data) > 3_000_000 or data[:4] != b"RIFF":
        return err("validation_error", "expected a WAV up to 3 MB", 422)
    try:
        ref = await asyncio.to_thread(storage.save, AUDIO_DIR, f"{sid}.wav", data, "audio/wav")
    except Exception as ex:
        print(f"{now()} audio store failed for {sid[:6]}: {type(ex).__name__}")
        return err("storage_error", "could not store audio, retry", 503)
    set_extra(sid, audio_path=ref)
    threading.Thread(target=bg_audio, args=(sid, ref), daemon=True).start()
    await broadcast("sos.updated", sid)
    return status_json(s)


@app.get("/api/sos/{sid}/audio")
async def get_audio(sid: str, req: Request):
    if not responder_ok(req):
        return err("forbidden", "responder login required", 403)
    e = q("SELECT audio_path FROM extra WHERE sos_id=?", (sid,), one=True)
    data = await asyncio.to_thread(storage.read, e["audio_path"] if e else None)
    if data is None:
        return err("not_found", "no audio", 404)
    return Response(data, media_type="audio/wav")


def bg_message(mid: str, sid: str) -> None:
    m = q("SELECT * FROM messages WHERE id=?", (mid,), one=True)
    s = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not m or not s:
        return
    lang = (json.loads(s["request"]).get("language") or "hi")[:5]
    text = m["text"] or ""
    if not text and m["audio_path"]:
        with storage.local_copy(m["audio_path"]) as path:
            text = analysis.transcribe_any(path) if path else ""
    native = analysis.translate(text, lang) if text else None
    q("UPDATE messages SET text=?, text_native=?, lang=?, ready=1 WHERE id=?", (text, native or text, lang, mid))
    q("UPDATE sos SET updated_at=? WHERE id=?", (now(), sid))
    push("sos.updated", sid)


@app.post("/api/sos/{sid}/messages")
async def post_message(sid: str, req: Request):
    """Responder -> caller: a typed text (JSON {"text"}) or a voice note (audio/* body). Delivered to the phone by its status
    poll even if the call was not picked up; the phone plays the voice, then speaks the translation in the caller's language."""
    if not responder_ok(req):
        return err("forbidden", "responder login required", 403)
    if not q("SELECT 1 FROM sos WHERE id=?", (sid,), one=True):
        return err("not_found", "no such SOS", 404)
    mid = secrets.token_hex(8)
    ctype = req.headers.get("content-type", "")
    if ctype.startswith("audio/"):
        data = await req.body()
        if not 100 < len(data) < 5_000_000:
            return err("validation_error", "audio must be 100 B - 5 MB", 422)
        ext = "webm" if "webm" in ctype else "ogg" if "ogg" in ctype else "m4a" if ("mp4" in ctype or "m4a" in ctype) else "wav"
        try:
            ref = await asyncio.to_thread(storage.save, AUDIO_DIR, f"msg-{mid}.{ext}", data, ctype.split(";")[0])
        except Exception as ex:
            print(f"{now()} message audio store failed: {type(ex).__name__}")
            return err("storage_error", "could not store audio, retry", 503)
        q("INSERT INTO messages(id,sos_id,at,kind,audio_path) VALUES(?,?,?,?,?)", (mid, sid, now(), "voice", ref))
    else:
        b = await body(req) or {}
        text = str(b.get("text", "")).strip()[:500]
        if not text:
            return err("validation_error", "text required", 422)
        q("INSERT INTO messages(id,sos_id,at,kind,text) VALUES(?,?,?,?,?)", (mid, sid, now(), "text", text))
    threading.Thread(target=bg_message, args=(mid, sid), daemon=True).start()
    await broadcast("sos.updated", sid)
    return {"id": mid}


@app.get("/api/sos/{sid}/messages/{mid}/audio")
async def message_audio(sid: str, mid: str, req: Request):
    if not responder_ok(req):
        s, e = owned(req, sid)
        if e:
            return e
    m = q("SELECT * FROM messages WHERE id=? AND sos_id=?", (mid, sid), one=True)
    data = await asyncio.to_thread(storage.read, m["audio_path"] if m else None)
    if data is None:
        return err("not_found", "no audio", 404)
    mt = {"webm": "audio/webm", "ogg": "audio/ogg", "m4a": "audio/mp4", "wav": "audio/wav"}.get(m["audio_path"].rsplit(".", 1)[-1], "application/octet-stream")
    return Response(data, media_type=mt)


@app.get("/api/sos/{sid}/status")
async def sos_status(sid: str, req: Request):
    s, e = owned(req, sid)
    return e or status_json(s)


# ---- responder -------------------------------------------------------------------------------------------------

@app.post("/api/responder/login")
async def responder_login(req: Request):
    b = await body(req) or {}
    keys = (f"r:{b.get('username')}", f"rip:{client_ip(req)}")
    if rate_limited(*keys):
        return err("rate_limited", "too many attempts", 429, {"Retry-After": "900"})
    if not (hmac.compare_digest(str(b.get("username", "")), RESPONDER_USERNAME) and
            hmac.compare_digest(str(b.get("password", "")), RESPONDER_PASSWORD)):
        record_fail(*keys)
        return err("unauthorized", "wrong username or password", 401)
    tok = secrets.token_urlsafe(32)
    _sessions[sha(tok)] = time.time() + 12 * 3600
    r = Response(status_code=204)
    secure = req.url.scheme == "https" or req.headers.get("x-forwarded-proto") == "https"
    r.set_cookie("trata_session", tok, httponly=True, secure=secure, samesite="strict", max_age=12 * 3600)
    return r


@app.get("/api/responder/demo")
async def responder_demo():
    """Demo mode only (DEMO_LOGIN=1): the login page shows and pre-fills the responder credentials."""
    if os.environ.get("DEMO_LOGIN", "").lower() not in {"1", "true", "yes"}:
        return err("not_found", "demo login disabled", 404)
    return {"username": RESPONDER_USERNAME, "password": RESPONDER_PASSWORD}


@app.post("/api/responder/logout")
async def responder_logout(req: Request):
    tok = req.cookies.get("trata_session")
    if tok:
        _sessions.pop(sha(tok), None)
    r = Response(status_code=204)
    r.delete_cookie("trata_session")
    return r


@app.get("/api/sos")
async def list_sos(req: Request, state: Optional[str] = None):
    if not responder_ok(req):
        return err("forbidden", "responder login required", 403)
    rows = q("SELECT * FROM sos" + (" WHERE state=?" if state else ""), (state,) if state else ())
    cards = [card_json(s) for s in rows]
    cards.sort(key=lambda c: c.get("received_at") or "", reverse=True)
    cards.sort(key=lambda c: (c["state"] == "closed", URG_RANK.get(c.get("urgency"), 3)))
    return {"items": cards}


@app.post("/api/sos/{sid}/ack")
async def ack(sid: str, req: Request):
    if not responder_ok(req):
        return err("forbidden", "responder login required", 403)
    s = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not s:
        return err("not_found", "no such SOS", 404)
    b = await body(req) or {}
    eta = b.get("eta_min")
    instr = int(b.get("instruction", 0) or 0)
    if (eta is not None and not (isinstance(eta, int) and 0 <= eta <= 254)) or not 0 <= instr <= 8:
        return err("validation_error", "eta_min 0-254 or null, instruction 0-8", 422)
    t = now()
    state = "closed" if s["state"] == "closed" else "acknowledged"
    q("UPDATE sos SET ack=?, state=?, updated_at=? WHERE id=?", (json.dumps({"at": t, "eta_min": eta, "instruction": instr}), state, t, sid))
    await broadcast("sos.updated", sid)
    return status_json(q("SELECT * FROM sos WHERE id=?", (sid,), one=True))


@app.post("/api/sos/{sid}/close")
async def close(sid: str, req: Request):
    if not responder_ok(req):
        return err("forbidden", "responder login required", 403)
    s = q("SELECT * FROM sos WHERE id=?", (sid,), one=True)
    if not s:
        return err("not_found", "no such SOS", 404)
    b = await body(req) or {}
    reason = b.get("reason", "resolved")
    if reason not in {"resolved", "user_safe", "false_alarm", "duplicate"}:
        return err("validation_error", "bad reason", 422)
    t = now()
    q("UPDATE sos SET state='closed', closed_at=?, close_reason=?, updated_at=? WHERE id=?", (t, reason, t, sid))
    await broadcast("sos.updated", sid)
    return status_json(q("SELECT * FROM sos WHERE id=?", (sid,), one=True))


@app.websocket("/ws")
async def ws(websocket: WebSocket):
    if not responder_ok(websocket):
        await websocket.close(code=4403)
        return
    await websocket.accept()
    _sockets.add(websocket)
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        pass
    finally:
        _sockets.discard(websocket)


@app.get("/healthz")
async def healthz(deep: bool = False):
    """Liveness (cheap, for the load balancer / Docker). ?deep=1 also checks the database and S3."""
    out = {"ok": True, "time": now()}
    if deep:
        try:
            q("SELECT 1", one=True)
            out["db_ok"] = True
        except Exception:
            out.update(ok=False, db_ok=False)
        out.update(await asyncio.to_thread(storage.check))
        out["whisper_loaded"] = analysis.whisper_loaded()
        if out.get("s3_ok") is False:
            out["ok"] = False
    return out


@app.get("/dash.css")
async def dash_css():
    return FileResponse(HERE / "dash.css", media_type="text/css")


@app.get("/logo.jpg")
async def logo():
    return FileResponse(HERE / "logo.jpg", media_type="image/jpeg")


@app.get("/")
async def responder_page():
    """Minimal fallback responder console (the real dashboard is built separately)."""
    return FileResponse(HERE / "responder.html")
