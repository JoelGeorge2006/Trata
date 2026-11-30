"""Base engine against the simulator scenarios (spec section 10, base row)."""
import json
from collections import Counter

import trata_packet as tp
from base.engine import Engine
from base.render import build_announcement
from sim.scenarios import VEC, Step

DEMO = 0x4A2F

LINE1 = ("New SOS. Building collapse. Three people, one injured, floor three. "
         "Diabetic, needs insulin. Critical.")
LINE2 = "Victim four-A-two-F: phone offline. Case beacon active. Signs of life detected."


# --- CP1: the demo card and both spoken lines ---------------------------------------

def test_demo30_card_is_exactly_the_demo(harness):
    h = harness("demo30", until=23)
    v = h.victim(DEMO, 23)
    assert v["crisis_label"] == {"en": "Building collapse", "hi": "इमारत गिरी"}
    assert v["counts_line"]["en"] == "3 people · 1 injured · Floor 3"
    assert v["med_line"]["en"] == "Diabetic – needs insulin · O+"
    assert v["confirmed"] is True
    assert v["urgency_label"]["en"] == "Critical"
    assert v["status"] == {"code": "beacon", "en": "Phone offline – case beacon active",
                           "hi": "फ़ोन बंद – केस बीकन सक्रिय"}
    assert v["signs_of_life"] is True
    assert v["location"] == {"known": True, "lat": 12.9716, "lon": 77.5946, "age_s": 23 - 6,
                             "age": {"en": "location 17s old", "hi": "स्थान 17 सेकंड पुराना"}, "badge": None}
    assert v["rssi"] == -63 and v["snr"] == 9.0
    assert v["ack"]["received"] is True and v["ack"]["state"] == "none"


def test_demo30_speaks_both_lines(harness):
    h = harness("demo30", until=23)
    texts = [a.en for a in h.spoken]
    assert texts == [LINE1, "Victim four-A-two-F: SOS confirmed by victim.", LINE2]
    assert h.spoken[0].hi == "नया एस ओ एस। इमारत गिरी। तीन लोग, एक घायल, मंज़िल तीन। मधुमेह, इंसुलिन चाहिए। गंभीर।"
    assert h.spoken[2].hi == "पीड़ित चार-ए-दो-एफ: फ़ोन बंद। केस बीकन सक्रिय। जीवन के संकेत मिले।"


def test_each_speech_trigger_fires_exactly_once_over_the_whole_demo(harness):
    h = harness("demo30")  # all 10 minutes of beacons
    assert Counter(h.triggers()) == {"new_victim": 1, "confirmed": 1, "forced_beacon": 1, "signs_of_life": 1}


def test_no_speech_on_duplicates_ticks_or_profile(harness):
    h = harness("retries")
    # 2 devices: one new-victim each, one confirmation; retries and profiles say nothing
    assert Counter(h.triggers()) == {"new_victim": 2, "confirmed": 1}


def test_urgency_increase_and_signs_of_life_again_speak(harness):
    h = harness()
    base = tp.decode(VEC["demo_sos"])
    from dataclasses import replace
    pk = lambda p: tp.encode(p).hex().upper()  # noqa: E731
    h.play([
        Step(1, pk(replace(base, urgency=tp.Urgency.HIGH))),
        Step(2, pk(replace(base, seq=8, urgency=tp.Urgency.CRITICAL))),          # urgency up
        Step(3, pk(replace(base, seq=9, type=tp.PacketType.BEACON, phone_alive=True))),   # follow: silent
        Step(4, pk(replace(base, seq=10, type=tp.PacketType.BEACON, signs_of_life=True,
                           phone_alive=True))),                                     # life 0->1
        Step(5, pk(replace(base, seq=11, type=tp.PacketType.BEACON, phone_alive=True))),  # life 1->0: silent
        Step(6, pk(replace(base, seq=12, type=tp.PacketType.BEACON, phone_alive=True,
                           signs_of_life=True))),                                    # life 0->1 again
        Step(7, pk(replace(base, seq=13, type=tp.PacketType.BEACON, phone_alive=False))),  # forced beacon
        Step(8, pk(replace(base, seq=14, type=tp.PacketType.BEACON, phone_alive=False))),  # still dead: silent
    ])
    assert [a.triggers for a in h.spoken] == [["new_victim"], ["urgency_up"], ["signs_of_life"],
                                              ["signs_of_life"], ["forced_beacon"]]
    assert h.spoken[1].en == "Victim four-A-two-F: urgency now critical."


