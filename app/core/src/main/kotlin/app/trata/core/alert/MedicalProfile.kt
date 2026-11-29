package app.trata.core.alert

import kotlinx.serialization.Serializable

/** The stored voice medical profile (spec §5.7). Fields not in the brief's list stay at defaults. */
@Serializable
data class MedicalProfile(
    val flags: Set<MedicalFlag> = emptySet(),
    val bloodGroup: BloodGroup? = null,
    val transcript: String = "",
)
