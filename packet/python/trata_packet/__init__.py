"""Trata packet v1: encode/decode for the 16-byte, language-free SOS packet.

Normative source: .plans/trata-v1-spec.md section 2. Cross-language vectors:
packet/vectors/v1.json. Python 3.9+, standard library only.

Conventions at this API (identical in the Kotlin library):
- lat_e7 / lon_e7 are integers, degrees x 1e7. ``None`` means "no fix".
- headcount / injured / floor ``None`` means "unknown". Any integer is a number,
  so ``headcount=15`` clamps to 14 and ``floor=-16`` clamps to -15.
- eta_min ``None`` means "unknown" (0xFF on the wire). 255 is rejected.
- Code fields (crisis, blood_group, instruction, ...) are plain ints so that
  reserved values round-trip. The IntEnums below name the defined codes.
"""
from __future__ import annotations

import enum
import struct
from dataclasses import dataclass, replace
from typing import Optional, Union

__all__ = [
    "PACKET_LEN", "VERSION", "LATLON_NONE",
    "PacketType", "Crisis", "Urgency", "AckLevel", "BloodGroup", "AgeBand", "MedFlag", "Allergen",
    "Instruction", "ErrorKind", "PacketError",
    "VictimPacket", "ProfilePacket", "AckPacket", "Packet",
    "crc8", "encode", "decode", "stamp", "seq_is_newer", "med_bits_from_profile",
    "CRISIS_LABELS", "crisis_label", "normalize", "VICTIM_TYPES",
]

PACKET_LEN = 16
VERSION = 1
LATLON_NONE = 0x7FFFFFFF  # wire sentinel: "never had a fix"
_LAT_MAX = 900_000_000
_LON_MAX = 1_800_000_000
_COUNT_UNKNOWN = 0xF
_FLOOR_UNKNOWN = -16
_ETA_UNKNOWN = 0xFF


class PacketType(enum.IntEnum):
    SOS = 1
    BEACON = 2
    ACK = 3
    PROFILE = 4
    SOS_CONFIRMED = 5
    CANCEL = 6  # reserved in the demo; decodes like a victim packet


VICTIM_TYPES = frozenset({PacketType.SOS, PacketType.BEACON, PacketType.SOS_CONFIRMED, PacketType.CANCEL})


class Crisis(enum.IntEnum):
    UNSPECIFIED = 0
    BUILDING_COLLAPSE = 1
    FLOOD = 2
    FIRE = 3
    EARTHQUAKE = 4
    LANDSLIDE = 5
    TRAPPED = 6
    MEDICAL = 7
    CYCLONE = 8
    STAMPEDE = 9
    GAS_LEAK = 10
    OTHER = 15  # 11-14 reserved: render as "Other"


class Urgency(enum.IntEnum):
    UNKNOWN = 0
    LOW = 1
    HIGH = 2
    CRITICAL = 3


class AckLevel(enum.IntEnum):
    RECEIVED = 1
    RESCUE_ACK = 2


class BloodGroup(enum.IntEnum):
    UNKNOWN = 0
    A_POS = 1
    A_NEG = 2
    B_POS = 3
    B_NEG = 4
    AB_POS = 5
    AB_NEG = 6
    O_POS = 7
    O_NEG = 8


class AgeBand(enum.IntEnum):
    UNKNOWN = 0
    CHILD = 1
    TEEN = 2
    ADULT = 3
    ELDER = 4


class MedFlag(enum.IntFlag):
    DIABETIC = 1 << 0
    INSULIN_DEPENDENT = 1 << 1
    CANNOT_WALK = 1 << 2
    SEVERE_ALLERGY = 1 << 3
    CARDIAC = 1 << 4
    PREGNANT = 1 << 5
    RESPIRATORY = 1 << 6
    EPILEPSY = 1 << 7
    HEARING_IMPAIRED = 1 << 8
    VISUALLY_IMPAIRED = 1 << 9
    DIALYSIS = 1 << 10
    BLOOD_THINNERS = 1 << 11


class Allergen(enum.IntEnum):
    NONE = 0
    PENICILLIN = 1
    SULFA = 2
    NUTS = 3
    INSECT_STING = 4
    LATEX = 5
    OTHER_DRUG = 6
    OTHER = 255


class Instruction(enum.IntEnum):
    NONE = 0
    STAY_PUT = 1
    TAP_PIPES = 2
    COVER_NOSE_MOUTH = 3
    MOVE_HIGHER = 4
    AWAY_FROM_WINDOWS = 5
    NO_LIFT = 6
    SAVE_BATTERY = 7
    MAKE_NOISE = 8