# --- dedup -------------------------------------------------------------------------

def test_retries_are_stored_as_duplicates_and_do_not_change_the_card(harness):
    h = harness("retries")
    rows = h.db.packets()
    sos = [r for r in rows if r["device_id"] == DEMO and r["type"] == 1 and r["seq"] == 7]
    assert len(sos) == 5 and [r["dup"] for r in sos] == [0, 1, 1, 1, 1]
    dev1 = [r for r in rows if r["device_id"] == 1]
    assert [r["dup"] for r in dev1] == [0, 1, 1]
    assert [r["dup"] for r in rows if r["type"] == 5] == [0, 1]
    assert [r["dup"] for r in rows if r["type"] == 4] == [0, 1]
    # the board still ACKed every copy
    assert sum(1 for a in h.db.acks() if a["device_id"] == DEMO and a["seq"] == 7) == 5


def test_duplicate_does_not_touch_the_victim_row(harness):
    h = harness()
    h.play([Step(1, VEC["demo_sos"])])
    before = h.db.get_victim(DEMO)
    h.play([Step(9, VEC["demo_sos"])])
    assert h.db.get_victim(DEMO) == before
    assert h.results[-1].dup and not h.results[-1].shown


def test_dedup_window_is_ten_minutes(harness):
    h = harness()
    h.play([Step(0, VEC["demo_sos"]), Step(599, VEC["demo_sos"]), Step(601, VEC["demo_sos"])])
    assert [r["dup"] for r in h.db.packets()] == [0, 1, 0]


# --- invalid packets ------------------------------------------------------------------

def test_badcrc_is_stored_but_never_shown(harness):
    h = harness("badcrc")
    rows = h.db.packets()
    assert len(rows) == 7  # every RX line is stored
    bad = [r for r in rows if not r["crc_ok"]]
    assert {r["raw_hex"] for r in bad} == {VEC["crc_bit_flip_byte13"], VEC["crc_bit_flip_byte15"],
                                           VEC["length_15"], VEC["length_17"],
                                           VEC["crc_checked_before_version"]}
    assert all(r["dup"] == 0 for r in rows)
    # only the one valid SOS made a card; type 7 (valid CRC) is stored but not shown either
    assert [v["device_id"] for v in h.snapshot()] == [DEMO]
    assert h.db.get_victim(DEMO)["last_type"] == tp.PacketType.SOS
    t7 = next(r for r in rows if r["raw_hex"] == VEC["type_7"])
    assert t7["crc_ok"] == 1 and t7["type"] == 7
    assert [r.error for r in h.results if not r.valid] == ["CRC", "CRC", "LENGTH", "LENGTH", "CRC", "TYPE"]


def test_version2_is_ignored(harness):
    h = harness("version2")
    rows = h.db.packets()
    assert [r["version"] for r in rows] == [2, 0, 2]
    assert all(r["crc_ok"] == 1 for r in rows)
    assert h.snapshot() == []
    assert h.spoken == []
    assert h.db.acks() == []  # the board does not ACK other versions


def test_garbage_rx_lines_are_stored(harness):
    h = harness()
    h.engine.handle_line("RX ZZZZ rssi=-1 snr=x t=5")
    h.engine.handle_line("RX")
    rows = h.db.packets()
    assert [r["raw_hex"] for r in rows] == ["ZZZZ", ""]
    assert all(r["crc_ok"] == 0 for r in rows) and rows[0]["rssi"] == -1 and rows[0]["snr"] is None
    assert h.snapshot() == []


def test_reserved_device_ids_are_not_shown(harness):
    h = harness()
    from dataclasses import replace
    base = tp.decode(VEC["demo_sos"])
    h.play([Step(1, tp.encode(replace(base, device_id=0)).hex().upper()),
            Step(2, tp.encode(replace(base, device_id=0xFFFF)).hex().upper())])
    assert len(h.db.packets()) == 2 and h.snapshot() == []


# --- state machine ---------------------------------------------------------------------

