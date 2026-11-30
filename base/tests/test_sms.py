"""SMS path: mobile network, no internet (app/API.md "SMS fallback")."""
import threading
import time

from fastapi.testclient import TestClient

from base.db import Database
from base.engine import Engine
from base.server import Settings, create_app
from base.sms import MAX_SMS, SmsModem, parse_sos, reply_ack, reply_closed, reply_received
from base.sms_desk import SmsDesk
from sim.modem import DEMO_SMS, VICTIM, FakeModem

SETTINGS = Settings(base_lat=12.9784, base_lon=77.6408, dev_mode=False)


def test_parse_demo_sms():
    s = parse_sos(DEMO_SMS)
    assert (s.sid, s.urgency, s.crisis, s.headcount, s.injured, s.floor) == ("6f1c2a", 3, 1, 3, 1, 3)
    assert s.med_insulin and not s.med_cannot_walk and s.phone_time == "14:03"
    assert (s.lat, s.lon, s.manual) == (12.9716, 77.5946, False)


def test_parse_unknowns_basement_manual_and_noise():
    s = parse_sos("Fwd: TRATA SOS A1B2C3 LOW ? P? I? F? 09:12 LOC?")
    assert (s.sid, s.urgency, s.crisis, s.headcount, s.injured, s.floor, s.lat) == ("a1b2c3", 1, 0, None, None,
                                                                                     None, None)
    s = parse_sos("TRATA SOS abcdef HIGH flood P14 I0 FB2 NOWALK ALRG 1:05 maps.google.com/?q=-1.5,36.8 (manual)")
    assert (s.floor, s.headcount, s.injured, s.med_bits, s.manual, s.lat) == (-2, 14, 0, 0b011, True, -1.5)
    assert parse_sos("TRATA SOS 6f1c2a CRIT collapse P3 I1 FG").floor == 0
    assert parse_sos("hello there") is None
    assert parse_sos("TRATA SOS xyz") is None


def test_replies_are_ascii_and_one_sms():
    for t in (reply_received("6f1c2a"), reply_ack("6f1c2a", 15, 1), reply_ack("6f1c2a", None, 8),
              reply_closed("6f1c2a")):
        assert len(t) <= MAX_SMS and all(0x20 <= ord(c) <= 0x7E for c in t)
    assert reply_ack("6f1c2a", 15, 1).startswith("TRATA ACK 6f1c2a ETA15 I1 ")
    assert reply_ack("6f1c2a", None, 0).startswith("TRATA ACK 6f1c2a ETA? I0")
    assert reply_received("6f1c2a").startswith("TRATA RCVD 6f1c2a")
    assert reply_closed("6f1c2a") == "TRATA CLOSED 6f1c2a resolved"


def make_desk(send=None):
    now = [1000.0]
    spoken, sent = [], []

    def sender(to, text):
        sent.append((to, text))
        return True
    desk = SmsDesk(Database(":memory:"), clock=lambda: now[0], announce=spoken.append,
                   send=sender if send is None else send)
    return desk, now, spoken, sent


def test_desk_new_sos_speaks_replies_and_shows_a_card():
    desk, now, spoken, sent = make_desk()
    assert desk.inbound("9876543210", DEMO_SMS) == {"kind": "sos", "sid": "6f1c2a", "new": True}
    assert spoken[0].en == ("New SOS by SMS. Building collapse. Three people, one injured, floor three. "
                            "Diabetic, needs insulin. Critical.")
    assert spoken[0].hi.startswith("SMS से नया एस ओ एस। इमारत गिरी।")
    assert sent == [("+919876543210", reply_received("6f1c2a"))]
    v = desk.views(12.9784, 77.6408)
    v = v[0]
    assert v["source"] == "sms" and v["key"] == "s:6f1c2a" and v["phone"] == "+919876543210"
    assert v["counts_line"]["en"] == "3 people · 1 injured · Floor 3"
    assert v["med_line"]["en"] == "Diabetic – needs insulin"
    assert v["status"]["en"] == "Mobile network, no internet · via SMS"
    assert v["location"]["known"] and v["location"]["lat"] == 12.9716
    assert v["ack"]["received"] is True


def test_desk_retry_is_silent_and_changes_nothing():
    desk, now, spoken, sent = make_desk()
    desk.inbound(VICTIM, DEMO_SMS)
    now[0] += 6
    assert desk.inbound(VICTIM, DEMO_SMS)["changed"] is False
    assert len(spoken) == 1 and len(sent) == 1
    assert desk.rows()[0]["copies"] == 2


def test_desk_other_sms_is_logged_and_spoken():
    desk, now, spoken, sent = make_desk()
    assert desk.inbound("+919800011111", "help water entering")["kind"] == "other"
    assert spoken[0].triggers == ["sms_other"] and sent == []
    assert desk.log_rows()[0]["status"] == "other"


