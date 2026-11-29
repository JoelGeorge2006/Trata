"""HTTP/WebSocket layer, and a full run over a real pty: sim -> SerialLink -> Engine -> API."""
import time
from pathlib import Path

from fastapi.testclient import TestClient

from base.db import Database
from base.engine import Engine
from base.serial_link import SerialLink
from base.server import Settings, create_app
from base.tiles import MBTiles
from sim.board import PtyBoard
from sim.scenarios import VEC, Step

DEMO = 0x4A2F
SETTINGS = Settings(base_lat=12.9784, base_lon=77.6408, dev_mode=False)


class FakeLink:
    def __init__(self, connected=True):
        self.sent, self.connected, self.port = [], connected, "/dev/fake"

    def send(self, line):
        if not self.connected:
            raise ConnectionError("not connected")
        self.sent.append(line)


class FakeSpeech:
    backend, lang, hindi_available, muted = "none", "en", True, False

    def __init__(self):
        self.spoken = []

    def set_muted(self, m):
        self.muted = m

    def set_lang(self, lang):
        self.lang = lang


def make(link=None, tiles=None):
    engine = Engine(Database(":memory:"))
    speech = FakeSpeech()
    app = create_app(engine, link=link, speech=speech, tiles=tiles, settings=SETTINGS)
    return engine, speech, TestClient(app)


def test_state_ack_and_errors():
    link = FakeLink()
    engine, speech, client = make(link)
    engine.handle_line(f"RX {VEC['demo_sos']} rssi=-61 snr=9.8 t=1")
    s = client.get("/api/state").json()
    assert s["victims"][0]["counts_line"]["en"] == "3 people · 1 injured · Floor 3"
    assert s["board"]["connected"] is True and s["tiles"] is False
    assert s["instructions"]["1"]["en"] == "Help is on the way. Stay where you are."

    r = client.post("/api/ack", json={"device_id": DEMO, "eta": 15, "instr": 1})
    assert r.status_code == 200 and r.json()["line"] == "ACK 4A2F 2 15 1"
    assert link.sent == ["ACK 4A2F 2 15 1"]
    assert client.get("/api/state").json()["victims"][0]["ack"]["state"] == "sent"
    engine.handle_line("TXOK 4A2F 9 2")
    assert client.get("/api/state").json()["victims"][0]["ack"]["state"] == "delivered"

    assert client.post("/api/ack", json={"device_id": DEMO, "eta": None, "instr": 0}).json()["line"] == \
        "ACK 4A2F 2 255 0"
    assert client.post("/api/ack", json={"device_id": DEMO, "eta": 300, "instr": 1}).status_code == 400
    assert client.post("/api/ack", json={"device_id": 0x1234, "eta": 1, "instr": 1}).status_code == 404
    assert client.post("/api/ackclr", json={"device_id": DEMO}).json()["line"] == "ACKCLR 4A2F"

    link.connected = False
    assert client.post("/api/ack", json={"device_id": DEMO, "eta": 5, "instr": 1}).status_code == 503


def test_mute_lang_and_websocket_snapshot():
    engine, speech, client = make(FakeLink())
    with client:  # runs the lifespan, which hooks the event loop used for pushes
        _ws_checks(engine, speech, client)


def _ws_checks(engine, speech, client):
    client.post("/api/mute", json={"value": True})
    client.post("/api/lang", json={"lang": "hi"})
    assert speech.muted and speech.lang == "hi"
    with client.websocket_connect("/ws") as ws:
        first = ws.receive_json()
        assert first["type"] == "state" and first["victims"] == []
        engine.handle_line(f"RX {VEC['demo_sos']} rssi=-61 snr=9.8 t=1")
        msg = ws.receive_json()
        while not msg["victims"]:
            msg = ws.receive_json()
        assert msg["victims"][0]["dev_hex"] == "4A2F"


def test_index_and_vendored_assets_are_local():
    _, _, client = make()
    html = client.get("/").text
    assert "http://" not in html and "https://" not in html  # no CDN
    for path in ("/static/app.js", "/static/style.css", "/static/vendor/leaflet/leaflet.js",
                 "/static/vendor/leaflet/leaflet.css", "/static/vendor/protomaps-leaflet/protomaps-leaflet.js"):
        assert client.get(path).status_code == 200, path


def test_tiles_missing_file_returns_204(tmp_path):
    _, _, client = make(tiles=MBTiles(tmp_path / "none.mbtiles"))
    assert client.get("/tiles/15/23447/15237.mvt").status_code == 204


def test_tiles_served_from_mbtiles(tmp_path):
    import gzip
    import sqlite3
    p = tmp_path / "t.mbtiles"
    con = sqlite3.connect(p)
    con.executescript("CREATE TABLE metadata (name text, value text);"
                      "CREATE TABLE tiles (zoom_level int, tile_column int, tile_row int, tile_data blob);"
                      "INSERT INTO metadata VALUES ('format', 'pbf');")
    con.execute("INSERT INTO tiles VALUES (15, 23447, ?, ?)", ((1 << 15) - 1 - 15237, gzip.compress(b"tile")))
    con.commit()
    con.close()
    _, _, client = make(tiles=MBTiles(p))
    r = client.get("/tiles/15/23447/15237.mvt")
    assert r.status_code == 200 and r.content == b"tile"  # client un-gzips
    assert r.headers["content-encoding"] == "gzip"


def test_end_to_end_over_a_real_pty(tmp_path):
    steps = [Step(0.2, VEC["demo_sos"]), Step(0.6, VEC["demo_sos_confirmed"]),
             Step(1.0, VEC["crc_bit_flip_byte13"]), Step(1.4, VEC["demo_beacon_dead_life"]),
             Step(2.6, VEC["demo_profile"])]
    board = PtyBoard(steps, speed=1.0, log=lambda s: None)
    import threading
    th = threading.Thread(target=board.run, daemon=True)
    th.start()
    spoken = []
    engine = Engine(Database(tmp_path / "e2e.db"), announce=spoken.append)
    link = SerialLink(board.path, on_line=engine.handle_line).start()
    try:
        deadline = time.time() + 8
        while time.time() < deadline and not any("forced_beacon" in a.triggers for a in spoken):
            time.sleep(0.05)
        link.send(engine.rescue_ack_line(DEMO, 15, 1))
        engine.mark_ack_sent(DEMO, 15, 1)
        while time.time() < deadline and engine.db.get_victim(DEMO)["operator_status"] != "delivered":
            time.sleep(0.05)
    finally:
        link.stop()
        board.stop()
        th.join(2)
        board.close()
    assert engine.board.sf == "9"
    v = engine.db.get_victim(DEMO)
    assert v["operator_status"] == "delivered" and v["rescue_ack_level"] == 2
    assert [a.triggers for a in spoken] == [["new_victim"], ["confirmed"], ["forced_beacon", "signs_of_life"]]
    rows = engine.db.packets()
    assert len(rows) == 5 and sum(1 - r["crc_ok"] for r in rows) == 1
    assert "PING" in board.logic.host_lines and "ACK 4A2F 2 15 1" in board.logic.host_lines
    assert Path(tmp_path / "e2e.db").exists()