def test_status_line_follows_last_packet(harness):
    from dataclasses import replace
    h = harness()
    base = tp.decode(VEC["demo_sos"])
    pk = lambda p: tp.encode(p).hex().upper()  # noqa: E731
    h.play([Step(1, VEC["demo_sos"])])
    assert h.victim(DEMO)["status"]["en"] == "Phone active"
    h.play([Step(2, pk(replace(base, seq=9, type=tp.PacketType.BEACON, phone_alive=True)))])
    assert h.victim(DEMO)["status"]["en"] == "Phone active · case following"
    h.play([Step(3, pk(replace(base, seq=10, type=tp.PacketType.BEACON, phone_alive=False)))])
    assert h.victim(DEMO)["status"]["en"] == "Phone offline – case beacon active"
    h.play([Step(4, VEC["demo_profile"])])  # a PROFILE does not change the phone status
    assert h.victim(DEMO)["status"]["en"] == "Phone offline – case beacon active"
    h.play([Step(5, VEC["demo_sos_confirmed"])])
    assert h.victim(DEMO)["status"]["en"] == "Phone active"


def test_signal_lost_after_ten_minutes(harness):
    h = harness("beacon_gap", until=100)
    dev = 0x5B10
    assert h.victim(dev, 11 + 599)["status"]["code"] == "beacon"
    lost = h.victim(dev, 11 + 601)["status"]
    assert lost == {"code": "signal_lost", "en": "Signal lost (last heard 10m ago)",
                    "hi": "सिग्नल खोया (10 मिनट पहले सुना)"}
    h.play([s for s in __import__("sim.scenarios", fromlist=["x"]).beacon_gap() if s.t > 100])
    assert h.victim(dev)["status"]["code"] == "beacon"


def test_confirmation_resets_on_a_new_sos(harness):
    from dataclasses import replace
    h = harness()
    h.play([Step(1, VEC["demo_sos"]), Step(2, VEC["demo_sos_confirmed"])])
    assert h.victim(DEMO)["confirmed"]
    corrected = replace(tp.decode(VEC["demo_sos"]), seq=20, headcount=4)
    h.play([Step(3, tp.encode(corrected).hex().upper())])
    v = h.victim(DEMO)
    assert not v["confirmed"] and v["counts_line"]["en"] == "4 people · 1 injured · Floor 3"


def test_beacon_unknowns_do_not_erase_known_fields(harness):
    h = harness()
    h.play([Step(1, VEC["demo_sos"])])
    # a beacon from the same case with "nothing known" (e.g. after an NVS wipe)
    nothing = tp.VictimPacket(type=tp.PacketType.BEACON, device_id=DEMO, seq=50, lat_e7=None, lon_e7=None)
    h.play([Step(2, tp.encode(nothing).hex().upper())])
    v = h.victim(DEMO)
    assert v["counts_line"]["en"] == "3 people · 1 injured · Floor 3"
    assert v["location"]["known"] and v["location"]["lat"] == 12.9716
    assert v["crisis"] == 1 and v["urgency"] == 3


def test_location_age_is_from_when_the_coordinate_first_appeared(harness):
    from dataclasses import replace
    h = harness()
    h.play([Step(10, VEC["demo_sos"]), Step(50, VEC["demo_sos_confirmed"])])  # same coordinate
    assert h.victim(DEMO, 60)["location"]["age_s"] == 50
    moved = replace(tp.decode(VEC["demo_sos"]), seq=30, lat_e7=129800000)
    h.play([Step(70, tp.encode(moved).hex().upper())])
    assert h.victim(DEMO, 75)["location"]["age_s"] == 5


# --- sentinel location -------------------------------------------------------------------

def test_no_fix_renders_at_base_with_location_unknown_badge(harness):
    h = harness("no_fix")
    views = {v["device_id"]: v for v in h.snapshot()}
    for dev in (DEMO, 0x6C01):
        loc = views[dev]["location"]
        assert loc == {"known": False, "lat": 12.9784, "lon": 77.6408, "age_s": None, "age": None,
                       "badge": {"en": "Location unknown", "hi": "स्थान अज्ञात"}}
    # unknowns render as "?" (never 0)
    assert views[0x6C01]["counts_line"]["en"] == "2 people · ? injured · Floor ?"
    first = h.results[0]
    assert first.valid and first.shown


