/* Trata packet v1. See trata_packet.h and .plans/trata-v1-spec.md section 2. */
#include "trata_packet.h"

#include <string.h>

#define WIRE_COUNT_UNKNOWN 0x0Fu
#define WIRE_FLOOR_UNKNOWN (-16)
#define WIRE_ETA_UNKNOWN 0xFFu

uint8_t trata_crc8(const uint8_t *data, size_t len) {
    uint8_t crc = 0;
    for (size_t i = 0; i < len; i++) {
        crc ^= data[i];
        for (int bit = 0; bit < 8; bit++) {
            crc = (crc & 0x80u) ? (uint8_t)(((unsigned)crc << 1) ^ 0x07u) : (uint8_t)((unsigned)crc << 1);
        }
    }
    return crc;
}

bool trata_is_victim_type(uint8_t type) {
    return type == TRATA_TYPE_SOS || type == TRATA_TYPE_BEACON || type == TRATA_TYPE_SOS_CONFIRMED ||
           type == TRATA_TYPE_CANCEL;
}

static bool is_known_type(uint8_t type) { return type >= TRATA_TYPE_SOS && type <= TRATA_TYPE_CANCEL; }

/* --- big-endian helpers (no memcpy of multi-byte ints: endianness-independent) --- */

static void put_u16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v >> 8);
    p[1] = (uint8_t)v;
}

static void put_i32(uint8_t *p, int32_t v) {
    uint32_t u = (uint32_t)v;
    p[0] = (uint8_t)(u >> 24);
    p[1] = (uint8_t)(u >> 16);
    p[2] = (uint8_t)(u >> 8);
    p[3] = (uint8_t)u;
}

static uint16_t get_u16(const uint8_t *p) { return (uint16_t)(((uint16_t)p[0] << 8) | p[1]); }

static int32_t get_i32(const uint8_t *p) {
    uint32_t u = ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | (uint32_t)p[3];
    /* portable two's-complement conversion (no implementation-defined cast of large uint32) */
    if (u <= (uint32_t)INT32_MAX) return (int32_t)u;
    return (int32_t)(u - 0x80000000u) - INT32_MAX - 1;
}

static void put_header(uint8_t *b, uint8_t type, uint16_t device_id, uint8_t seq) {
    b[0] = (uint8_t)(((unsigned)TRATA_VERSION << 4) | ((unsigned)type & 0x0Fu));
    put_u16(&b[1], device_id);
    b[3] = seq;
}

static void seal(uint8_t *b) { b[15] = trata_crc8(b, 15); }

/* --- encode --- */

static uint8_t clamp_count(uint8_t v) {
    if (v == TRATA_COUNT_UNKNOWN) return TRATA_COUNT_UNKNOWN;
    return v > 14 ? 14 : v;
}

trata_err_t trata_encode_victim(const trata_victim_t *v, uint8_t out[TRATA_PACKET_LEN]) {
    if (!trata_is_victim_type(v->type)) return TRATA_ERR_TYPE;
    if (v->crisis > 15 || v->urgency > 3) return TRATA_ERR_FIELD;

    int32_t lat = v->lat_e7, lon = v->lon_e7;
    if (lat == TRATA_LATLON_NONE || lon == TRATA_LATLON_NONE) {
        lat = lon = TRATA_LATLON_NONE;
    } else if (lat < -TRATA_LAT_MAX || lat > TRATA_LAT_MAX || lon < -TRATA_LON_MAX || lon > TRATA_LON_MAX) {
        return TRATA_ERR_FIELD;
    }

    uint8_t hc = clamp_count(v->headcount);
    uint8_t inj = clamp_count(v->injured);
    if (hc != TRATA_COUNT_UNKNOWN && inj != TRATA_COUNT_UNKNOWN && inj > hc) hc = inj;
    uint8_t hc_wire = hc == TRATA_COUNT_UNKNOWN ? WIRE_COUNT_UNKNOWN : hc;
    uint8_t inj_wire = inj == TRATA_COUNT_UNKNOWN ? WIRE_COUNT_UNKNOWN : inj;

    int floor_wire;
    if (v->floor == TRATA_FLOOR_UNKNOWN) {
        floor_wire = WIRE_FLOOR_UNKNOWN;
    } else {
        floor_wire = v->floor < -15 ? -15 : (v->floor > 15 ? 15 : v->floor);
    }

    uint8_t b[TRATA_PACKET_LEN];
    put_header(b, v->type, v->device_id, v->seq);
    put_i32(&b[4], lat);
    put_i32(&b[8], lon);
    b[12] = (uint8_t)(((unsigned)v->crisis << 4) | ((unsigned)v->urgency << 2) | ((v->phone_alive ? 1u : 0u) << 1) |
                      (v->signs_of_life ? 1u : 0u));
    b[13] = (uint8_t)(((unsigned)hc_wire << 4) | (unsigned)inj_wire);
    b[14] = (uint8_t)((((unsigned)floor_wire & 0x1Fu) << 3) | ((v->med_insulin ? 1u : 0u) << 2) |
                      ((v->med_cannot_walk ? 1u : 0u) << 1) | (v->med_severe_allergy ? 1u : 0u));
    seal(b);
    memcpy(out, b, TRATA_PACKET_LEN);
    return TRATA_OK;
}

