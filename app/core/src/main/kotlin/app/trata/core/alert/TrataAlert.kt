package app.trata.core.alert

import kotlinx.serialization.Serializable

/**
 * The domain alert built from the victim's speech + stored profile + last-known location.
 *
 * `null` always means "unknown / not said". It is never 0: 0 injured and floor 0 (ground) are real answers.
 * This type has no byte layout. [app.trata.core.wire.WireMapper] converts it with `packet/kotlin`.
 */
@Serializable
data class TrataAlert(
    val crisisType: CrisisType? = null,
    val headcount: Int? = null,
    val injured: Int? = null,
    /** 0 = ground floor (Indian convention), negative = basement levels. */
    val floor: Int? = null,
    val medicalFlags: Set<MedicalFlag> = emptySet(),
    val bloodGroup: BloodGroup? = null,
    /** null only when no SOS content exists yet. Every voice SOS is at least [Urgency.LOW]. */
    val urgency: Urgency? = null,
    /** null = the phone never had a fix. */
    val lastKnownLocation: LatLon? = null,
    val locationAgeSeconds: Long? = null,
    val locationIsManual: Boolean = false,
)

@Serializable
data class LatLon(val lat: Double, val lon: Double) {
    init {
        require(lat in -90.0..90.0) { "lat $lat out of range" }
        require(lon in -180.0..180.0) { "lon $lon out of range" }
    }
}

/** Spec §2.5, 1:1 with the wire crisis codes (codes live in packet/, mapped in WireMapper). */
@Serializable
enum class CrisisType { COLLAPSE, FLOOD, FIRE, EARTHQUAKE, LANDSLIDE, TRAPPED, MEDICAL, CYCLONE, STAMPEDE, GAS_LEAK, OTHER }

@Serializable
enum class Urgency { LOW, HIGH, CRITICAL }

@Serializable
enum class BloodGroup(val label: String) {
    A_POS("A+"), A_NEG("A−"), B_POS("B+"), B_NEG("B−"), AB_POS("AB+"), AB_NEG("AB−"), O_POS("O+"), O_NEG("O−")
}

/**
 * Medical flags from the voice profile (brief list). ELDERLY / CHILD become the PROFILE age band;
 * DIABETIC_INSULIN / CANNOT_WALK / SEVERE_ALLERGY also become the 3 SOS medical bits.
 */
@Serializable
enum class MedicalFlag { DIABETIC_INSULIN, CANNOT_WALK, SEVERE_ALLERGY, CARDIAC, PREGNANT, ELDERLY, CHILD, DIALYSIS }

@Serializable
enum class Language(val bcp47: String) { HINDI("hi-IN"), TAMIL("ta-IN") }

/** What a send means on the wire (spec §2.3): unconfirmed SOS, voice-confirmed SOS, or the medical profile. */
enum class SendKind { SOS, SOS_CONFIRMED, PROFILE }
