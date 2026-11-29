"""FastAPI app: dashboard page, WebSocket push, ACK commands, local map tiles."""
from __future__ import annotations

import asyncio
import json
import logging
import os
import threading
from contextlib import asynccontextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, Optional, Set

from fastapi import FastAPI, HTTPException, Request, Response, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from . import render
from .engine import Engine

log = logging.getLogger("trata.server")
STATIC = Path(__file__).resolve().parent / "static"


@dataclass
class Settings:
    base_lat: float = float(os.environ.get("TRATA_BASE_LAT", "12.9784"))
    base_lon: float = float(os.environ.get("TRATA_BASE_LON", "77.6408"))
    dev_mode: bool = os.environ.get("TRATA_DEV") == "1"


class AckBody(BaseModel):
    device_id: int
    eta: Optional[int] = None
    instr: int = 0


class DeviceBody(BaseModel):
    device_id: int


class FlagBody(BaseModel):
    value: bool


class LangBody(BaseModel):
    lang: str


class Hub:
    """Fan-out of JSON snapshots to every connected dashboard."""

    def __init__(self) -> None:
        self.clients: Set[WebSocket] = set()
        self.loop: Optional[asyncio.AbstractEventLoop] = None

    async def send_all(self, text: str) -> None:
        for ws in list(self.clients):
            try:
                await ws.send_text(text)
            except Exception:
                self.clients.discard(ws)

    def push_threadsafe(self, text: str) -> None:
        if self.loop and self.clients:
            asyncio.run_coroutine_threadsafe(self.send_all(text), self.loop)


class SmsInBody(BaseModel):
    text: str
    sender: str = ""


class SmsAckBody(BaseModel):
    sid: str
    eta: Optional[int] = None
    instr: int = 0


class SmsCloseBody(BaseModel):
    sid: str
    reason: str = "resolved"


