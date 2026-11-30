package app.trata.core.online

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON bodies of app/API.md v1. Keys are snake_case on the wire. */
val ApiJson = Json { ignoreUnknownKeys = true; explicitNulls = true; encodeDefaults = true }

@Serializable
data class Fields(val crisis: String?, val headcount: Int?, val injured: Int?, val floor: Int?)

@Serializable
data class Medical(@SerialName("medical_flags") val medicalFlags: List<String>, @SerialName("blood_group") val bloodGroup: String?)

@Serializable
data class ApiLocation(
    val lat: Double,
    val lon: Double,
    @SerialName("accuracy_m") val accuracyM: Float? = null,
    @SerialName("age_s") val ageS: Long? = null,
    val manual: Boolean = false,
)

@Serializable
data class SosRequest(
    val id: String,
    @SerialName("created_at") val createdAt: String,
    val trigger: String,
    val language: String = "hi",
    val transcript: String?,
    @SerialName("asr_ok") val asrOk: Boolean,
    val fields: Fields,
    val urgency: String,
    val medical: Medical,
    val location: ApiLocation?,
    @SerialName("battery_pct") val batteryPct: Int?,
    @SerialName("sms_fallback_sent") val smsFallbackSent: Boolean = false,
)

@Serializable
data class UpdateRequest(
    val id: String,
    @SerialName("sent_at") val sentAt: String,
    val location: ApiLocation? = null,
    @SerialName("battery_pct") val batteryPct: Int? = null,
    @SerialName("user_safe") val userSafe: Boolean? = null,
    @SerialName("sms_fallback_sent") val smsFallbackSent: Boolean? = null,
)

@Serializable
data class Ack(val at: String? = null, @SerialName("eta_min") val etaMin: Int? = null, val instruction: Int = 0)

/** Responder -> caller message (typed or voice). [textNative] is already translated to the caller's language. */
@Serializable
data class ApiMessage(
    val id: String,
    val at: String? = null,
    val kind: String = "text",
    val text: String? = null,
    @SerialName("text_native") val textNative: String? = null,
    val lang: String? = null,
    @SerialName("has_audio") val hasAudio: Boolean = false,
    val ready: Boolean = false,
)

@Serializable
data class SosStatus(
    val id: String,
    val state: String,
    @SerialName("received_at") val receivedAt: String? = null,
    @SerialName("user_safe") val userSafe: Boolean = false,
    val ack: Ack? = null,
    @SerialName("closed_at") val closedAt: String? = null,
    @SerialName("close_reason") val closeReason: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val messages: List<ApiMessage> = emptyList(),
) {
    val isClosed: Boolean get() = state == "closed"
}

@Serializable
data class ApiUser(val id: String, val phone: String, val name: String)

@Serializable
data class AuthResponse(val token: String, val user: ApiUser, @SerialName("responder_phone") val responderPhone: String?)

@Serializable
data class LoginRequest(val phone: String, val password: String, @SerialName("device_name") val deviceName: String)

@Serializable
data class RegisterRequest(val phone: String, val password: String, val name: String, @SerialName("device_name") val deviceName: String)

@Serializable
data class ApiProfile(
    @SerialName("medical_flags") val medicalFlags: List<String> = emptyList(),
    @SerialName("blood_group") val bloodGroup: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class MeResponse(val user: ApiUser, val profile: ApiProfile? = null, @SerialName("responder_phone") val responderPhone: String?)

@Serializable
data class ApiErrorBody(val error: ApiErrorDetail)

@Serializable
data class ApiErrorDetail(val code: String, val message: String = "")

/** Domain ↔ API enum strings (API.md "Shared enums"). */
object ApiEnums {
    fun crisis(c: CrisisType?): String? = c?.name?.lowercase()
    fun urgency(u: Urgency?): String = (u ?: Urgency.LOW).name.lowercase()
    fun flag(f: MedicalFlag): String = f.name.lowercase()
    fun flagOf(s: String): MedicalFlag? = MedicalFlag.entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
    fun blood(b: BloodGroup?): String? = b?.let {
        when (it) {
            BloodGroup.A_POS -> "A+"; BloodGroup.A_NEG -> "A-"; BloodGroup.B_POS -> "B+"; BloodGroup.B_NEG -> "B-"
            BloodGroup.AB_POS -> "AB+"; BloodGroup.AB_NEG -> "AB-"; BloodGroup.O_POS -> "O+"; BloodGroup.O_NEG -> "O-"
        }
    }
    fun bloodOf(s: String?): BloodGroup? = BloodGroup.entries.firstOrNull { blood(it) == s }

    fun medical(p: MedicalProfile?): Medical =
        Medical(p?.flags.orEmpty().sortedBy { it.ordinal }.map(::flag), blood(p?.bloodGroup))

    fun profile(p: MedicalProfile): ApiProfile = ApiProfile(p.flags.sortedBy { it.ordinal }.map(::flag), blood(p.bloodGroup))

    fun fields(a: TrataAlert) = Fields(crisis(a.crisisType), a.headcount, a.injured, a.floor)
}