trata_err_t trata_encode_profile(const trata_profile_t *p, uint8_t out[TRATA_PACKET_LEN]) {
    if (p->blood_group > 15 || p->age_band > 15) return TRATA_ERR_FIELD;
    uint8_t b[TRATA_PACKET_LEN] = {0};
    put_header(b, TRATA_TYPE_PROFILE, p->device_id, p->seq);
    b[4] = (uint8_t)(((unsigned)p->blood_group << 4) | (unsigned)p->age_band);
    put_u16(&b[5], p->med_flags);
    b[7] = p->allergen;
    seal(b);
    memcpy(out, b, TRATA_PACKET_LEN);
    return TRATA_OK;
}

trata_err_t trata_encode_ack(const trata_ack_t *a, uint8_t out[TRATA_PACKET_LEN]) {
    if (a->ack_level != TRATA_ACK_RECEIVED && a->ack_level != TRATA_ACK_RESCUE) return TRATA_ERR_FIELD;
    if (a->acked_type > 15) return TRATA_ERR_FIELD;
    uint8_t b[TRATA_PACKET_LEN] = {0};
    put_header(b, TRATA_TYPE_ACK, a->device_id, a->seq);
    b[4] = a->ack_level;
    b[5] = a->eta_min; /* TRATA_ETA_UNKNOWN == wire 0xFF */
    b[6] = a->instruction;
    b[7] = a->acked_type;
    seal(b);
    memcpy(out, b, TRATA_PACKET_LEN);
    return TRATA_OK;
}

/* --- decode --- */

static trata_err_t check_frame(const uint8_t *buf, size_t len) {
    if (buf == NULL || len != TRATA_PACKET_LEN) return TRATA_ERR_LENGTH;
    if (trata_crc8(buf, 15) != buf[15]) return TRATA_ERR_CRC;
    if ((buf[0] >> 4) != TRATA_VERSION) return TRATA_ERR_VERSION;
    if (!is_known_type(buf[0] & 0x0Fu)) return TRATA_ERR_TYPE;
    return TRATA_OK;
}