def create_app(engine: Engine, link: Any = None, speech: Any = None, tiles: Any = None,
               settings: Optional[Settings] = None, sms: Any = None, modem: Any = None,
               sms_token: Optional[str] = None) -> FastAPI:
    settings = settings or Settings()
    hub = Hub()

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        hub.loop = asyncio.get_running_loop()

        async def ticker() -> None:  # refreshes "last heard" / "signal lost"
            while True:
                await asyncio.sleep(5)
                if hub.clients:
                    await hub.send_all(state_json())
        task = asyncio.create_task(ticker())
        yield
        task.cancel()

    app = FastAPI(title="Trata base station", lifespan=lifespan)
    app.state.engine, app.state.link, app.state.speech, app.state.hub = engine, link, speech, hub
    push_lock = threading.Lock()

    def state_json() -> str:
        board = engine.board
        return json.dumps({
            "type": "state",
            "now": engine.clock(),
            "victims": render.sort_queue(engine.snapshot(settings.base_lat, settings.base_lon)
                                         + (sms.views(settings.base_lat, settings.base_lon) if sms else [])),
            "sms": {"enabled": sms is not None,
                    "modem": {"port": getattr(modem, "port", None), "connected": bool(modem and modem.connected),
                              "signal": getattr(modem, "signal", None)},
                    "log": sms.log_rows(20) if sms else []},
            "base": {"lat": settings.base_lat, "lon": settings.base_lon},
            "board": {"connected": bool(link and link.connected), "port": getattr(link, "port", None),
                      "hello": board.hello, "fw": board.fw, "sf": board.sf,
                      "last_line_at": board.last_line_at, "last_pong_at": board.last_pong_at},
            "speech": {"backend": getattr(speech, "backend", "none"), "muted": bool(getattr(speech, "muted", False)),
                       "lang": getattr(speech, "lang", "en"),
                       "hindi_available": bool(getattr(speech, "hindi_available", False)),
                       "last": (speech.spoken[-1] if speech and speech.spoken else None)},
            "log": engine.log_lines[-40:],
            "dev": settings.dev_mode,
            "tiles": bool(tiles and tiles.available),
            "instructions": {str(k): {"en": en, "hi": hi} for k, (en, hi) in render.INSTRUCTIONS.items()},
        }, ensure_ascii=False)

    def push() -> None:
        with push_lock:
            hub.push_threadsafe(state_json())

    engine.on_change = lambda event: push()
    if sms is not None:
        sms.on_change = push
    app.state.push = push

    @app.get("/")
    def index() -> FileResponse:
        return FileResponse(STATIC / "index.html", headers={"Cache-Control": "no-store"})

    @app.get("/api/state")
    def api_state() -> Response:
        return Response(state_json(), media_type="application/json")

    @app.websocket("/ws")
    async def ws(websocket: WebSocket) -> None:
        await websocket.accept()
        hub.clients.add(websocket)
        try:
            await websocket.send_text(state_json())
            while True:
                await websocket.receive_text()  # keepalive pings from the page
        except WebSocketDisconnect:
            pass
        finally:
            hub.clients.discard(websocket)

    def _send(line: str) -> None:
        if link is None:
            raise HTTPException(503, "no serial port configured")
        try:
            link.send(line)
        except (ConnectionError, OSError) as e:
            raise HTTPException(503, str(e))

    @app.post("/api/ack")
    def api_ack(body: AckBody) -> Dict[str, Any]:
        try:
            line = engine.rescue_ack_line(body.device_id, body.eta, body.instr)
        except ValueError as e:
            raise HTTPException(400, str(e))
        if engine.db.get_victim(body.device_id) is None:
            raise HTTPException(404, "unknown device")
        _send(line)
        engine.mark_ack_sent(body.device_id, body.eta, body.instr)
        return {"ok": True, "line": line}

    @app.post("/api/ackclr")
    def api_ackclr(body: DeviceBody) -> Dict[str, Any]:
        line = f"ACKCLR {body.device_id:04X}"
        _send(line)
        engine.mark_ack_cleared(body.device_id)
        return {"ok": True, "line": line}

    @app.post("/api/mute")
    def api_mute(body: FlagBody) -> Dict[str, Any]:
        if speech:
            speech.set_muted(body.value)
        push()
        return {"ok": True, "muted": body.value}

    @app.post("/api/lang")
    def api_lang(body: LangBody) -> Dict[str, Any]:
        if speech:
            speech.set_lang(body.lang)
        push()
        return {"ok": True, "speech_lang": getattr(speech, "lang", "en")}

    @app.get("/tiles/{z}/{x}/{y}.{ext}")
    def tile(z: int, x: int, y: int, ext: str) -> Response:
        t = tiles.tile(z, x, y) if tiles else None
        if t is None:
            return Response(status_code=204)
        data, ctype, enc = t
        headers = {"Cache-Control": "max-age=86400"}
        if enc:
            headers["Content-Encoding"] = enc
        return Response(data, media_type=ctype, headers=headers)

    # --- SMS path (mobile network, no internet) -------------------------------------
    def _need_sms() -> Any:
        if sms is None:
            raise HTTPException(503, "SMS desk disabled")
        return sms

    @app.post("/api/sms/inbound")
    async def api_sms_inbound(request: Request) -> Dict[str, Any]:
        """For an SMS-forwarder phone on the LAN, or the dashboard's paste box.

        Accepts JSON or form data. Field names used by common forwarder apps are accepted:
        text|message|msg|body and sender|from|phone|number.
        """
        desk = _need_sms()
        if sms_token and request.headers.get("x-trata-token") != sms_token \
                and request.query_params.get("token") != sms_token:
            raise HTTPException(401, "bad token")
        ctype = request.headers.get("content-type", "")
        data: Dict[str, Any] = {}
        if "json" in ctype:
            data = await request.json()
        else:
            data = dict(await request.form())
        text = next((str(data[k]) for k in ("text", "message", "msg", "body") if data.get(k)), "")
        sender = next((str(data[k]) for k in ("sender", "from", "phone", "number") if data.get(k)), "")
        if not text.strip():
            raise HTTPException(400, "empty SMS text")
        return desk.inbound(sender, text)

    @app.post("/api/sms/ack")
    def api_sms_ack(body: SmsAckBody) -> Dict[str, Any]:
        desk = _need_sms()
        try:
            return {"ok": True, **desk.ack(body.sid.lower(), body.eta, body.instr)}
        except KeyError:
            raise HTTPException(404, "unknown SMS SOS")
        except ValueError as e:
            raise HTTPException(400, str(e))

    @app.post("/api/sms/close")
    def api_sms_close(body: SmsCloseBody) -> Dict[str, Any]:
        desk = _need_sms()
        try:
            return {"ok": True, **desk.close(body.sid.lower(), body.reason)}
        except KeyError:
            raise HTTPException(404, "unknown SMS SOS")

    app.mount("/static", StaticFiles(directory=STATIC), name="static")
    return app
