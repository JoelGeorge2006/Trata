import json
import re
import threading
import time

import pytest
import serial

import trata_packet as tp
from sim import scenarios
from sim.board import HELLO_LINE, BoardLogic, PtyBoard
from sim.scenarios import VEC, Step

RX_RE = re.compile(r"^RX [0-9A-F]+ rssi=-?\d+ snr=-?\d+\.\d t=\d+$")


def test_hello_matches_spec_shape():
    assert re.match(r"^HELLO trata-base fw=\S+ f=866000000 sf=9 bw=125$", HELLO_LINE)


def test_rx_line_and_auto_received_ack():
    b = BoardLogic()
    rx, txok = b.receive(Step(0, VEC["demo_sos_confirmed"], -61, 9.6), 1234)
    assert rx == "RX 154A2F0807BB4F202E3FFF101E311CC6 rssi=-61 snr=9.6 t=1234"
    assert RX_RE.match(rx)
    assert txok == "TXOK 4A2F 8 1"
    # the ACK the board would put on the air is exactly the ack_received vector
    assert b.acks_sent[-1][3] == VEC["ack_received"]


def test_sticky_rescue_ack_matches_vector_and_persists_until_ackclr():
    b = BoardLogic()
    assert b.handle_host_line("ACK 4A2F 2 15 1\n") == ["LOG sticky ack queued 4A2F level=2 eta=15 instr=1"]
    _, txok = b.receive(Step(0, VEC["demo_beacon_dead_life"]), 1)
    assert txok == "TXOK 4A2F 9 2"
    assert b.acks_sent[-1][3] == VEC["ack_rescue"]
    _, txok = b.receive(Step(0, VEC["demo_profile"]), 2)
    assert txok == "TXOK 4A2F 10 2"  # sticky
    _, txok = b.receive(Step(0, VEC["sos_southern_basement"]), 3)
    assert txok == "TXOK 0001 255 1"  # other devices unaffected
    b.handle_host_line("ACKCLR 4A2F")
    _, txok = b.receive(Step(0, VEC["demo_beacon_dead_life"]), 4)
    assert txok == "TXOK 4A2F 9 1"


def test_ping_and_unknown_and_malformed_commands():
    b = BoardLogic()
    assert b.handle_host_line("PING") == ["PONG"]
    assert b.handle_host_line("HELLO?")[0].startswith("ERR ")
    assert b.handle_host_line("ACK 4A2F 3 15 1")[0].startswith("ERR ")
    assert b.handle_host_line("ACK 4A2F 2 999 1")[0].startswith("ERR ")
    assert b.handle_host_line("ACK 4A2F 2 15 16")[0].startswith("ERR ")
    assert b.handle_host_line("") == []


@pytest.mark.parametrize("name", ["crc_bit_flip_byte13", "length_15", "length_17", "version_2", "type_7",
                                  "ack_received"])
def test_invalid_and_ack_packets_are_printed_but_never_acked(name):
    b = BoardLogic()
    rx, txok = b.receive(Step(0, VEC[name]), 5)
    assert rx.startswith(f"RX {VEC[name]} ")
    assert txok is None


def test_duplicates_are_still_acked():
    b = BoardLogic()
    for _ in range(3):
        _, txok = b.receive(Step(0, VEC["demo_sos"]), 1)
        assert txok == "TXOK 4A2F 7 1"


def test_demo30_uses_the_demo_vectors_in_order():
    steps = scenarios.demo30()
    assert [s.hex for s in steps[:4]] == [VEC["demo_sos"], VEC["demo_sos_confirmed"],
                                          VEC["demo_beacon_dead_life"], VEC["demo_profile"]]
    assert [s.t for s in steps[:4]] == [6.0, 12.0, 22.0, 22.6]
    beacons = [tp.decode(s.hex) for s in steps[4:]]
    assert all(b.type == tp.PacketType.BEACON and not b.phone_alive for b in beacons)
    assert [b.signs_of_life for b in beacons[:3]] == [True, True, False]  # stays 1 for 2 more beacons
    assert [b.seq for b in beacons[:3]] == [11, 12, 13]
    assert steps[5].t - steps[4].t == 5.0  # fast tier


def test_every_scenario_builds_and_is_sorted():
    for name in scenarios.SCENARIOS:
        steps = scenarios.get(name)
        assert steps, name
        assert [s.t for s in steps] == sorted(s.t for s in steps), name


def test_loop_restamps_valid_packets_only():
    s = Step(0, VEC["demo_sos"])
    again = scenarios.restamp_for_loop(s, 1)
    assert tp.decode(again.hex).seq == 7 + 32
    bad = Step(0, VEC["crc_bit_flip_byte13"])
    assert scenarios.restamp_for_loop(bad, 1) == bad


def test_vectors_file_is_the_source():
    data = json.loads(scenarios.VECTORS_PATH.read_text())
    assert {v["name"] for v in data["valid"]} >= {"demo_sos", "demo_sos_confirmed", "demo_profile",
                                                  "demo_beacon_dead_life"}


def test_pty_end_to_end_with_pyserial():
    steps = [Step(0.1, VEC["demo_sos"]), Step(1.0, VEC["crc_bit_flip_byte13"]), Step(1.5, VEC["demo_profile"])]
    board = PtyBoard(steps, speed=1.0, log=lambda s: None)
    th = threading.Thread(target=board.run, daemon=True)
    th.start()
    try:
        ser = serial.Serial(board.path, 115200, timeout=0.2)
        ser.write(b"PING\n")
        lines, deadline = [], time.time() + 5
        while time.time() < deadline and len(lines) < 8:
            ln = ser.readline().decode().strip()
            if ln:
                lines.append(ln)
            if any(x.startswith("TXOK 4A2F 7") for x in lines) and not any(x.startswith("LOG") for x in lines):
                ser.write(b"ACK 4A2F 2 20 3\n")
        ser.close()
    finally:
        board.stop()
        th.join(2)
        board.close()
    assert lines[0] == HELLO_LINE
    assert lines[1] == "PONG"
    assert lines[2].startswith("RX 114A2F0707BB4F202E3FFF101E311C6E rssi=")
    assert lines[3] == "TXOK 4A2F 7 1"
    assert "LOG sticky ack queued 4A2F level=2 eta=20 instr=3" in lines
    assert any(x.startswith("RX 114A2F0707BB4F202E3FFF101E301C6E ") for x in lines)  # bad CRC printed
    assert "TXOK 4A2F 10 2" in lines  # sticky rescue ACK rides on the next packet
    assert board.logic.host_lines[:2] == ["PING", "ACK 4A2F 2 20 3"]