# English / Hindi labels for the base dashboard (spec section 2.5).
CRISIS_LABELS = {
    0: ("Unspecified", "अनिर्दिष्ट"),
    1: ("Building collapse", "इमारत गिरी"),
    2: ("Flood / water rising", "बाढ़ / पानी बढ़ रहा"),
    3: ("Fire", "आग"),
    4: ("Earthquake", "भूकंप"),
    5: ("Landslide", "भूस्खलन"),
    6: ("Trapped", "फँसे हुए"),
    7: ("Medical emergency", "चिकित्सा आपातकाल"),
    8: ("Cyclone / storm", "चक्रवात / तूफ़ान"),
    9: ("Stampede / crowd crush", "भगदड़"),
    10: ("Gas leak / chemical", "गैस रिसाव"),
    15: ("Other", "अन्य"),
}


def crisis_label(code: int, lang: str = "en") -> str:
    en, hi = CRISIS_LABELS.get(code, CRISIS_LABELS[15])
    return hi if lang == "hi" else en


class ErrorKind(enum.Enum):
    LENGTH = "LENGTH"
    CRC = "CRC"
    VERSION = "VERSION"
    TYPE = "TYPE"
    FIELD = "FIELD"


class PacketError(ValueError):
    def __init__(self, kind: ErrorKind, message: str):
        super().__init__(f"{kind.value}: {message}")
        self.kind = kind


@dataclass(frozen=True)
class VictimPacket:
    """SOS, BEACON, SOS_CONFIRMED and CANCEL share this body (spec 2.4)."""
    type: int
    device_id: int
    seq: int
    lat_e7: Optional[int]
    lon_e7: Optional[int]
    crisis: int = Crisis.UNSPECIFIED
    urgency: int = Urgency.UNKNOWN
    phone_alive: bool = False
    signs_of_life: bool = False
    headcount: Optional[int] = None
    injured: Optional[int] = None
    floor: Optional[int] = None
    med_insulin: bool = False
    med_cannot_walk: bool = False
    med_severe_allergy: bool = False

    @property
    def location_valid(self) -> bool:
        return (self.lat_e7 is not None and self.lon_e7 is not None
                and -_LAT_MAX <= self.lat_e7 <= _LAT_MAX and -_LON_MAX <= self.lon_e7 <= _LON_MAX)

    @property
    def lat(self) -> Optional[float]:
        return None if self.lat_e7 is None else self.lat_e7 / 1e7

    @property
    def lon(self) -> Optional[float]:
        return None if self.lon_e7 is None else self.lon_e7 / 1e7


@dataclass(frozen=True)
class ProfilePacket:
    """PROFILE body (spec 2.5b)."""
    device_id: int
    seq: int
    blood_group: int = BloodGroup.UNKNOWN
    age_band: int = AgeBand.UNKNOWN
    med_flags: int = 0
    allergen: int = Allergen.NONE
    type: int = PacketType.PROFILE


@dataclass(frozen=True)
class AckPacket:
    """ACK body (spec 2.6). device_id is the TARGET case, seq the acked seq."""
    device_id: int
    seq: int
    ack_level: int
    eta_min: Optional[int] = None
    instruction: int = Instruction.NONE
    acked_type: int = PacketType.SOS
    type: int = PacketType.ACK


Packet = Union[VictimPacket, ProfilePacket, AckPacket]


# --- primitives ---------------------------------------------------------------

def crc8(data: bytes) -> int:
    """CRC-8/SMBUS: poly 0x07, init 0x00, no reflection, no xorout."""
    crc = 0
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = ((crc << 1) ^ 0x07) & 0xFF if crc & 0x80 else (crc << 1) & 0xFF
    return crc


def seq_is_newer(candidate: int, reference: int) -> bool:
    """Serial-number arithmetic on u8: candidate is newer if (candidate - reference) mod 256 is in 1..127."""
    return 1 <= ((candidate - reference) & 0xFF) <= 127


def med_bits_from_profile(med_flags: int):
    """Derive the 3 SOS medical bits (insulin, cannot_walk, severe_allergy) from PROFILE flags."""
    return (
        bool(med_flags & (MedFlag.DIABETIC | MedFlag.INSULIN_DEPENDENT)),
        bool(med_flags & MedFlag.CANNOT_WALK),
        bool(med_flags & MedFlag.SEVERE_ALLERGY),
    )


