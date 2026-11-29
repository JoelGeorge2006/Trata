package app.trata.core.wire

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.LatLon
import app.trata.core.alert.LogSender
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.SendKind
import app.trata.core.alert.SendResult
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import trata.packet.TrataPacket
import trata.packet.VictimPacket
import java.io.File

class WireMapperTest {
    private val vectors: Map<String, String> by lazy {
        val path = System.getProperty("trata.vectors") ?: "../../packet/vectors/v1.json"
        val root = JSONObject(File(path).readText())
        val out = mutableMapOf<String, String>()
        fun scan(any: Any?) {
            when (any) {
                is JSONObject -> {
                    val hex = any.optString("hex", "")
                    if (any.has("name") && hex.length == 32) out.putIfAbsent(any.getString("name"), hex.uppercase())
                    any.keys().forEach { scan(any.get(it)) }
                }
                is org.json.JSONArray -> for (i in 0 until any.length()) scan(any.get(i))
            }
        }
        scan(root)
        out
    }

    private val demoAlert = TrataAlert(
        crisisType = CrisisType.COLLAPSE,
        headcount = 3,
        injured = 1,
        floor = 3,
        medicalFlags = setOf(MedicalFlag.DIABETIC_INSULIN),
        bloodGroup = BloodGroup.O_POS,
        urgency = Urgency.CRITICAL,
        lastKnownLocation = LatLon(12.9716, 77.5946),
        locationAgeSeconds = 30,
        locationIsManual = false,
    )

    @Test
    fun `demo alert stamped with 4A2F seq 7 equals spec demo_sos`() {
        val phoneBytes = WireMapper.encodeAlert(demoAlert, SendKind.SOS)
        assertEquals(0, phoneBytes[1].toInt() or phoneBytes[2].toInt() or phoneBytes[3].toInt(), "phone writes id 0 seq 0")
        val stamped = TrataPacket.stamp(phoneBytes, 0x4A2F, 7)
        assertEquals("114A2F0707BB4F202E3FFF101E311C6E", TrataPacket.toHex(stamped))
        assertEquals(vectors["demo_sos"], TrataPacket.toHex(stamped), "agrees with packet/vectors/v1.json")
    }

    @Test
    fun `demo alert confirmed stamped with seq 8 equals spec demo_sos_confirmed`() {
        val stamped = TrataPacket.stamp(WireMapper.encodeAlert(demoAlert, SendKind.SOS_CONFIRMED), 0x4A2F, 8)
        assertEquals("154A2F0807BB4F202E3FFF101E311CC6", TrataPacket.toHex(stamped))
    }

    @Test
    fun `unknowns map to wire unknowns not zero`() {
        val bytes = WireMapper.encodeAlert(TrataAlert(urgency = Urgency.LOW, headcount = 1), SendKind.SOS)
        val p = TrataPacket.decode(bytes) as VictimPacket
        assertNull(p.latE7)
        assertNull(p.injured)
        assertNull(p.floor)
        assertEquals(1, p.headcount)
        assertEquals(0, p.crisis)
        assertEquals(1, p.urgency)
    }

    @Test
    fun `ground floor and zero injured stay zero`() {
        val p = TrataPacket.decode(
            WireMapper.encodeAlert(TrataAlert(floor = 0, injured = 0, headcount = 2, urgency = Urgency.LOW), SendKind.SOS),
        ) as VictimPacket
        assertEquals(0, p.floor)
        assertEquals(0, p.injured)
    }

    @Test
    fun `basement floor is negative`() {
        val p = TrataPacket.decode(WireMapper.encodeAlert(TrataAlert(floor = -1), SendKind.SOS)) as VictimPacket
        assertEquals(-1, p.floor)
    }

    @Test
    fun `every crisis type maps to a distinct wire code`() {
        val codes = CrisisType.entries.map { WireMapper.crisisCode(it) }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(codes.none { it == 0 })
    }

    @Test
    fun `profile O+ diabetic insulin`() {
        val p = MedicalProfile(flags = setOf(MedicalFlag.DIABETIC_INSULIN), bloodGroup = BloodGroup.O_POS)
        val hex = TrataPacket.toHex(TrataPacket.stamp(WireMapper.encodeProfile(p), 0x4A2F, 0x0A))
        // demo_profile is "O+, adult, diabetic + insulin": byte 4 = 0x73. Our profile has no adult claim, so 0x70.
        assertEquals("144A2F0A70000300", hex.substring(0, 16))
    }

    @Test
    fun `log sender returns phone hex and never throws`() = runTest {
        val lines = mutableListOf<String>()
        val r = LogSender { lines += it }.send(demoAlert, SendKind.SOS)
        assertTrue(r is SendResult.Accepted)
        assertEquals("11000000", r.packetHex!!.substring(0, 8))
        assertEquals(1, lines.size)
        val bad = LogSender { lines += it }.send(demoAlert.copy(headcount = -3), SendKind.SOS)
        assertTrue(bad is SendResult.Failed)
    }
}