def test_desk_unknown_location_is_said_and_drawn_at_base():
    desk, now, spoken, sent = make_desk()
    desk.inbound("+919811122233", "TRATA SOS a1b2c3 HIGH flood P5 I? FG 14:05 LOC?")
    assert spoken[0].en.endswith("Location unknown.")
    v = desk.views(12.9784, 77.6408)[0]
    assert v["location"]["known"] is False and v["location"]["badge"]["en"] == "Location unknown"
    assert v["counts_line"]["en"] == "5 people · ? injured · Ground floor"


def test_desk_ack_and_close_reply_by_sms():
    desk, now, spoken, sent = make_desk()
    desk.inbound(VICTIM, DEMO_SMS)
    r = desk.ack("6f1c2a", 15, 1)
    assert r["reply_status"] == "sent" and sent[-1] == (VICTIM, reply_ack("6f1c2a", 15, 1))
    v = desk.views(0, 0)[0]
    assert v["ack"]["state"] == "sms_sent" and v["ack"]["eta"] == 15
    desk.close("6f1c2a")
    assert sent[-1] == (VICTIM, "TRATA CLOSED 6f1c2a resolved")
    assert desk.views(0, 0)[0]["status"]["code"] == "closed"


def test_desk_without_modem_marks_reply_manual():
    desk = SmsDesk(Database(":memory:"))
    desk.inbound(VICTIM, DEMO_SMS)
    assert desk.rows()[0]["reply_status"] == "manual"
    assert desk.ack("6f1c2a", 10, 2)["reply_status"] == "manual"


def test_api_inbound_json_and_form_and_merged_queue():
    engine = Engine(Database(":memory:"))
    desk = SmsDesk(engine.db)
    client = TestClient(create_app(engine, sms=desk, settings=SETTINGS, sms_token="s3cret"))
    assert client.post("/api/sms/inbound", json={"text": DEMO_SMS, "sender": VICTIM}).status_code == 401
    r = client.post("/api/sms/inbound?token=s3cret", json={"message": DEMO_SMS, "from": VICTIM})
    assert r.json()["new"] is True
    r = client.post("/api/sms/inbound", data={"msg": "TRATA SOS a1b2c3 LOW ? P1", "phone": "+919811122233"},
                    headers={"X-Trata-Token": "s3cret"})
    assert r.json()["sid"] == "a1b2c3"
    engine.handle_line("RX 114A2F0707BB4F202E3FFF101E311C6E rssi=-61 snr=9.8 t=1")
    s = client.get("/api/state").json()
    assert [v["key"] for v in s["victims"]] == ["s:6f1c2a", "r:18991", "s:a1b2c3"] or \
        [v["key"] for v in s["victims"]][2] == "s:a1b2c3"
    assert s["sms"]["enabled"] and len(s["sms"]["log"]) == 4  # 2 in + 2 manual replies
    assert client.post("/api/sms/ack", json={"sid": "6F1C2A", "eta": 15, "instr": 1}).json()["reply_status"] == \
        "manual"
    assert client.post("/api/sms/ack", json={"sid": "ffffff", "eta": 1, "instr": 1}).status_code == 404
    assert client.post("/api/sms/ack", json={"sid": "6f1c2a", "eta": 999, "instr": 1}).status_code == 400
    assert client.post("/api/sms/close", json={"sid": "6f1c2a"}).json()["text"] == "TRATA CLOSED 6f1c2a resolved"


def test_end_to_end_with_fake_modem():
    fake = FakeModem([(0.2, VICTIM, DEMO_SMS), (0.6, VICTIM, DEMO_SMS), (1.0, "+91980", "hello")], speed=1.0,
                     log=lambda s: None)
    th = threading.Thread(target=fake.run, daemon=True)
    th.start()
    spoken = []
    desk = SmsDesk(Database(":memory:"), announce=spoken.append)
    modem = SmsModem(fake.path, on_sms=desk.inbound)
    desk.send = modem.send
    modem.start()
    try:
        deadline = time.time() + 10
        while time.time() < deadline and len(spoken) < 2:
            time.sleep(0.05)
        while time.time() < deadline and not fake.sent:
            time.sleep(0.05)
        desk.ack("6f1c2a", 15, 1)
        while time.time() < deadline and len(fake.sent) < 2:
            time.sleep(0.05)
    finally:
        modem.stop()
        fake.stop()
        th.join(2)
        fake.close()
    assert "AT+CMGF=1" in fake.commands and "AT+CNMI=2,2,0,0,0" in fake.commands
    assert [a.triggers for a in spoken] == [["new_victim", "sms"], ["sms_other"]]
    assert fake.sent[0] == (VICTIM, reply_received("6f1c2a"))
    assert fake.sent[1] == (VICTIM, reply_ack("6f1c2a", 15, 1))
    assert desk.rows()[0]["copies"] == 2