def _field(cond: bool, message: str) -> None:
    if not cond:
        raise PacketError(ErrorKind.FIELD, message)


def _int_in(value: object, lo: int, hi: int, name: str) -> int:
    _field(isinstance(value, int) and not isinstance(value, bool) and lo <= value <= hi,
           f"{name}={value!r} not in {lo}..{hi}")
    return value  # type: ignore[return-value]


def _header(type_code: int, device_id: int, seq: int) -> bytearray:
    _int_in(device_id, 0, 0xFFFF, "device_id")
    _int_in(seq, 0, 0xFF, "seq")
    return bytearray([(VERSION << 4) | type_code]) + bytearray(struct.pack(">HB", device_id, seq))


def _seal(body: bytearray) -> bytes:
    assert len(body) == 15
    return bytes(body) + bytes([crc8(body)])


# --- encode -------------------------------------------------------------------

def normalize(p: VictimPacket) -> VictimPacket:
    """Apply the encoder rules of spec 2.4 (clamping, injured<=headcount, paired no-fix)."""
    def clamp_count(v: Optional[int], name: str) -> Optional[int]:
        if v is None:
            return None
        _field(isinstance(v, int) and not isinstance(v, bool) and v >= 0, f"{name}={v!r} must be >= 0")
        return min(v, 14)

    hc = clamp_count(p.headcount, "headcount")
    inj = clamp_count(p.injured, "injured")
    if hc is not None and inj is not None and inj > hc:
        hc = inj
    floor = p.floor
    if floor is not None:
        _field(isinstance(floor, int) and not isinstance(floor, bool), f"floor={floor!r} must be an int")
        floor = max(-15, min(15, floor))
    lat, lon = p.lat_e7, p.lon_e7
    if lat is None or lon is None:
        lat = lon = None
    return replace(p, headcount=hc, injured=inj, floor=floor, lat_e7=lat, lon_e7=lon)


def _encode_victim(p: VictimPacket) -> bytes:
    if p.type not in VICTIM_TYPES:
        raise PacketError(ErrorKind.TYPE, f"type {p.type!r} is not a victim packet type")
    p = normalize(p)
    if p.lat_e7 is None:
        lat = lon = LATLON_NONE
    else:
        lat = _int_in(p.lat_e7, -_LAT_MAX, _LAT_MAX, "lat_e7")
        lon = _int_in(p.lon_e7, -_LON_MAX, _LON_MAX, "lon_e7")
    crisis = _int_in(p.crisis, 0, 15, "crisis")
    urgency = _int_in(p.urgency, 0, 3, "urgency")
    hc = _COUNT_UNKNOWN if p.headcount is None else p.headcount
    inj = _COUNT_UNKNOWN if p.injured is None else p.injured
    floor = _FLOOR_UNKNOWN if p.floor is None else p.floor
    body = _header(int(p.type), p.device_id, p.seq)
    body += struct.pack(">ii", lat, lon)
    body.append((crisis << 4) | (urgency << 2) | (int(bool(p.phone_alive)) << 1) | int(bool(p.signs_of_life)))
    body.append((hc << 4) | inj)
    body.append(((floor & 0x1F) << 3) | (int(bool(p.med_insulin)) << 2)
                | (int(bool(p.med_cannot_walk)) << 1) | int(bool(p.med_severe_allergy)))
    return _seal(body)


def _encode_profile(p: ProfilePacket) -> bytes:
    if p.type != PacketType.PROFILE:
        raise PacketError(ErrorKind.TYPE, f"type {p.type!r} is not PROFILE")
    body = _header(PacketType.PROFILE, p.device_id, p.seq)
    body.append((_int_in(p.blood_group, 0, 15, "blood_group") << 4) | _int_in(p.age_band, 0, 15, "age_band"))
    body += struct.pack(">H", _int_in(p.med_flags, 0, 0xFFFF, "med_flags"))
    body.append(_int_in(p.allergen, 0, 0xFF, "allergen"))
    body += bytes(7)
    return _seal(body)


def _encode_ack(p: AckPacket) -> bytes:
    if p.type != PacketType.ACK:
        raise PacketError(ErrorKind.TYPE, f"type {p.type!r} is not ACK")
    body = _header(PacketType.ACK, p.device_id, p.seq)
    body.append(_int_in(p.ack_level, 1, 2, "ack_level"))
    body.append(_ETA_UNKNOWN if p.eta_min is None else _int_in(p.eta_min, 0, 254, "eta_min"))
    body.append(_int_in(p.instruction, 0, 0xFF, "instruction"))
    body.append(_int_in(p.acked_type, 0, 15, "acked_type"))
    body += bytes(7)
    return _seal(body)


