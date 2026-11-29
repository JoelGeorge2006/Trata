"""Run the shared packet/vectors/v1.json against the Python library.

    python3 -m unittest discover -s packet/python/tests -t packet/python
"""
from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

import trata_packet as tp  # noqa: E402

VECTORS = json.loads((HERE.parent.parent / "vectors" / "v1.json").read_text(encoding="utf-8"))

VICTIM_FIELDS = ("device_id", "seq", "lat_e7", "lon_e7", "crisis", "urgency", "phone_alive", "signs_of_life",
                 "headcount", "injured", "floor", "med_insulin", "med_cannot_walk", "med_severe_allergy")


def from_json(d: dict) -> tp.Packet:
    ptype = tp.PacketType[d["type"]]
    if ptype in tp.VICTIM_TYPES:
        return tp.VictimPacket(type=ptype, **{k: d[k] for k in VICTIM_FIELDS})
    if ptype == tp.PacketType.PROFILE:
        return tp.ProfilePacket(**{k: d[k] for k in ("device_id", "seq", "blood_group", "age_band",
                                                      "med_flags", "allergen")})
    return tp.AckPacket(**{k: d[k] for k in ("device_id", "seq", "ack_level", "eta_min", "instruction",
                                              "acked_type")})


class VectorTests(unittest.TestCase):
    def test_crc_check_value(self):
        c = VECTORS["crc_check"]
        self.assertEqual(tp.crc8(c["input_ascii"].encode()), int(c["crc"], 16))

    def test_valid_roundtrip(self):
        for v in VECTORS["valid"]:
            with self.subTest(v["name"]):
                expected = from_json(v["packet"])
                self.assertEqual(tp.encode(expected).hex().upper(), v["hex"])
                self.assertEqual(tp.decode(v["hex"]), expected)
                self.assertEqual(tp.decode(bytes.fromhex(v["hex"])), expected)

    def test_decode_only(self):
        for v in VECTORS["decode_only"]:
            with self.subTest(v["name"]):
                got = tp.decode(v["hex"])
                self.assertEqual(got, from_json(v["packet"]))
                if v["location_valid"] is not None:
                    self.assertEqual(got.location_valid, v["location_valid"])

    def test_decode_invalid(self):
        for v in VECTORS["decode_invalid"]:
            with self.subTest(v["name"]):
                with self.assertRaises(tp.PacketError) as ctx:
                    tp.decode(v["hex"])
                self.assertEqual(ctx.exception.kind.value, v["error"])

    def test_encode_normalize(self):
        for v in VECTORS["encode_normalize"]:
            with self.subTest(v["name"]):
                self.assertEqual(tp.encode(from_json(v["packet"])).hex().upper(), v["hex"])
                self.assertEqual(tp.decode(v["hex"]), from_json(v["normalized"]))

    def test_encode_invalid(self):
        for v in VECTORS["encode_invalid"]:
            with self.subTest(v["name"]):
                with self.assertRaises(tp.PacketError) as ctx:
                    tp.encode(from_json(v["packet"]))
                self.assertEqual(ctx.exception.kind.value, v["error"])

    def test_stamp(self):
        for v in VECTORS["stamp"]:
            with self.subTest(v["name"]):
                raw = bytes.fromhex(v["input_hex"])
                if v["error"] is None:
                    self.assertEqual(tp.stamp(raw, v["device_id"], v["seq"]).hex().upper(), v["hex"])
                else:
                    with self.assertRaises(tp.PacketError) as ctx:
                        tp.stamp(raw, v["device_id"], v["seq"])
                    self.assertEqual(ctx.exception.kind.value, v["error"])

    def test_seq_is_newer(self):
        for cand, ref, expected in VECTORS["seq_is_newer"]:
            with self.subTest(candidate=cand, reference=ref):
                self.assertEqual(tp.seq_is_newer(cand, ref), expected)

    def test_med_bits_from_profile(self):
        for flags, ins, walk, allergy in VECTORS["med_bits_from_profile"]:
            with self.subTest(flags=flags):
                self.assertEqual(tp.med_bits_from_profile(flags), (ins, walk, allergy))


class PythonSpecificTests(unittest.TestCase):
    """API behaviour that the JSON cannot express (Python types)."""

    def _sos(self, **kw):
        base = dict(type=tp.PacketType.SOS, device_id=1, seq=1, lat_e7=None, lon_e7=None)
        base.update(kw)
        return tp.VictimPacket(**base)

    def test_negative_count_rejected(self):
        with self.assertRaises(tp.PacketError) as ctx:
            tp.encode(self._sos(headcount=-1))
        self.assertEqual(ctx.exception.kind, tp.ErrorKind.FIELD)

    def test_eta_255_rejected_use_none(self):
        with self.assertRaises(tp.PacketError):
            tp.encode(tp.AckPacket(device_id=1, seq=1, ack_level=1, eta_min=255))

    def test_device_id_and_seq_ranges(self):
        for kw in ({"device_id": 0x10000}, {"device_id": -1}, {"seq": 256}, {"seq": -1}):
            with self.subTest(**kw), self.assertRaises(tp.PacketError):
                tp.encode(self._sos(**kw))

    def test_bool_is_not_a_count(self):
        with self.assertRaises(tp.PacketError):
            tp.encode(self._sos(crisis=True))

    def test_victim_class_with_ack_type_rejected(self):
        with self.assertRaises(tp.PacketError) as ctx:
            tp.encode(self._sos(type=tp.PacketType.ACK))
        self.assertEqual(ctx.exception.kind, tp.ErrorKind.TYPE)

    def test_every_crisis_has_label_and_reserved_maps_to_other(self):
        for code in range(16):
            self.assertTrue(tp.crisis_label(code))
        self.assertEqual(tp.crisis_label(12), "Other")
        self.assertEqual(tp.crisis_label(1, "hi"), "इमारत गिरी")

    def test_exhaustive_victim_byte_roundtrip(self):
        """Every value of bytes 12-14 must survive decode -> encode unchanged."""
        base = bytearray(bytes.fromhex(VECTORS["valid"][0]["hex"]))
        for idx in (12, 13, 14):
            for value in range(256):
                buf = bytearray(base)
                buf[idx] = value
                buf[15] = tp.crc8(buf[:15])
                pkt = tp.decode(bytes(buf))
                # 0xF counts / -16 floor are unknown and re-encode to the same bits, but the
                # injured>headcount raise rule may rewrite byte 13, so only compare when it holds.
                if idx == 13 and pkt.headcount is not None and pkt.injured is not None \
                        and pkt.injured > pkt.headcount:
                    continue
                self.assertEqual(tp.encode(pkt), bytes(buf), f"byte {idx} value {value:#04x}")


if __name__ == "__main__":
    unittest.main()
