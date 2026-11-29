/*
 * Trata packet v1: encode/decode for the 16-byte, language-free SOS packet.
 *
 * Normative source: .plans/trata-v1-spec.md section 2.
 * Cross-language vectors: packet/vectors/v1.json.
 *
 * Kotlin stdlib only, no Android dependencies. The app includes this file through a Gradle srcDir.
 *
 * API conventions (identical to the Python library):
 * - latE7 / lonE7: degrees x 1e7. null = no fix. If either is null, both are sent as the sentinel.
 * - headcount / injured / floor: null = unknown. Any integer is a number: 15 clamps to 14, -16 clamps to -15.
 * - etaMin: null = unknown (0xFF on the wire). 255 is rejected.
 * - Code fields (crisis, bloodGroup, instruction, ...) are plain Ints so reserved values round-trip.
 *   The objects below name the defined codes.
 */
package trata.packet

enum class PacketType(val code: Int) {
    SOS(1),
    BEACON(2),
    ACK(3),
    PROFILE(4),
    SOS_CONFIRMED(5),
    CANCEL(6); // reserved in the demo; decodes like a victim packet

    val isVictim: Boolean get() = this == SOS || this == BEACON || this == SOS_CONFIRMED || this == CANCEL

    companion object {
        fun fromCode(code: Int): PacketType? = values().firstOrNull { it.code == code }
    }
}

object Crisis {
    const val UNSPECIFIED = 0
    const val BUILDING_COLLAPSE = 1
    const val FLOOD = 2
    const val FIRE = 3
    const val EARTHQUAKE = 4
    const val LANDSLIDE = 5
    const val TRAPPED = 6
    const val MEDICAL = 7
    const val CYCLONE = 8
    const val STAMPEDE = 9
    const val GAS_LEAK = 10
    const val OTHER = 15 // 11-14 reserved
}

object Urgency {
    const val UNKNOWN = 0
    const val LOW = 1
    const val HIGH = 2
    const val CRITICAL = 3
}

object AckLevel {
    const val RECEIVED = 1
    const val RESCUE_ACK = 2
}

object BloodGroup {
    const val UNKNOWN = 0
    const val A_POS = 1
    const val A_NEG = 2
    const val B_POS = 3
    const val B_NEG = 4
    const val AB_POS = 5
    const val AB_NEG = 6
    const val O_POS = 7
    const val O_NEG = 8
}

object AgeBand {
    const val UNKNOWN = 0
    const val CHILD = 1
    const val TEEN = 2
    const val ADULT = 3
    const val ELDER = 4
}

object MedFlag {
    const val DIABETIC = 1 shl 0
    const val INSULIN_DEPENDENT = 1 shl 1
    const val CANNOT_WALK = 1 shl 2
    const val SEVERE_ALLERGY = 1 shl 3
    const val CARDIAC = 1 shl 4
    const val PREGNANT = 1 shl 5
    const val RESPIRATORY = 1 shl 6
    const val EPILEPSY = 1 shl 7
    const val HEARING_IMPAIRED = 1 shl 8
    const val VISUALLY_IMPAIRED = 1 shl 9
    const val DIALYSIS = 1 shl 10
    const val BLOOD_THINNERS = 1 shl 11
}

object Allergen {
    const val NONE = 0
    const val PENICILLIN = 1
    const val SULFA = 2
    const val NUTS = 3
    const val INSECT_STING = 4
    const val LATEX = 5
    const val OTHER_DRUG = 6
    const val OTHER = 255
}

object Instruction {
    const val NONE = 0
    const val STAY_PUT = 1
    const val TAP_PIPES = 2
    const val COVER_NOSE_MOUTH = 3
    const val MOVE_HIGHER = 4
    const val AWAY_FROM_WINDOWS = 5
    const val NO_LIFT = 6
    const val SAVE_BATTERY = 7
    const val MAKE_NOISE = 8
}

enum class ErrorKind { LENGTH, CRC, VERSION, TYPE, FIELD }

class PacketException(val kind: ErrorKind, message: String) : IllegalArgumentException("$kind: $message")

