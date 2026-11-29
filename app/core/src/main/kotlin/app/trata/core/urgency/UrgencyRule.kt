package app.trata.core.urgency

import app.trata.core.alert.CrisisType
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.Urgency
import app.trata.core.extract.Extraction

/**
 * Spec §5.6 (D13), verbatim: transcript + profile only, deterministic. No loudness or speech-rate signal.
 * Every voice SOS is at least LOW. UNKNOWN exists only for beacons, which the phone never builds.
 */
object UrgencyRule {
    private val collapseLike = setOf(CrisisType.COLLAPSE, CrisisType.TRAPPED, CrisisType.LANDSLIDE, CrisisType.EARTHQUAKE)
    private val serious = collapseLike + setOf(CrisisType.FLOOD, CrisisType.CYCLONE, CrisisType.STAMPEDE, CrisisType.MEDICAL)

    fun score(e: Extraction, medical: Set<MedicalFlag>): Urgency {
        val crisis = e.crisis
        val mobility = MedicalFlag.DIABETIC_INSULIN in medical || MedicalFlag.CANNOT_WALK in medical
        val critical = e.criticalKeyword ||
            crisis == CrisisType.FIRE || crisis == CrisisType.GAS_LEAK ||
            (crisis == CrisisType.FLOOD && e.waterRising) ||
            (mobility && crisis in collapseLike)
        if (critical) return Urgency.CRITICAL
        val injured = e.injured
        // Spec writes "injured ∈ 1..14" in wire terms (0xF = unknown); 20 spoken injured clamps to 14 on the wire.
        if ((injured != null && injured >= 1) || crisis in serious) return Urgency.HIGH
        return Urgency.LOW
    }
}
