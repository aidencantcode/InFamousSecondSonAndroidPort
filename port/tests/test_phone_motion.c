/* Phone motion (iss_phone_motion.h) and the shared input page (iss_input_shm.h), without a device.
 * cc -std=gnu11 -Wall -Wextra -Werror -Iport/src port/tests/test_phone_motion.c -lm */
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include "iss_phone_motion.h"

static int failures;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)

static IssInputState held(float roll_deg) {
    IssInputState s;
    memset(&s, 0, sizeof(s));
    const float r = roll_deg / 57.29578f;
    s.gravity[0] = 9.81f * sinf(r);
    s.gravity[1] = 9.81f * cosf(r);
    s.motion_mode = ISS_MOTION_AUTO;
    return s;
}

static void side_detection(void) {
    IssPhoneMotion m = {0};
    IssInputState s = held(0);
    CHECK(iss_phone_motion_step(&m, &s, 0).side == 0);
    s = held(30);                     /* under the default 40-degree entry */
    CHECK(iss_phone_motion_step(&m, &s, 1000).side == 0);
    s = held(45);
    CHECK(iss_phone_motion_step(&m, &s, 2000).side == 1);
    s = held(30);                     /* hysteresis: still held above the 25-degree exit */
    CHECK(iss_phone_motion_step(&m, &s, 3000).side == 1);
    s = held(20);
    CHECK(iss_phone_motion_step(&m, &s, 4000).side == 0);
    s = held(-50);
    CHECK(iss_phone_motion_step(&m, &s, 5000).side == -1);
    /* Lying flat (gravity along z): the roll is undefined, the side does not change. */
    s = held(0); s.gravity[0] = 0.5f; s.gravity[1] = 0.5f; s.gravity[2] = 9.7f;
    CHECK(iss_phone_motion_step(&m, &s, 6000).side == -1);
    /* Custom thresholds and the swap option. */
    IssPhoneMotion n = {0};
    s = held(30); s.roll_enter_deg = 28; s.roll_exit_deg = 15; s.motion_options = ISS_MOTION_OPT_SWAP_SIDE;
    CHECK(iss_phone_motion_step(&n, &s, 0).side == -1);
}

static void shake_hold(void) {
    IssPhoneMotion m = {0};
    IssInputState s = held(0);
    s.shake_level = 0.6f;
    CHECK(iss_phone_motion_step(&m, &s, 1000000).shake == 1);
    s.shake_level = 0.f;
    CHECK(iss_phone_motion_step(&m, &s, 1100000).shake == 1);   /* within the 180 ms hold */
    CHECK(iss_phone_motion_step(&m, &s, 1200000).shake == 0);
    s.shake_level = 0.3f; s.shake_gain = 2.f;                     /* gain makes a softer shake count */
    CHECK(iss_phone_motion_step(&m, &s, 1300000).shake == 1);
}

static void aim(void) {
    IssPhoneMotion m = {0};
    IssInputState s = held(60);
    iss_phone_motion_step(&m, &s, 0);                            /* first sample: no delta */
    /* Turn right about gravity by 0.1 rad: the integral moves by -0.1 * up. */
    const float r = 60.f / 57.29578f;
    s.gyro_integral[0] -= 0.1 * sin(r);
    s.gyro_integral[1] -= 0.1 * cos(r);
    IssPhoneMotionStep o = iss_phone_motion_step(&m, &s, 1000);
    CHECK(o.side == 1 && fabsf(o.yaw - 0.1f) < 1e-4f && fabsf(o.pitch) < 1e-4f);
    s.motion_options = ISS_MOTION_OPT_INVERT_X;
    s.gyro_integral[0] -= 0.1 * sin(r);
    s.gyro_integral[1] -= 0.1 * cos(r);
    o = iss_phone_motion_step(&m, &s, 2000);
    CHECK(fabsf(o.yaw + 0.1f) < 1e-4f);
    /* A jump (reset integral) is ignored. */
    s.gyro_integral[0] += 5.0;
    o = iss_phone_motion_step(&m, &s, 3000);
    CHECK(o.yaw == 0.f && o.pitch == 0.f);
    /* Upright: no aim at all. */
    IssPhoneMotion u = {0};
    s = held(0);
    iss_phone_motion_step(&u, &s, 0);
    s.gyro_integral[1] = 0.2;
    o = iss_phone_motion_step(&u, &s, 1000);
    CHECK(o.side == 0 && o.yaw == 0.f);
}

static void shared_page(void) {
    unsigned char page[ISS_INPUT_SHM_SIZE];
    memset(page, 0, sizeof(page));
    const uint32_t magic = ISS_INPUT_SHM_MAGIC, version = ISS_INPUT_SHM_VERSION, seq = 7, buttons = 0x5;
    memcpy(page, &magic, 4); memcpy(page + 4, &version, 4); memcpy(page + 8, &seq, 4);
    memcpy(page + 24, &buttons, 4);
    page[28] = 200; page[33] = 255;
    const float gravity_y = 9.81f; memcpy(page + 68, &gravity_y, 4);
    uint32_t sum = iss_input_checksum(page);
    memcpy(page + 16, &sum, 4);
    IssInputState s;
    CHECK(iss_input_shm_read(page, 0, &s) == 1);
    CHECK(s.sequence == 7 && s.buttons == 5 && s.axes[0] == 200 && s.axes[5] == 255 && s.gravity[1] == 9.81f);
    CHECK(iss_input_shm_read(page, 7, &s) == 2);
    page[30] = 99;                                               /* torn: checksum no longer matches */
    CHECK(iss_input_shm_read(page, 0, &s) == 0);
    page[30] = 0;
    const uint32_t newer = 8; memcpy(page + 8, &newer, 4);      /* new sequence, old payload/checksum */
    CHECK(iss_input_shm_read(page, 7, &s) == 0);
    memcpy(page + 8, &seq, 4);
    const uint32_t other = 2; memcpy(page + 4, &other, 4);
    CHECK(iss_input_shm_read(page, 0, &s) == 0);
}

int main(void) {
    side_detection();
    shake_hold();
    aim();
    shared_page();
    if (failures) { printf("%d failure(s)\n", failures); return 1; }
    puts("phone motion: all checks passed");
    return 0;
}