def encode(p: Packet) -> bytes:
    """Encode to exactly 16 bytes. Raises PacketError(FIELD|TYPE) on invalid input."""
    if isinstance(p, VictimPacket):
        return _encode_victim(p)
    if isinstance(p, ProfilePacket):
        return _encode_profile(p)
    if isinstance(p, AckPacket):
        return _encode_ack(p)
    raise TypeError(f"not a Trata packet: {p!r}")


# --- decode -------------------------------------------------------------------

def _check_frame(buf: bytes) -> int:
    """Validate length, CRC, version and type, in that order. Returns the type code."""
    if len(buf) != PACKET_LEN:
        raise PacketError(ErrorKind.LENGTH, f"expected {PACKET_LEN} bytes, got {len(buf)}")
    if crc8(buf[:15]) != buf[15]:
        raise PacketError(ErrorKind.CRC, f"crc 0x{buf[15]:02X} != computed 0x{crc8(buf[:15]):02X}")
    version = buf[0] >> 4
    if version != VERSION:
        raise PacketError(ErrorKind.VERSION, f"unsupported version {version}")
    type_code = buf[0] & 0x0F
    if type_code not in PacketType._value2member_map_:
        raise PacketError(ErrorKind.TYPE, f"unknown type {type_code}")
    return type_code


def decode(data: Union[bytes, bytearray, memoryview, str]) -> Packet:
    """Decode 16 bytes (or a 32-char hex string). Raises PacketError on invalid input.

    Out-of-range coordinates do NOT raise: the packet decodes with location_valid=False.
    Reserved bits and bytes are ignored.
    """
    buf = bytes.fromhex(data) if isinstance(data, str) else bytes(data)
    type_code = _check_frame(buf)
    ptype = PacketType(type_code)
    device_id, seq = struct.unpack(">HB", buf[1:4])

    if ptype in VICTIM_TYPES:
        lat, lon = struct.unpack(">ii", buf[4:12])
        if lat == LATLON_NONE or lon == LATLON_NONE:
            lat = lon = None
        b12, b13, b14 = buf[12], buf[13], buf[14]
        hc, inj = b13 >> 4, b13 & 0x0F
        floor = b14 >> 3
        if floor & 0x10:
            floor -= 32
        return VictimPacket(
            type=ptype, device_id=device_id, seq=seq, lat_e7=lat, lon_e7=lon,
            crisis=b12 >> 4, urgency=(b12 >> 2) & 0x3,
            phone_alive=bool(b12 & 0x2), signs_of_life=bool(b12 & 0x1),
            headcount=None if hc == _COUNT_UNKNOWN else hc,
            injured=None if inj == _COUNT_UNKNOWN else inj,
            floor=None if floor == _FLOOR_UNKNOWN else floor,
            med_insulin=bool(b14 & 0x4), med_cannot_walk=bool(b14 & 0x2), med_severe_allergy=bool(b14 & 0x1),
        )
    if ptype == PacketType.PROFILE:
        (flags,) = struct.unpack(">H", buf[5:7])
        return ProfilePacket(device_id=device_id, seq=seq, blood_group=buf[4] >> 4, age_band=buf[4] & 0x0F,
                             med_flags=flags, allergen=buf[7])
    # ACK
    level = buf[4]
    if level not in (AckLevel.RECEIVED, AckLevel.RESCUE_ACK):
        raise PacketError(ErrorKind.FIELD, f"ack_level {level} invalid")
    return AckPacket(device_id=device_id, seq=seq, ack_level=level,
                     eta_min=None if buf[5] == _ETA_UNKNOWN else buf[5],
                     instruction=buf[6], acked_type=buf[7])


def stamp(data: Union[bytes, bytearray], device_id: int, seq: int) -> bytes:
    """Overwrite device_id and seq and recompute the CRC (what the case does to phone packets).

    The input frame must pass length, CRC, version and type checks first.
    """
    buf = bytearray(data)
    _check_frame(bytes(buf))
    _int_in(device_id, 0, 0xFFFF, "device_id")
    _int_in(seq, 0, 0xFF, "seq")
    buf[1:4] = struct.pack(">HB", device_id, seq)
    buf[15] = crc8(buf[:15])
    return bytes(buf)
