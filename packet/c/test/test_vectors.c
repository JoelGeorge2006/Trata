/* Runs packet/vectors/v1.json (compiled in as vectors.h) against the C library.
 * Build and run: make -C packet test-c */
#include <stdio.h>
#include <string.h>

#include "../trata_packet.h"
#include "vectors.h"

static int failures = 0;
static int checks = 0;

#define CHECK(cond, ...)                                                                                     \
    do {                                                                                                     \
        checks++;                                                                                            \
        if (!(cond)) {                                                                                       \
            failures++;                                                                                      \
            printf("FAIL %s:%d: ", __FILE__, __LINE__);                                                      \
            printf(__VA_ARGS__);                                                                             \
            printf("\n");                                                                                    \
        }                                                                                                    \
    } while (0)

static void hex(const uint8_t *b, size_t n, char *out) {
    for (size_t i = 0; i < n; i++) snprintf(out + 2 * i, 3, "%02X", b[i]);
    out[2 * n] = 0;
}

static trata_err_t encode_any(const trata_packet_t *p, uint8_t out[16]) {
    if (trata_is_victim_type(p->type)) return trata_encode_victim(&p->u.victim, out);
    if (p->type == TRATA_TYPE_PROFILE) return trata_encode_profile(&p->u.profile, out);
    if (p->type == TRATA_TYPE_ACK) return trata_encode_ack(&p->u.ack, out);
    return TRATA_ERR_TYPE;
}

/* Field-by-field equality (never memcmp structs: padding bytes are unspecified). */
static bool packet_eq(const trata_packet_t *a, const trata_packet_t *b) {
    if (a->type != b->type) return false;
    if (trata_is_victim_type(a->type)) {
        const trata_victim_t *x = &a->u.victim, *y = &b->u.victim;
        return x->type == y->type && x->device_id == y->device_id && x->seq == y->seq && x->lat_e7 == y->lat_e7 &&
               x->lon_e7 == y->lon_e7 && x->crisis == y->crisis && x->urgency == y->urgency &&
               x->phone_alive == y->phone_alive && x->signs_of_life == y->signs_of_life &&
               x->headcount == y->headcount && x->injured == y->injured && x->floor == y->floor &&
               x->med_insulin == y->med_insulin && x->med_cannot_walk == y->med_cannot_walk &&
               x->med_severe_allergy == y->med_severe_allergy;
    }
    if (a->type == TRATA_TYPE_PROFILE) {
        const trata_profile_t *x = &a->u.profile, *y = &b->u.profile;
        return x->device_id == y->device_id && x->seq == y->seq && x->blood_group == y->blood_group &&
               x->age_band == y->age_band && x->med_flags == y->med_flags && x->allergen == y->allergen;
    }
    const trata_ack_t *x = &a->u.ack, *y = &b->u.ack;
    return x->device_id == y->device_id && x->seq == y->seq && x->ack_level == y->ack_level &&
           x->eta_min == y->eta_min && x->instruction == y->instruction && x->acked_type == y->acked_type;
}

static void test_crc(void) {
    CHECK(trata_crc8((const uint8_t *)CRC_CHECK_INPUT, strlen(CRC_CHECK_INPUT)) == CRC_CHECK_VALUE, "crc check value");
}

static void test_valid(void) {
    for (size_t i = 0; i < N_OF(VALID); i++) {
        const valid_vec_t *v = &VALID[i];
        uint8_t out[16];
        char got[33], want[33];
        trata_err_t err = encode_any(&v->packet, out);
        hex(out, 16, got);
        hex(v->bytes, 16, want);
        CHECK(err == TRATA_OK && memcmp(out, v->bytes, 16) == 0, "valid/%s encode: err=%s got %s want %s", v->name,
              trata_err_name(err), got, want);
        trata_packet_t p;
        err = trata_decode(v->bytes, 16, &p);
        CHECK(err == TRATA_OK && packet_eq(&p, &v->packet), "valid/%s decode: err=%s", v->name, trata_err_name(err));
    }
}

static void test_decode_only(void) {
    for (size_t i = 0; i < N_OF(DECODE_ONLY); i++) {
        const decode_only_vec_t *v = &DECODE_ONLY[i];
        trata_packet_t p;
        trata_err_t err = trata_decode(v->bytes, 16, &p);
        CHECK(err == TRATA_OK && packet_eq(&p, &v->packet), "decode_only/%s: err=%s", v->name, trata_err_name(err));
        if (v->location_valid >= 0 && err == TRATA_OK) {
            CHECK(trata_location_valid(&p.u.victim) == (v->location_valid == 1), "decode_only/%s location_valid",
                  v->name);
        }
    }
}

static void test_decode_invalid(void) {
    for (size_t i = 0; i < N_OF(DECODE_INVALID); i++) {
        const decode_invalid_vec_t *v = &DECODE_INVALID[i];
        trata_packet_t p;
        memset(&p, 0xA5, sizeof p);
        trata_packet_t before = p;
        trata_err_t err = trata_decode(v->bytes, v->len, &p);
        CHECK(err == v->error, "decode_invalid/%s: got %s want %s", v->name, trata_err_name(err),
              trata_err_name(v->error));
        CHECK(memcmp(&p, &before, sizeof p) == 0, "decode_invalid/%s: output modified on error", v->name);
    }
    trata_packet_t p;
    CHECK(trata_decode(NULL, 16, &p) == TRATA_ERR_LENGTH, "NULL buffer -> LENGTH");
}

