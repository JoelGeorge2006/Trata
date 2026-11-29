/*
 * Trata packet v1: encode/decode for the 16-byte, language-free SOS packet.
 *
 * Normative source: .plans/trata-v1-spec.md section 2.
 * Cross-language vectors: packet/vectors/v1.json (C copy: test/vectors.h).
 *
 * C99, no malloc, no globals, explicit shifts only (never struct bitfields).
 * Builds on the host (tests) and on the ESP32-S3 (firmware/, via lib_extra_dirs).
 *
 * API sentinels (C cannot use NULL for integers):
 *   - counts:  TRATA_COUNT_UNKNOWN (0xFF). Any other value is a number; >14 clamps to 14.
 *   - floor:   TRATA_FLOOR_UNKNOWN (INT8_MIN). Any other value clamps to [-15, 15].
 *   - lat/lon: TRATA_LATLON_NONE (INT32_MAX) = no fix. If either is NONE, both are sent as NONE.
 *   - eta:     TRATA_ETA_UNKNOWN (0xFF).
 * These are API values. The wire uses 0xF / -16 / 0x7FFFFFFF / 0xFF (spec 2.4, 2.6).
 */
#ifndef TRATA_PACKET_H
#define TRATA_PACKET_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define TRATA_PACKET_LEN 16
#define TRATA_VERSION 1

#define TRATA_COUNT_UNKNOWN ((uint8_t)0xFF)
#define TRATA_FLOOR_UNKNOWN ((int8_t)INT8_MIN)
#define TRATA_LATLON_NONE ((int32_t)INT32_MAX)
#define TRATA_ETA_UNKNOWN ((uint8_t)0xFF)
#define TRATA_LAT_MAX 900000000L
#define TRATA_LON_MAX 1800000000L

typedef enum {
    TRATA_TYPE_SOS = 1,
    TRATA_TYPE_BEACON = 2,
    TRATA_TYPE_ACK = 3,
    TRATA_TYPE_PROFILE = 4,
    TRATA_TYPE_SOS_CONFIRMED = 5,
    TRATA_TYPE_CANCEL = 6 /* reserved in the demo; decodes like a victim packet */
} trata_type_t;

typedef enum {
    TRATA_CRISIS_UNSPECIFIED = 0,
    TRATA_CRISIS_BUILDING_COLLAPSE = 1,
    TRATA_CRISIS_FLOOD = 2,
    TRATA_CRISIS_FIRE = 3,
    TRATA_CRISIS_EARTHQUAKE = 4,
    TRATA_CRISIS_LANDSLIDE = 5,
    TRATA_CRISIS_TRAPPED = 6,
    TRATA_CRISIS_MEDICAL = 7,
    TRATA_CRISIS_CYCLONE = 8,
    TRATA_CRISIS_STAMPEDE = 9,
    TRATA_CRISIS_GAS_LEAK = 10,
    TRATA_CRISIS_OTHER = 15 /* 11-14 reserved */
} trata_crisis_t;

typedef enum {
    TRATA_URGENCY_UNKNOWN = 0,
    TRATA_URGENCY_LOW = 1,
    TRATA_URGENCY_HIGH = 2,
    TRATA_URGENCY_CRITICAL = 3
} trata_urgency_t;

typedef enum { TRATA_ACK_RECEIVED = 1, TRATA_ACK_RESCUE = 2 } trata_ack_level_t;

/* PROFILE med_flags bits (spec 2.5b) */
#define TRATA_MED_DIABETIC (1u << 0)
#define TRATA_MED_INSULIN_DEPENDENT (1u << 1)
#define TRATA_MED_CANNOT_WALK (1u << 2)
#define TRATA_MED_SEVERE_ALLERGY (1u << 3)
#define TRATA_MED_CARDIAC (1u << 4)
#define TRATA_MED_PREGNANT (1u << 5)
#define TRATA_MED_RESPIRATORY (1u << 6)
#define TRATA_MED_EPILEPSY (1u << 7)
#define TRATA_MED_HEARING_IMPAIRED (1u << 8)
#define TRATA_MED_VISUALLY_IMPAIRED (1u << 9)
#define TRATA_MED_DIALYSIS (1u << 10)
#define TRATA_MED_BLOOD_THINNERS (1u << 11)

