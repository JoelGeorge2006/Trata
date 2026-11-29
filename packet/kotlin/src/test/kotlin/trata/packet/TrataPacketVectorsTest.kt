package trata.packet

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Runs packet/vectors/v1.json against the Kotlin library. Path comes from -Dtrata.vectors (set by Gradle). */
class TrataPacketVectorsTest {
    private val vectors: JSONObject by lazy {
        val path = System.getProperty("trata.vectors") ?: "../vectors/v1.json"
        JSONObject(File(path).readText(Charsets.UTF_8))
    }

    private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

    private fun packetFromJson(d: JSONObject): Packet {
        val type = PacketType.valueOf(d.getString("type"))
        return when {
            type.isVictim -> VictimPacket(
                type = type, deviceId = d.getInt("device_id"), seq = d.getInt("seq"),
                latE7 = d.intOrNull("lat_e7"), lonE7 = d.intOrNull("lon_e7"),
                crisis = d.getInt("crisis"), urgency = d.getInt("urgency"),
                phoneAlive = d.getBoolean("phone_alive"), signsOfLife = d.getBoolean("signs_of_life"),
                headcount = d.intOrNull("headcount"), injured = d.intOrNull("injured"), floor = d.intOrNull("floor"),
                medInsulin = d.getBoolean("med_insulin"), medCannotWalk = d.getBoolean("med_cannot_walk"),
                medSevereAllergy = d.getBoolean("med_severe_allergy"),
            )
            type == PacketType.PROFILE -> ProfilePacket(
                deviceId = d.getInt("device_id"), seq = d.getInt("seq"), bloodGroup = d.getInt("blood_group"),
                ageBand = d.getInt("age_band"), medFlags = d.getInt("med_flags"), allergen = d.getInt("allergen"),
            )
            else -> AckPacket(
                deviceId = d.getInt("device_id"), seq = d.getInt("seq"), ackLevel = d.getInt("ack_level"),
                etaMin = d.intOrNull("eta_min"), instruction = d.getInt("instruction"),
                ackedType = d.getInt("acked_type"),
            )
        }
    }

