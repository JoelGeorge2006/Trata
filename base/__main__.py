"""python -m base --port <serial device or sim pty> [--http 8000] [--db base/trata.db]

Examples:
    .venv/bin/python -m base --port /dev/cu.usbserial-0001
    .venv/bin/python -m base --port "$(.venv/bin/python -m sim demo30)"
    TRATA_SERIAL=/dev/ttys004 .venv/bin/python -m base
"""
from __future__ import annotations

import argparse
import logging
import os
import sys
import webbrowser

import uvicorn

from .db import DEFAULT_DB, Database
from .engine import Engine
from .serial_link import SerialLink
from .server import Settings, create_app
from .sms import SmsModem
from .sms_desk import SmsDesk
from .speech import SpeechQueue
from .tiles import DEFAULT_MBTILES, MBTiles


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="python -m base", description="Trata base station")
    ap.add_argument("--port", default=os.environ.get("TRATA_SERIAL"),
                    help="serial device of the base board, or a sim pty (env TRATA_SERIAL)")
    ap.add_argument("--http", type=int, default=int(os.environ.get("TRATA_HTTP_PORT", "8000")),
                    help="dashboard port (default 8000)")
    ap.add_argument("--host", default=os.environ.get("TRATA_HOST", "127.0.0.1"),
                    help="dashboard bind address (default 127.0.0.1; 0.0.0.0 to let an SMS-forwarder phone on the LAN post)")
    ap.add_argument("--db", default=str(DEFAULT_DB), help="SQLite file (env TRATA_DB)")
    ap.add_argument("--tiles", default=os.environ.get("TRATA_MBTILES", str(DEFAULT_MBTILES)), help="MBTiles file")
    ap.add_argument("--speech", default=os.environ.get("TRATA_SPEECH", "auto"),
                    choices=["auto", "piper", "say", "none"], help="speech backend (default auto)")
    ap.add_argument("--base-lat", type=float, default=None, help="base location (env TRATA_BASE_LAT)")
    ap.add_argument("--base-lon", type=float, default=None, help="base location (env TRATA_BASE_LON)")
    ap.add_argument("--sms-port", default=os.environ.get("TRATA_SMS_PORT"),
                    help="serial port of a GSM modem for the SMS path (env TRATA_SMS_PORT); optional")
    ap.add_argument("--sms-baud", type=int, default=int(os.environ.get("TRATA_SMS_BAUD", "115200")))
    ap.add_argument("--sms-token", default=os.environ.get("TRATA_SMS_TOKEN"),
                    help="shared secret for POST /api/sms/inbound (header X-Trata-Token or ?token=)")
    ap.add_argument("--open", action="store_true", help="open the dashboard in the default browser")
    args = ap.parse_args(argv)

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s %(levelname)s %(message)s")
    log = logging.getLogger("trata")
    if not args.port and not args.sms_port:
        log.warning("no LoRa serial port (--port): running the SMS / dashboard side only")

    # Fail fast (before touching the serial port, which would start a sim scenario) if the
    # dashboard port is taken, e.g. by a base that is still running.
    import socket
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            probe.bind((args.host, args.http))
        except OSError as e:
            log.error("cannot listen on %s:%d (%s). Is another base running? Stop it or use --http.",
                      args.host, args.http, e)
            return 2

    settings = Settings()
    if args.base_lat is not None:
        settings.base_lat = args.base_lat
    if args.base_lon is not None:
        settings.base_lon = args.base_lon

    tiles = MBTiles(args.tiles)
    if not tiles.available:
        log.warning("no map tiles at %s; run base/tiles/fetch_tiles.sh (the map will be blank)", args.tiles)

    db = Database(args.db)
    speech = SpeechQueue(args.speech)
    engine = Engine(db, announce=speech.say)
    link = SerialLink(args.port, on_line=engine.handle_line) if args.port else None
    desk = SmsDesk(db, announce=speech.say)
    modem = SmsModem(args.sms_port, on_sms=desk.inbound, baud=args.sms_baud) if args.sms_port else None
    if modem:
        desk.send = modem.send
    app = create_app(engine, link=link, speech=speech, tiles=tiles, settings=settings, sms=desk, modem=modem,
                     sms_token=args.sms_token)
    if link:
        link.on_status = lambda connected: app.state.push()
        engine.board.port = args.port
        link.start()
    if modem:
        modem.start()

    url = f"http://{args.host}:{args.http}/"
    log.info("dashboard: %s  serial: %s  db: %s  speech: %s", url, args.port, args.db, speech.backend)
    if args.open:
        webbrowser.open(url)
    try:
        uvicorn.run(app, host=args.host, port=args.http, log_level="warning")
    finally:
        if link:
            link.stop()
        if modem:
            modem.stop()
        speech.close()
        db.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