/* The 3 SOS medical bits, as returned by trata_med_bits_from_profile() */
#define TRATA_SOS_MED_INSULIN (1u << 2)
#define TRATA_SOS_MED_CANNOT_WALK (1u << 1)
#define TRATA_SOS_MED_SEVERE_ALLERGY (1u << 0)

typedef enum {
    TRATA_OK = 0,
    TRATA_ERR_LENGTH,
    TRATA_ERR_CRC,
    TRATA_ERR_VERSION,
    TRATA_ERR_TYPE,
    TRATA_ERR_FIELD
} trata_err_t;

/* SOS, BEACON, SOS_CONFIRMED, CANCEL (spec 2.4) */
typedef struct {
    uint8_t type;
    uint16_t device_id;
    uint8_t seq;
    int32_t lat_e7; /* TRATA_LATLON_NONE = no fix */
    int32_t lon_e7;
    uint8_t crisis;  /* 0..15 */
    uint8_t urgency; /* 0..3 */
    bool phone_alive;
    bool signs_of_life;
    uint8_t headcount; /* TRATA_COUNT_UNKNOWN or a number */
    uint8_t injured;
    int8_t floor; /* TRATA_FLOOR_UNKNOWN or a number */
    bool med_insulin;
    bool med_cannot_walk;
    bool med_severe_allergy;
} trata_victim_t;

/* PROFILE (spec 2.5b) */
typedef struct {
    uint16_t device_id;
    uint8_t seq;
    uint8_t blood_group; /* 0..15 */
    uint8_t age_band;    /* 0..15 */
    uint16_t med_flags;
    uint8_t allergen;
} trata_profile_t;

/* ACK (spec 2.6). device_id = TARGET case, seq = the acked seq. */
typedef struct {
    uint16_t device_id;
    uint8_t seq;
    uint8_t ack_level; /* 1 or 2 */
    uint8_t eta_min;   /* 0..254, or TRATA_ETA_UNKNOWN */
    uint8_t instruction;
    uint8_t acked_type; /* 0..15 */
} trata_ack_t;

typedef struct {
    uint8_t type; /* trata_type_t; selects the union member */
    union {
        trata_victim_t victim; /* type 1, 2, 5, 6 */
        trata_profile_t profile; /* type 4 */
        trata_ack_t ack;         /* type 3 */
    } u;
} trata_packet_t;

/* CRC-8/SMBUS: poly 0x07, init 0x00, no reflection, no xorout. crc8("123456789") == 0xF4. */
uint8_t trata_crc8(const uint8_t *data, size_t len);

bool trata_is_victim_type(uint8_t type);

/* Encoders write exactly 16 bytes to out. On error, out is left untouched.
 * trata_encode_victim applies the spec 2.4 encoder rules (clamping, injured<=headcount, paired no-fix). */
trata_err_t trata_encode_victim(const trata_victim_t *v, uint8_t out[TRATA_PACKET_LEN]);
trata_err_t trata_encode_profile(const trata_profile_t *p, uint8_t out[TRATA_PACKET_LEN]);
trata_err_t trata_encode_ack(const trata_ack_t *a, uint8_t out[TRATA_PACKET_LEN]);

/* Validates length, CRC, version, type (then ack_level for ACK), in that order.
 * Out-of-range coordinates are NOT an error: check trata_location_valid().
 * Reserved bits/bytes are ignored. On error, out is left untouched. */
trata_err_t trata_decode(const uint8_t *buf, size_t len, trata_packet_t *out);

/* What the case does to phone packets: validate the frame (length/CRC/version/type),
 * then overwrite device_id + seq and recompute the CRC in place. */
trata_err_t trata_stamp(uint8_t *buf, size_t len, uint16_t device_id, uint8_t seq);

/* Serial-number arithmetic: true if (candidate - reference) mod 256 is in 1..127. */
bool trata_seq_is_newer(uint8_t candidate, uint8_t reference);

bool trata_location_valid(const trata_victim_t *v);

/* PROFILE med_flags -> the 3 SOS bits (TRATA_SOS_MED_*). */
uint8_t trata_med_bits_from_profile(uint16_t med_flags);

const char *trata_err_name(trata_err_t err);

#ifdef __cplusplus
}
#endif

#endif /* TRATA_PACKET_H */