sealed interface Packet {
    val type: PacketType
    val deviceId: Int
    val seq: Int
}

/** SOS, BEACON, SOS_CONFIRMED and CANCEL share this body (spec 2.4). */
data class VictimPacket(
    override val type: PacketType,
    override val deviceId: Int,
    override val seq: Int,
    val latE7: Int?,
    val lonE7: Int?,
    val crisis: Int = Crisis.UNSPECIFIED,
    val urgency: Int = Urgency.UNKNOWN,
    val phoneAlive: Boolean = false,
    val signsOfLife: Boolean = false,
    val headcount: Int? = null,
    val injured: Int? = null,
    val floor: Int? = null,
    val medInsulin: Boolean = false,
    val medCannotWalk: Boolean = false,
    val medSevereAllergy: Boolean = false,
) : Packet {
    val locationValid: Boolean
        get() = latE7 != null && lonE7 != null &&
            latE7 in -TrataPacket.LAT_MAX..TrataPacket.LAT_MAX && lonE7 in -TrataPacket.LON_MAX..TrataPacket.LON_MAX
}

/** PROFILE body (spec 2.5b). */
data class ProfilePacket(
    override val deviceId: Int,
    override val seq: Int,
    val bloodGroup: Int = BloodGroup.UNKNOWN,
    val ageBand: Int = AgeBand.UNKNOWN,
    val medFlags: Int = 0,
    val allergen: Int = Allergen.NONE,
) : Packet {
    override val type: PacketType get() = PacketType.PROFILE
}

/** ACK body (spec 2.6). deviceId is the TARGET case, seq the acked seq. */
data class AckPacket(
    override val deviceId: Int,
    override val seq: Int,
    val ackLevel: Int,
    val etaMin: Int? = null,
    val instruction: Int = Instruction.NONE,
    val ackedType: Int = PacketType.SOS.code,
) : Packet {
    override val type: PacketType get() = PacketType.ACK
}

/** The 3 SOS medical bits derived from PROFILE flags. */
data class SosMedBits(val insulin: Boolean, val cannotWalk: Boolean, val severeAllergy: Boolean)

object TrataPacket {
    const val PACKET_LEN = 16
    const val VERSION = 1
    const val LATLON_NONE = 0x7FFFFFFF
    const val LAT_MAX = 900_000_000
    const val LON_MAX = 1_800_000_000
    private const val COUNT_UNKNOWN = 0xF
    private const val FLOOR_UNKNOWN = -16
    private const val ETA_UNKNOWN = 0xFF

    /** CRC-8/SMBUS: poly 0x07, init 0x00, no reflection, no xorout. */
    fun crc8(data: ByteArray, length: Int = data.size): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    /** Serial-number arithmetic on u8: candidate is newer if (candidate - reference) mod 256 is in 1..127. */
    fun seqIsNewer(candidate: Int, reference: Int): Boolean = ((candidate - reference) and 0xFF) in 1..127

    fun medBitsFromProfile(medFlags: Int): SosMedBits = SosMedBits(
        insulin = medFlags and (MedFlag.DIABETIC or MedFlag.INSULIN_DEPENDENT) != 0,
        cannotWalk = medFlags and MedFlag.CANNOT_WALK != 0,
        severeAllergy = medFlags and MedFlag.SEVERE_ALLERGY != 0,
    )

    // --- encode ---------------------------------------------------------------

    private fun field(ok: Boolean, message: () -> String) {
        if (!ok) throw PacketException(ErrorKind.FIELD, message())
    }

    private fun intIn(value: Int, lo: Int, hi: Int, name: String): Int {
        field(value in lo..hi) { "$name=$value not in $lo..$hi" }
        return value
    }

