package app.trata.core.wire

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.SendKind
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import trata.packet.AgeBand
import trata.packet.Crisis
import trata.packet.MedFlag
import trata.packet.PacketType
import trata.packet.ProfilePacket
import trata.packet.TrataPacket
import trata.packet.VictimPacket
import kotlin.math.roundToLong
import trata.packet.BloodGroup as WireBlood
import trata.packet.Urgency as WireUrgency

/**
 * The single place where domain types meet the wire. It only maps fields to `packet/kotlin` types
 * and calls [TrataPacket.encode]; every byte, bit, clamp and CRC comes from packet/.
 *
 * The phone always writes device_id 0 and seq 0 (spec §2.7). The case stamps both.
 */
object WireMapper {
    const val PHONE_DEVICE_ID = 0
    const val PHONE_SEQ = 0

    fun crisisCode(c: CrisisType?): Int = when (c) {
        null -> Crisis.UNSPECIFIED
        CrisisType.COLLAPSE -> Crisis.BUILDING_COLLAPSE
        CrisisType.FLOOD -> Crisis.FLOOD
        CrisisType.FIRE -> Crisis.FIRE
        CrisisType.EARTHQUAKE -> Crisis.EARTHQUAKE
        CrisisType.LANDSLIDE -> Crisis.LANDSLIDE
        CrisisType.TRAPPED -> Crisis.TRAPPED
        CrisisType.MEDICAL -> Crisis.MEDICAL
        CrisisType.CYCLONE -> Crisis.CYCLONE
        CrisisType.STAMPEDE -> Crisis.STAMPEDE
        CrisisType.GAS_LEAK -> Crisis.GAS_LEAK
        CrisisType.OTHER -> Crisis.OTHER
    }

    fun urgencyCode(u: Urgency?): Int = when (u) {
        null -> WireUrgency.UNKNOWN
        Urgency.LOW -> WireUrgency.LOW
        Urgency.HIGH -> WireUrgency.HIGH
        Urgency.CRITICAL -> WireUrgency.CRITICAL
    }

    fun bloodCode(b: BloodGroup?): Int = when (b) {
        null -> WireBlood.UNKNOWN
        BloodGroup.A_POS -> WireBlood.A_POS
        BloodGroup.A_NEG -> WireBlood.A_NEG
        BloodGroup.B_POS -> WireBlood.B_POS
        BloodGroup.B_NEG -> WireBlood.B_NEG
        BloodGroup.AB_POS -> WireBlood.AB_POS
        BloodGroup.AB_NEG -> WireBlood.AB_NEG
        BloodGroup.O_POS -> WireBlood.O_POS
        BloodGroup.O_NEG -> WireBlood.O_NEG
    }

    private fun e7(deg: Double): Int = (deg * 1e7).roundToLong().toInt()

    fun toVictimPacket(alert: TrataAlert, kind: SendKind): VictimPacket {
        val type = when (kind) {
            SendKind.SOS -> PacketType.SOS
            SendKind.SOS_CONFIRMED -> PacketType.SOS_CONFIRMED
            SendKind.PROFILE -> throw IllegalArgumentException("PROFILE is not a victim packet; use toProfilePacket")
        }
        val loc = alert.lastKnownLocation
        val f = alert.medicalFlags
        return VictimPacket(
            type = type,
            deviceId = PHONE_DEVICE_ID,
            seq = PHONE_SEQ,
            latE7 = loc?.let { e7(it.lat) },
            lonE7 = loc?.let { e7(it.lon) },
            crisis = crisisCode(alert.crisisType),
            urgency = urgencyCode(alert.urgency),
            phoneAlive = true, // the phone is, by definition, alive when it writes a packet
            signsOfLife = false, // spec §2.4: always 0 from the phone
            headcount = alert.headcount,
            injured = alert.injured,
            floor = alert.floor,
            medInsulin = MedicalFlag.DIABETIC_INSULIN in f,
            medCannotWalk = MedicalFlag.CANNOT_WALK in f,
            medSevereAllergy = MedicalFlag.SEVERE_ALLERGY in f,
        )
    }

    fun toProfilePacket(p: MedicalProfile): ProfilePacket {
        var bits = 0
        for (flag in p.flags) bits = bits or when (flag) {
            // The brief has one "insulin/diabetic" flag. Both wire bits are set so the base shows "needs insulin";
            // the SOS bit (med_insulin = diabetic | insulin_dependent) is the same either way.
            MedicalFlag.DIABETIC_INSULIN -> MedFlag.DIABETIC or MedFlag.INSULIN_DEPENDENT
            MedicalFlag.CANNOT_WALK -> MedFlag.CANNOT_WALK
            MedicalFlag.SEVERE_ALLERGY -> MedFlag.SEVERE_ALLERGY
            MedicalFlag.CARDIAC -> MedFlag.CARDIAC
            MedicalFlag.PREGNANT -> MedFlag.PREGNANT
            MedicalFlag.DIALYSIS -> MedFlag.DIALYSIS
            MedicalFlag.ELDERLY, MedicalFlag.CHILD -> 0 // carried as age band
        }
        val age = when {
            MedicalFlag.CHILD in p.flags -> AgeBand.CHILD
            MedicalFlag.ELDERLY in p.flags -> AgeBand.ELDER
            else -> AgeBand.UNKNOWN
        }
        return ProfilePacket(
            deviceId = PHONE_DEVICE_ID, seq = PHONE_SEQ,
            bloodGroup = bloodCode(p.bloodGroup), ageBand = age, medFlags = bits,
        )
    }

    fun encodeAlert(alert: TrataAlert, kind: SendKind): ByteArray = TrataPacket.encode(toVictimPacket(alert, kind))

    fun encodeProfile(p: MedicalProfile): ByteArray = TrataPacket.encode(toProfilePacket(p))

    fun hex(bytes: ByteArray): String = TrataPacket.toHex(bytes)
}