def test_beacon_with_nothing_known_shows_question_marks(harness):
    h = harness()
    h.play([Step(1, VEC["beacon_no_fix_no_sos"])])
    v = h.victim(DEMO)
    assert v["counts_line"] == {"en": "? people · ? injured · Floor ?", "hi": "? लोग · ? घायल · मंज़िल ?"}
    assert v["crisis_label"]["en"] == "Unspecified" and v["urgency_label"]["en"] == "Unknown"
    assert v["med_line"] is None
    assert h.spoken[0].en == "New beacon. Victim four-A-two-F. Phone offline. Case beacon active."


# --- queue + crowd -----------------------------------------------------------------------

def test_crowd20_queue_is_sorted_critical_first_then_recent(harness):
    h = harness("crowd20")
    views = h.snapshot()
    assert len(views) == 20
    keys = [(-v["urgency"], -v["last_seen"]) for v in views]
    assert keys == sorted(keys)
    assert Counter(h.triggers())["new_victim"] == 20


# --- ACK flow ---------------------------------------------------------------------------

def test_rescue_ack_line_and_delivery(harness):
    h = harness("demo30", until=23)
    line = h.engine.rescue_ack_line(DEMO, 15, 1)
    assert line == "ACK 4A2F 2 15 1"
    assert h.engine.rescue_ack_line(DEMO, None, 0) == "ACK 4A2F 2 255 0"
    h.host(line)
    h.engine.mark_ack_sent(DEMO, 15, 1)
    assert h.victim(DEMO)["ack"]["state"] == "sent"
    from sim import scenarios
    h.play([s for s in scenarios.demo30() if 23 < s.t <= 28])  # next beacon carries it
    a = h.victim(DEMO)["ack"]
    assert a == {"state": "delivered", "eta": 15, "instr": 1, "received": True, "rescue_delivered": True}
    assert h.db.acks()[-1]["level"] == 2
    assert h.board.acks_sent[-1][3] == tp.encode(tp.AckPacket(device_id=DEMO, seq=11, ack_level=2, eta_min=15,
                                                             instruction=1, acked_type=2)).hex().upper()


def test_bad_ack_arguments_are_rejected(harness):
    h = harness()
    import pytest
    for args in [(DEMO, 255, 1), (DEMO, -1, 1), (DEMO, 10, 16), (0x10000, 1, 1)]:
        with pytest.raises(ValueError):
            h.engine.rescue_ack_line(*args)


def test_board_lines_are_tracked(harness):
    h = harness()
    h.engine.handle_line("PONG")
    h.engine.handle_line("LOG hello")
    h.engine.handle_line("ERR unknown command: X")
    h.engine.handle_line("TXOK nonsense")
    assert h.engine.board.sf == "9" and h.engine.board.fw == "sim-1.0"
    assert h.engine.board.last_pong_at is not None
    assert h.db.acks() == []


def test_profile_before_any_victim_packet(harness):
    h = harness()
    h.play([Step(1, VEC["demo_profile"])])
    v = h.victim(DEMO)
    assert v["status"]["code"] == "profile_only" and v["med_line"]["en"] == "Diabetic – needs insulin · O+"
    assert h.spoken == []
    h.play([Step(2, VEC["demo_beacon_dead_life"])])
    assert h.spoken[0].triggers == ["new_victim", "signs_of_life"]
    assert json.loads(h.db.get_victim(DEMO)["profile_json"])["blood_group"] == 7


def test_announcement_with_all_unknowns_is_safe():
    a = build_announcement({"device_id": 1, "last_type": 1}, ["new_victim"])
    assert a.en == "New SOS."


def test_first_sos_after_beacons_reads_out_the_whole_sos(harness):
    h = harness("no_fix")
    by_dev = [(a.device_id, a.triggers, a.en) for a in h.spoken]
    assert by_dev[0] == (DEMO, ["new_victim"], "New beacon. Victim four-A-two-F. Phone offline. Case beacon active.")
    assert by_dev[2] == (DEMO, ["first_sos"],
                         "New SOS from victim four-A-two-F. Building collapse. Three people, one injured, "
                         "floor three. Diabetic, needs insulin. Critical.")
    # a later SOS from the same device is not "first" any more
    from dataclasses import replace
    again = replace(tp.decode(VEC["demo_sos"]), seq=99)
    n = len(h.spoken)
    h.play([Step(9, tp.encode(again).hex().upper())])
    assert len(h.spoken) == n  # nothing changed, nothing said