    /** Apply the spec 2.4 encoder rules (clamping, injured<=headcount, paired no-fix). */
    fun normalize(p: VictimPacket): VictimPacket {
        fun clampCount(v: Int?, name: String): Int? {
            if (v == null) return null
            field(v >= 0) { "$name=$v must be >= 0" }
            return minOf(v, 14)
        }
        var hc = clampCount(p.headcount, "headcount")
        val inj = clampCount(p.injured, "injured")
        if (hc != null && inj != null && inj > hc) hc = inj
        val floor = p.floor?.coerceIn(-15, 15)
        val noFix = p.latE7 == null || p.lonE7 == null
        return p.copy(
            headcount = hc, injured = inj, floor = floor,
            latE7 = if (noFix) null else p.latE7, lonE7 = if (noFix) null else p.lonE7,
        )
    }

    private fun header(type: PacketType, deviceId: Int, seq: Int): ByteArray {
        intIn(deviceId, 0, 0xFFFF, "deviceId")
        intIn(seq, 0, 0xFF, "seq")
        val b = ByteArray(PACKET_LEN)
        b[0] = ((VERSION shl 4) or type.code).toByte()
        b[1] = (deviceId ushr 8).toByte()
        b[2] = deviceId.toByte()
        b[3] = seq.toByte()
        return b
    }