static void test_encode_normalize(void) {
    for (size_t i = 0; i < N_OF(ENCODE_NORMALIZE); i++) {
        const encode_normalize_vec_t *v = &ENCODE_NORMALIZE[i];
        uint8_t out[16];
        char got[33], want[33];
        trata_err_t err = encode_any(&v->input, out);
        hex(out, 16, got);
        hex(v->bytes, 16, want);
        CHECK(err == TRATA_OK && memcmp(out, v->bytes, 16) == 0, "encode_normalize/%s: err=%s got %s want %s",
              v->name, trata_err_name(err), got, want);
        trata_packet_t p;
        err = trata_decode(v->bytes, 16, &p);
        CHECK(err == TRATA_OK && packet_eq(&p, &v->normalized), "encode_normalize/%s decode", v->name);
    }
}

static void test_encode_invalid(void) {
    for (size_t i = 0; i < N_OF(ENCODE_INVALID); i++) {
        const encode_invalid_vec_t *v = &ENCODE_INVALID[i];
        uint8_t out[16], before[16];
        memset(out, 0x5A, 16);
        memcpy(before, out, 16);
        trata_err_t err = encode_any(&v->input, out);
        CHECK(err == v->error, "encode_invalid/%s: got %s want %s", v->name, trata_err_name(err),
              trata_err_name(v->error));
        CHECK(memcmp(out, before, 16) == 0, "encode_invalid/%s: output modified on error", v->name);
    }
    /* C-specific: a victim struct carrying a non-victim type */
    trata_victim_t v;
    memset(&v, 0, sizeof v);
    v.type = TRATA_TYPE_ACK;
    uint8_t out[16];
    CHECK(trata_encode_victim(&v, out) == TRATA_ERR_TYPE, "victim with ACK type -> TYPE");
}

static void test_stamp(void) {
    for (size_t i = 0; i < N_OF(STAMP); i++) {
        const stamp_vec_t *v = &STAMP[i];
        uint8_t buf[16], before[16];
        memcpy(buf, v->input, 16);
        memcpy(before, buf, 16);
        trata_err_t err = trata_stamp(buf, v->input_len, v->device_id, v->seq);
        CHECK(err == v->error, "stamp/%s: got %s want %s", v->name, trata_err_name(err), trata_err_name(v->error));
        if (v->error == TRATA_OK) {
            CHECK(memcmp(buf, v->expected, 16) == 0, "stamp/%s bytes", v->name);
        } else {
            CHECK(memcmp(buf, before, 16) == 0, "stamp/%s: buffer modified on error", v->name);
        }
    }
}

static void test_seq(void) {
    for (size_t i = 0; i < N_OF(SEQ_IS_NEWER); i++) {
        const seq_vec_t *v = &SEQ_IS_NEWER[i];
        CHECK(trata_seq_is_newer(v->candidate, v->reference) == v->expected, "seq_is_newer(%u, %u)", v->candidate,
              v->reference);
    }
}

static void test_med_bits(void) {
    for (size_t i = 0; i < N_OF(MED_BITS); i++) {
        CHECK(trata_med_bits_from_profile(MED_BITS[i].flags) == MED_BITS[i].bits, "med_bits(0x%04X)",
              MED_BITS[i].flags);
    }
}

/* Every value of bytes 12-14 must survive decode -> encode (except where the
 * injured>headcount raise rule legitimately rewrites byte 13). */
static void test_exhaustive_victim_bytes(void) {
    for (int idx = 12; idx <= 14; idx++) {
        for (int value = 0; value < 256; value++) {
            uint8_t buf[16];
            memcpy(buf, VALID[0].bytes, 16);
            buf[idx] = (uint8_t)value;
            buf[15] = trata_crc8(buf, 15);
            trata_packet_t p;
            if (trata_decode(buf, 16, &p) != TRATA_OK) {
                CHECK(0, "exhaustive byte %d value 0x%02X: decode failed", idx, value);
                continue;
            }
            const trata_victim_t *v = &p.u.victim;
            if (idx == 13 && v->headcount != TRATA_COUNT_UNKNOWN && v->injured != TRATA_COUNT_UNKNOWN &&
                v->injured > v->headcount)
                continue;
            uint8_t out[16];
            CHECK(trata_encode_victim(v, out) == TRATA_OK && memcmp(out, buf, 16) == 0,
                  "exhaustive byte %d value 0x%02X", idx, value);
        }
    }
}

int main(void) {
    test_crc();
    test_valid();
    test_decode_only();
    test_decode_invalid();
    test_encode_normalize();
    test_encode_invalid();
    test_stamp();
    test_seq();
    test_med_bits();
    test_exhaustive_victim_bytes();
    printf("%s: %d checks, %d failures\n", failures ? "FAILED" : "OK", checks, failures);
    return failures ? 1 : 0;
}
