/* DualShock 4 motion from the handheld's own sensors (InFamousSecondSonAndroidPort).
 *
 * On PS4 the player turns the controller on its side to hold the spray can, shakes it to rattle
 * the can, and points it to aim. A handheld cannot be turned a full 90 degrees without turning
 * its screen too, so:
 *   - side: rolling the device past `roll_enter_deg` (default 40) either way holds the can on
 *     that side; it is put down below `roll_exit_deg` (default 25). The game sees a full 90-degree
 *     turn, eased by sample_motion like the keyboard's T/G keys.
 *   - shake: the Java side measures shake energy at the sensor rate; a level over 0.5 (times the
 *     player's gain) rattles the can, held 180 ms so a wrist shake reads as continuous.
 *   - aim: while the can is held, the gyro's turn about gravity steers left/right and its turn
 *     about the screen's horizontal axis tips the can up/down (from the cumulative integral,
 *     so no rotation between two game polls is lost).
 * Pure functions on IssInputState: test_phone_motion.c drives them without a device. */
#ifndef ISS_PHONE_MOTION_H
#define ISS_PHONE_MOTION_H
#include <math.h>
#include <stdint.h>
#include "iss_input_shm.h"

typedef struct {
    int side;                 /* -1 left, 0 upright, 1 right */
    uint64_t shake_until_us;
    double last_integral[3];
    int have_integral;
} IssPhoneMotion;

typedef struct {
    int side, shake;
    float yaw, pitch;   /* radians this step: yaw > 0 turns right, pitch > 0 tips up */
    float roll_deg;     /* measured roll, for diagnostics */
} IssPhoneMotionStep;

static inline IssPhoneMotionStep iss_phone_motion_step(IssPhoneMotion *m, const IssInputState *s, uint64_t now_us) {
    IssPhoneMotionStep out = {0, 0, 0.f, 0.f, 0.f};
    const float gx = s->gravity[0], gy = s->gravity[1], gz = s->gravity[2];
    const float g = sqrtf(gx * gx + gy * gy + gz * gz);
    const float in_plane = sqrtf(gx * gx + gy * gy);
    const float enter = s->roll_enter_deg > 5.f && s->roll_enter_deg < 85.f ? s->roll_enter_deg : 40.f;
    float exit_deg = s->roll_exit_deg > 1.f && s->roll_exit_deg < enter ? s->roll_exit_deg : 25.f;
    if (exit_deg >= enter) exit_deg = enter * 0.6f;
    /* Roll about the screen normal; undefined while the device lies flat (gravity along z). */
    if (g > 4.f && in_plane > 0.35f * g) {
        float roll = atan2f(gx, gy) * 57.29578f;
        if (s->motion_options & ISS_MOTION_OPT_SWAP_SIDE) roll = -roll;
        out.roll_deg = roll;
        if (m->side == 0) {
            if (roll > enter) m->side = 1;
            else if (roll < -enter) m->side = -1;
        } else if (m->side * roll < exit_deg) {
            m->side = 0;
        }
    }
    out.side = m->side;
    /* Shake */
    const float gain = s->shake_gain > 0.f ? s->shake_gain : 1.f;
    if (s->shake_level * gain >= 0.5f) m->shake_until_us = now_us + 180000u;
    out.shake = now_us < m->shake_until_us;
    /* Aim from the gyro integral (rad), projected on gravity and the horizontal screen axis. */
    double d[3] = {0, 0, 0};
    if (m->have_integral)
        for (int i = 0; i < 3; ++i) d[i] = s->gyro_integral[i] - m->last_integral[i];
    for (int i = 0; i < 3; ++i) m->last_integral[i] = s->gyro_integral[i];
    m->have_integral = 1;
    if (m->side != 0 && g > 4.f) {
        const float ux = gx / g, uy = gy / g, uz = gz / g;
        /* Turning right is a negative rotation about "up" (right-handed frame). */
        float yaw = -(float)(d[0] * ux + d[1] * uy + d[2] * uz);
        /* Horizontal axis in the screen plane, perpendicular to up: (uy, -ux, 0). Rotation about it
         * that brings the top of the device toward the player tips the can up. */
        const float hn = sqrtf(uy * uy + ux * ux);
        float pitch = hn > 0.2f ? (float)((d[0] * uy - d[1] * ux) / hn) : 0.f;
        /* Discard jumps (a reset integral or a stalled game): at most ~0.5 rad per poll. */
        if (fabsf(yaw) > 0.5f) yaw = 0.f;
        if (fabsf(pitch) > 0.5f) pitch = 0.f;
        if (s->motion_options & ISS_MOTION_OPT_INVERT_X) yaw = -yaw;
        if (s->motion_options & ISS_MOTION_OPT_INVERT_Y) pitch = -pitch;
        out.yaw = yaw;
        out.pitch = pitch;
    }
    return out;
}
#endif