    private fun putI32(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    private fun seal(b: ByteArray): ByteArray {
        b[15] = crc8(b, 15).toByte()
        return b
    }

    private fun Boolean.bit(): Int = if (this) 1 else 0

    private fun encodeVictim(input: VictimPacket): ByteArray {
        if (!input.type.isVictim) throw PacketException(ErrorKind.TYPE, "type ${input.type} is not a victim packet type")
        val p = normalize(input)
        val lat: Int
        val lon: Int
        if (p.latE7 == null || p.lonE7 == null) {
            lat = LATLON_NONE; lon = LATLON_NONE
        } else {
            lat = intIn(p.latE7, -LAT_MAX, LAT_MAX, "latE7")
            lon = intIn(p.lonE7, -LON_MAX, LON_MAX, "lonE7")
        }
        val crisis = intIn(p.crisis, 0, 15, "crisis")
        val urgency = intIn(p.urgency, 0, 3, "urgency")
        val hc = p.headcount ?: COUNT_UNKNOWN
        val inj = p.injured ?: COUNT_UNKNOWN
        val floor = p.floor ?: FLOOR_UNKNOWN
        val b = header(p.type, p.deviceId, p.seq)
        putI32(b, 4, lat)
        putI32(b, 8, lon)
        b[12] = ((crisis shl 4) or (urgency shl 2) or (p.phoneAlive.bit() shl 1) or p.signsOfLife.bit()).toByte()
        b[13] = ((hc shl 4) or inj).toByte()
        b[14] = (((floor and 0x1F) shl 3) or (p.medInsulin.bit() shl 2) or (p.medCannotWalk.bit() shl 1) or
            p.medSevereAllergy.bit()).toByte()
        return seal(b)
    }

    private fun encodeProfile(p: ProfilePacket): ByteArray {
        val b = header(PacketType.PROFILE, p.deviceId, p.seq)
        b[4] = ((intIn(p.bloodGroup, 0, 15, "bloodGroup") shl 4) or intIn(p.ageBand, 0, 15, "ageBand")).toByte()
        val flags = intIn(p.medFlags, 0, 0xFFFF, "medFlags")
        b[5] = (flags ushr 8).toByte()
        b[6] = flags.toByte()
        b[7] = intIn(p.allergen, 0, 0xFF, "allergen").toByte()
        return seal(b)
    }

    private fun encodeAck(p: AckPacket): ByteArray {
        val b = header(PacketType.ACK, p.deviceId, p.seq)
        b[4] = intIn(p.ackLevel, 1, 2, "ackLevel").toByte()
        b[5] = (p.etaMin?.let { intIn(it, 0, 254, "etaMin") } ?: ETA_UNKNOWN).toByte()
        b[6] = intIn(p.instruction, 0, 0xFF, "instruction").toByte()
        b[7] = intIn(p.ackedType, 0, 15, "ackedType").toByte()
        return seal(b)
    }

    /** Encode to exactly 16 bytes. Throws PacketException(FIELD|TYPE) on invalid input. */
    fun encode(p: Packet): ByteArray = when (p) {
        is VictimPacket -> encodeVictim(p)
        is ProfilePacket -> encodeProfile(p)
        is AckPacket -> encodeAck(p)
    }

    // --- decode ---------------------------------------------------------------

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun i32(b: ByteArray, i: Int): Int =
        (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)

    /** Validates length, CRC, version and type, in that order. */
    private fun checkFrame(b: ByteArray): PacketType {
        if (b.size != PACKET_LEN) throw PacketException(ErrorKind.LENGTH, "expected $PACKET_LEN bytes, got ${b.size}")
        val crc = crc8(b, 15)
        if (crc != u8(b, 15)) throw PacketException(ErrorKind.CRC, "crc ${u8(b, 15)} != computed $crc")
        val version = u8(b, 0) ushr 4
        if (version != VERSION) throw PacketException(ErrorKind.VERSION, "unsupported version $version")
        val code = u8(b, 0) and 0x0F
        return PacketType.fromCode(code) ?: throw PacketException(ErrorKind.TYPE, "unknown type $code")
    }

    /**
     * Decode 16 bytes. Throws PacketException on invalid input.
     * Out-of-range coordinates do NOT throw: check [VictimPacket.locationValid]. Reserved bits are ignored.
     */
    fun decode(b: ByteArray): Packet {
        val type = checkFrame(b)
        val deviceId = u16(b, 1)
        val seq = u8(b, 3)
        if (type.isVictim) {
            var lat: Int? = i32(b, 4)
            var lon: Int? = i32(b, 8)
            if (lat == LATLON_NONE || lon == LATLON_NONE) { lat = null; lon = null }
            val b12 = u8(b, 12)
            val b13 = u8(b, 13)
            val b14 = u8(b, 14)
            val hc = b13 ushr 4
            val inj = b13 and 0x0F
            var floor = b14 ushr 3
            if (floor and 0x10 != 0) floor -= 32
            return VictimPacket(
                type = type, deviceId = deviceId, seq = seq, latE7 = lat, lonE7 = lon,
                crisis = b12 ushr 4, urgency = (b12 ushr 2) and 0x3,
                phoneAlive = b12 and 0x2 != 0, signsOfLife = b12 and 0x1 != 0,
                headcount = hc.takeIf { it != COUNT_UNKNOWN },
                injured = inj.takeIf { it != COUNT_UNKNOWN },
                floor = floor.takeIf { it != FLOOR_UNKNOWN },
                medInsulin = b14 and 0x4 != 0, medCannotWalk = b14 and 0x2 != 0, medSevereAllergy = b14 and 0x1 != 0,
            )
        }
        if (type == PacketType.PROFILE) {
            return ProfilePacket(
                deviceId = deviceId, seq = seq, bloodGroup = u8(b, 4) ushr 4, ageBand = u8(b, 4) and 0x0F,
                medFlags = u16(b, 5), allergen = u8(b, 7),
            )
        }
        val level = u8(b, 4)
        if (level != AckLevel.RECEIVED && level != AckLevel.RESCUE_ACK) {
            throw PacketException(ErrorKind.FIELD, "ackLevel $level invalid")
        }
        return AckPacket(
            deviceId = deviceId, seq = seq, ackLevel = level, etaMin = u8(b, 5).takeIf { it != ETA_UNKNOWN },
            instruction = u8(b, 6), ackedType = u8(b, 7),
        )
    }

    fun decodeHex(hex: String): Packet = decode(hexToBytes(hex))

    /**
     * Overwrite deviceId and seq and recompute the CRC (what the case does to phone packets).
     * The input frame must pass length, CRC, version and type checks first. Returns a new array.
     */
    fun stamp(input: ByteArray, deviceId: Int, seq: Int): ByteArray {
        checkFrame(input)
        intIn(deviceId, 0, 0xFFFF, "deviceId")
        intIn(seq, 0, 0xFF, "seq")
        val b = input.copyOf()
        b[1] = (deviceId ushr 8).toByte()
        b[2] = deviceId.toByte()
        b[3] = seq.toByte()
        return seal(b)
    }

    fun toHex(b: ByteArray): String = b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd-length hex" }
        return ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }
}