    private fun objects(key: String): List<JSONObject> {
        val arr = vectors.getJSONArray(key)
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun arrays(key: String): List<JSONArray> {
        val arr = vectors.getJSONArray(key)
        return (0 until arr.length()).map { arr.getJSONArray(it) }
    }

    @Test
    fun crcCheckValue() {
        val c = vectors.getJSONObject("crc_check")
        assertEquals(c.getString("crc").toInt(16), TrataPacket.crc8(c.getString("input_ascii").toByteArray()))
    }

    @TestFactory
    fun valid() = objects("valid").map { v ->
        DynamicTest.dynamicTest(v.getString("name")) {
            val expected = packetFromJson(v.getJSONObject("packet"))
            assertEquals(v.getString("hex"), TrataPacket.toHex(TrataPacket.encode(expected)))
            assertEquals(expected, TrataPacket.decodeHex(v.getString("hex")))
        }
    }

    @TestFactory
    fun decodeOnly() = objects("decode_only").map { v ->
        DynamicTest.dynamicTest(v.getString("name")) {
            val got = TrataPacket.decodeHex(v.getString("hex"))
            assertEquals(packetFromJson(v.getJSONObject("packet")), got)
            if (!v.isNull("location_valid")) {
                assertEquals(v.getBoolean("location_valid"), (got as VictimPacket).locationValid)
            }
        }
    }

    @TestFactory
    fun decodeInvalid() = objects("decode_invalid").map { v ->
        DynamicTest.dynamicTest(v.getString("name")) {
            val e = assertFailsWith<PacketException> { TrataPacket.decodeHex(v.getString("hex")) }
            assertEquals(v.getString("error"), e.kind.name)
        }
    }

    @TestFactory
    fun encodeNormalize() = objects("encode_normalize").map { v ->
        DynamicTest.dynamicTest(v.getString("name")) {
            assertEquals(v.getString("hex"), TrataPacket.toHex(TrataPacket.encode(packetFromJson(v.getJSONObject("packet")))))
            assertEquals(packetFromJson(v.getJSONObject("normalized")), TrataPacket.decodeHex(v.getString("hex")))
        }
    }

    @TestFactory
    fun encodeInvalid() = objects("encode_invalid").map { v ->
        DynamicTest.dynamicTest(v.getString("name")) {
            val e = assertFailsWith<PacketException> { TrataPacket.encode(packetFromJson(v.getJSONObject("packet"))) }
            assertEquals(v.getString("error"), e.kind.name)
        }
    }

    @TestFactory
    fun stamp() = objects("stamp").map { v ->
        DynamicTest.dynamicTest(v.getString("name")) {
            val input = TrataPacket.hexToBytes(v.getString("input_hex"))
            val snapshot = input.copyOf()
            if (v.isNull("error")) {
                val out = TrataPacket.stamp(input, v.getInt("device_id"), v.getInt("seq"))
                assertEquals(v.getString("hex"), TrataPacket.toHex(out))
            } else {
                val e = assertFailsWith<PacketException> { TrataPacket.stamp(input, v.getInt("device_id"), v.getInt("seq")) }
                assertEquals(v.getString("error"), e.kind.name)
            }
            assertContentEquals(snapshot, input, "stamp must not mutate its input")
        }
    }

    @Test
    fun seqIsNewer() {
        for (row in arrays("seq_is_newer")) {
            assertEquals(row.getBoolean(2), TrataPacket.seqIsNewer(row.getInt(0), row.getInt(1)), "row $row")
        }
    }

    @Test
    fun medBitsFromProfile() {
        for (row in arrays("med_bits_from_profile")) {
            assertEquals(
                SosMedBits(row.getBoolean(1), row.getBoolean(2), row.getBoolean(3)),
                TrataPacket.medBitsFromProfile(row.getInt(0)), "flags ${row.getInt(0)}",
            )
        }
    }

    // --- Kotlin-specific behaviour the JSON cannot express ------------------------

    private fun sos(headcount: Int? = null, deviceId: Int = 1, seq: Int = 1, type: PacketType = PacketType.SOS) =
        VictimPacket(type = type, deviceId = deviceId, seq = seq, latE7 = null, lonE7 = null, headcount = headcount)

    @Test
    fun negativeCountRejected() {
        assertEquals(ErrorKind.FIELD, assertFailsWith<PacketException> { TrataPacket.encode(sos(headcount = -1)) }.kind)
    }

    @Test
    fun eta255RejectedUseNull() {
        assertFailsWith<PacketException> { TrataPacket.encode(AckPacket(deviceId = 1, seq = 1, ackLevel = 1, etaMin = 255)) }
    }

    @Test
    fun deviceIdAndSeqRanges() {
        for (p in listOf(sos(deviceId = 0x10000), sos(deviceId = -1), sos(seq = 256), sos(seq = -1))) {
            assertFailsWith<PacketException> { TrataPacket.encode(p) }
        }
    }

    @Test
    fun victimWithAckTypeRejected() {
        assertEquals(ErrorKind.TYPE, assertFailsWith<PacketException> { TrataPacket.encode(sos(type = PacketType.ACK)) }.kind)
    }

    @Test
    fun exhaustiveVictimByteRoundtrip() {
        val base = TrataPacket.hexToBytes(objects("valid").first().getString("hex"))
        for (idx in 12..14) {
            for (value in 0..255) {
                val buf = base.copyOf()
                buf[idx] = value.toByte()
                buf[15] = TrataPacket.crc8(buf, 15).toByte()
                val p = TrataPacket.decode(buf) as VictimPacket
                if (idx == 13 && p.headcount != null && p.injured != null && p.injured > p.headcount) continue
                assertContentEquals(buf, TrataPacket.encode(p), "byte $idx value $value")
            }
        }
        assertTrue(true)
    }
}
