#!/usr/bin/env python3
"""
Mock of app/API.md v1 for testing the phone app before base/ implements it. NOT the real backend:
in-memory, single process, plain HTTP, stdlib only. Never expose it publicly.

    python3 app/tools/mock_server.py --port 8000 --responder +919800000000
    # phone (debug build): server URL http://<laptop-ip>:8000

Responder actions from another terminal:
    curl -X POST localhost:8000/mock/ack/<sos-id-or-prefix> -d '{"eta_min":15,"instruction":1}'
    curl -X POST localhost:8000/mock/close/<sos-id-or-prefix> -d '{"reason":"resolved"}'
    curl localhost:8000/mock/sos            # everything received
"""
import argparse
import hashlib
import json
import re
import secrets
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.Lock()
USERS = {}      # phone -> {id, phone, name, pw}
TOKENS = {}     # token -> phone
PROFILES = {}   # phone -> profile
SOS = {}        # id -> {owner, request, status, updates: [], update_ids: set}
RESPONDER = None


def now():
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="milliseconds")


def err(code, msg, status):
    return status, {"error": {"code": code, "message": msg}}


def status_obj(s):
    return s["status"]


class H(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):  # no bodies, no tokens in logs
        print(f"{self.command} {self.path.split('?')[0]} -> {args[1] if len(args) > 1 else ''}")

    def _send(self, status, body=None):
        data = b"" if body is None else json.dumps(body, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}")

    def _user(self):
        auth = self.headers.get("Authorization", "")
        return TOKENS.get(auth[7:]) if auth.startswith("Bearer ") else None

    def do_GET(self):
        self._route("GET")

    def do_POST(self):
        self._route("POST")

    def do_PUT(self):
        self._route("PUT")

    def _route(self, method):
        try:
            with LOCK:
                status, body = self._handle(method, self.path.split("?")[0])
        except json.JSONDecodeError:
            status, body = err("invalid_request", "bad JSON", 400)
        self._send(status, body)

    def _find(self, key):
        return SOS.get(key) or next((s for i, s in SOS.items() if i.replace("-", "").startswith(key)), None)

    def _handle(self, m, p):
        # ---- mock responder actions -------------------------------------------------------------------------
        if m == "GET" and p == "/mock/sos":
            return 200, {"items": list(SOS.values())}
        mo = re.fullmatch(r"/mock/(ack|close)/([\w-]+)", p)
        if mo and m == "POST":
            s = self._find(mo.group(2))
            if not s:
                return err("not_found", "no such SOS", 404)
            b = self._body()
            t = now()
            if mo.group(1) == "ack":
                s["status"].update(state="acknowledged" if s["status"]["state"] != "closed" else "closed",
                                   ack={"at": t, "eta_min": b.get("eta_min"), "instruction": int(b.get("instruction", 0))})
            else:
                s["status"].update(state="closed", closed_at=t, close_reason=b.get("reason", "resolved"))
            s["status"]["updated_at"] = t
            return 200, status_obj(s)

        # ---- auth ---------------------------------------------------------------------------------------------
        if m == "POST" and p in ("/api/auth/register", "/api/auth/login"):
            b = self._body()
            phone, pw = b.get("phone", ""), b.get("password", "")
            if not re.fullmatch(r"\+[1-9]\d{7,14}", phone) or len(pw) < 8:
                return err("validation_error", "phone or password invalid", 422)
            h = hashlib.sha256(pw.encode()).hexdigest()  # mock only; the real server must use a slow hash
            if p.endswith("register"):
                if phone in USERS:
                    return err("phone_taken", "already registered", 409)
                USERS[phone] = {"id": "u_" + secrets.token_hex(3), "phone": phone, "name": b.get("name", ""), "pw": h}
                status = 201
            else:
                u = USERS.get(phone)
                if not u or u["pw"] != h:
                    return err("unauthorized", "wrong phone or password", 401)
                status = 200
            tok = secrets.token_urlsafe(32)
            TOKENS[tok] = phone
            u = USERS[phone]
            return status, {"token": tok, "user": {k: u[k] for k in ("id", "phone", "name")}, "responder_phone": RESPONDER}

        phone = self._user()
        if p.startswith("/api/") and phone is None:
            return err("unauthorized", "missing or bad token", 401)
        if m == "POST" and p == "/api/auth/logout":
            for t in [t for t, ph in TOKENS.items() if ph == phone and self.headers["Authorization"].endswith(t)]:
                del TOKENS[t]
            return 204, None
        if m == "GET" and p == "/api/me":
            u = USERS[phone]
            return 200, {"user": {k: u[k] for k in ("id", "phone", "name")}, "profile": PROFILES.get(phone), "responder_phone": RESPONDER}
        if m == "PUT" and p == "/api/me/profile":
            b = self._body()
            PROFILES[phone] = {"medical_flags": b.get("medical_flags", []), "blood_group": b.get("blood_group"), "updated_at": now()}
            return 200, PROFILES[phone]

        # ---- SOS ----------------------------------------------------------------------------------------------
        if m == "POST" and p == "/api/sos":
            b = self._body()
            sid = b.get("id")
            if not sid:
                return err("validation_error", "id required", 422)
            if sid in SOS:
                if SOS[sid]["owner"] != phone:
                    return err("id_conflict", "id belongs to another user", 409)
                return 200, status_obj(SOS[sid])  # idempotent: first write wins
            t = now()
            SOS[sid] = {"owner": phone, "request": b, "updates": [], "update_ids": [],
                        "status": {"id": sid, "state": "open", "received_at": t, "user_safe": False, "ack": None,
                                   "closed_at": None, "close_reason": None, "updated_at": t}}
            f = b.get("fields", {})
            print(f"  NEW SOS {sid[:6]} {b.get('urgency')} {f} transcript={b.get('transcript')!r}")
            return 201, status_obj(SOS[sid])
        mo = re.fullmatch(r"/api/sos/([\w-]+)/(updates|status)", p)
        if mo:
            s = SOS.get(mo.group(1))
            if not s or s["owner"] != phone:
                return err("not_found", "no such SOS", 404)
            if mo.group(2) == "status" and m == "GET":
                return 200, status_obj(s)
            if mo.group(2) == "updates" and m == "POST":
                b = self._body()
                if b.get("id") not in s["update_ids"]:
                    s["update_ids"].append(b.get("id"))
                    s["updates"].append(b)
                    if b.get("user_safe"):
                        s["status"]["user_safe"] = True
                        print(f"  SOS {mo.group(1)[:6]}: USER REPORTS SAFE")
                    s["status"]["updated_at"] = now()
                return 200, status_obj(s)
        return err("not_found", "no route", 404)


def main():
    global RESPONDER
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8000)
    ap.add_argument("--responder", required=True, help="E.164 number the app calls/texts (a team phone; never 112/100/101/102/108)")
    a = ap.parse_args()
    digits = re.sub(r"\D", "", a.responder)
    emergency = {"112", "100", "101", "102", "108"}
    if digits in emergency or (digits.startswith("91") and digits[2:] in emergency):
        raise SystemExit("Refusing an emergency number as the responder phone.")
    if not re.fullmatch(r"\+[1-9]\d{7,14}", a.responder):
        raise SystemExit("Responder phone must be E.164, e.g. +919876543210")
    import sys
    sys.stdout.reconfigure(line_buffering=True)
    RESPONDER = a.responder
    print(f"Mock Trata API on http://0.0.0.0:{a.port} (responder {RESPONDER}). Not for public use.")
    ThreadingHTTPServer(("0.0.0.0", a.port), H).serve_forever()


if __name__ == "__main__":
    main()