trata_err_t trata_decode(const uint8_t *buf, size_t len, trata_packet_t *out) {
    trata_err_t err = check_frame(buf, len);
    if (err != TRATA_OK) return err;

    trata_packet_t p;
    memset(&p, 0, sizeof p);
    p.type = buf[0] & 0x0Fu;
    uint16_t device_id = get_u16(&buf[1]);
    uint8_t seq = buf[3];

    if (trata_is_victim_type(p.type)) {
        trata_victim_t *v = &p.u.victim;
        v->type = p.type;
        v->device_id = device_id;
        v->seq = seq;
        v->lat_e7 = get_i32(&buf[4]);
        v->lon_e7 = get_i32(&buf[8]);
        if (v->lat_e7 == TRATA_LATLON_NONE || v->lon_e7 == TRATA_LATLON_NONE) {
            v->lat_e7 = v->lon_e7 = TRATA_LATLON_NONE;
        }
        v->crisis = buf[12] >> 4;
        v->urgency = (buf[12] >> 2) & 0x3u;
        v->phone_alive = (buf[12] & 0x2u) != 0;
        v->signs_of_life = (buf[12] & 0x1u) != 0;
        uint8_t hc = buf[13] >> 4, inj = buf[13] & 0x0Fu;
        v->headcount = hc == WIRE_COUNT_UNKNOWN ? TRATA_COUNT_UNKNOWN : hc;
        v->injured = inj == WIRE_COUNT_UNKNOWN ? TRATA_COUNT_UNKNOWN : inj;
        int floor = buf[14] >> 3;
        if (floor & 0x10) floor -= 32;
        v->floor = floor == WIRE_FLOOR_UNKNOWN ? TRATA_FLOOR_UNKNOWN : (int8_t)floor;
        v->med_insulin = (buf[14] & 0x4u) != 0;
        v->med_cannot_walk = (buf[14] & 0x2u) != 0;
        v->med_severe_allergy = (buf[14] & 0x1u) != 0;
    } else if (p.type == TRATA_TYPE_PROFILE) {
        trata_profile_t *pr = &p.u.profile;
        pr->device_id = device_id;
        pr->seq = seq;
        pr->blood_group = buf[4] >> 4;
        pr->age_band = buf[4] & 0x0Fu;
        pr->med_flags = get_u16(&buf[5]);
        pr->allergen = buf[7];
    } else { /* ACK */
        if (buf[4] != TRATA_ACK_RECEIVED && buf[4] != TRATA_ACK_RESCUE) return TRATA_ERR_FIELD;
        trata_ack_t *a = &p.u.ack;
        a->device_id = device_id;
        a->seq = seq;
        a->ack_level = buf[4];
        a->eta_min = buf[5];
        a->instruction = buf[6];
        a->acked_type = buf[7];
    }
    *out = p;
    return TRATA_OK;
}

trata_err_t trata_stamp(uint8_t *buf, size_t len, uint16_t device_id, uint8_t seq) {
    trata_err_t err = check_frame(buf, len);
    if (err != TRATA_OK) return err;
    put_u16(&buf[1], device_id);
    buf[3] = seq;
    seal(buf);
    return TRATA_OK;
}

bool trata_seq_is_newer(uint8_t candidate, uint8_t reference) {
    uint8_t d = (uint8_t)(candidate - reference);
    return d >= 1 && d <= 127;
}

bool trata_location_valid(const trata_victim_t *v) {
    return v->lat_e7 != TRATA_LATLON_NONE && v->lon_e7 != TRATA_LATLON_NONE && v->lat_e7 >= -TRATA_LAT_MAX &&
           v->lat_e7 <= TRATA_LAT_MAX && v->lon_e7 >= -TRATA_LON_MAX && v->lon_e7 <= TRATA_LON_MAX;
}

uint8_t trata_med_bits_from_profile(uint16_t med_flags) {
    uint8_t bits = 0;
    if (med_flags & (TRATA_MED_DIABETIC | TRATA_MED_INSULIN_DEPENDENT)) bits |= TRATA_SOS_MED_INSULIN;
    if (med_flags & TRATA_MED_CANNOT_WALK) bits |= TRATA_SOS_MED_CANNOT_WALK;
    if (med_flags & TRATA_MED_SEVERE_ALLERGY) bits |= TRATA_SOS_MED_SEVERE_ALLERGY;
    return bits;
}

const char *trata_err_name(trata_err_t err) {
    switch (err) {
    case TRATA_OK: return "OK";
    case TRATA_ERR_LENGTH: return "LENGTH";
    case TRATA_ERR_CRC: return "CRC";
    case TRATA_ERR_VERSION: return "VERSION";
    case TRATA_ERR_TYPE: return "TYPE";
    case TRATA_ERR_FIELD: return "FIELD";
    }
    return "?";
}
