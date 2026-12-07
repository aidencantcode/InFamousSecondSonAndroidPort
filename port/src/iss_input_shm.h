/* Android input over shared memory (InFamousSecondSonAndroidPort).
 *
 * The Java launcher (InputChannel.java) maps the same 256-byte file and publishes the whole pad
 * state there: buttons, sticks, triggers, the touchpad finger, and the device's motion sensors.
 * It replaces the text state file (TLG_PAD_FILE), which the runtime could only re-read every
 * 20 ms after a stat() and a parse; this is a plain memory read, as often as the game polls.
 *
 * Layout (little endian; offsets in bytes; Java InputChannel.java must match):
 *    0 u32 magic 'ISS1'      4 u32 version       8 u32 sequence (bumped per publication)
 *   12 u32 reserved         16 u32 checksum (FNV-1a of bytes 20..ISS_INPUT_SHM_PAYLOAD_END,
 *                                  continued over the 4 sequence bytes)
 *   20 u32 flags            24 u32 buttons (ISS_INPUT_B_*)
 *   28 u8  lx ly rx ry l2 r2 (+2 pad)
 *   36 i32 touch x          40 i32 touch y      44 i32 touch id
 *   48 u32 motion mode (ISS_MOTION_*)            52 f32 aim sensitivity    56 f32 shake gain
 *   60 u32 motion options (ISS_MOTION_OPT_*)
 *   64 f32 gravity[3] (m/s^2, low-passed)        76 f32 accel[3] (m/s^2)
 *   88 f32 gyro[3] (rad/s)                       100 f32 shake level (0..1, at sensor rate)
 *  104 f32 roll enter degrees  108 f32 roll exit degrees
 *  112 f64 gyro integral[3] (rad, cumulative)    136 u64 sensor timestamp (ns)
 * Sensor vectors are in the landscape screen frame: x right, y up along the screen, z out of the
 * screen toward the player. That is the DualShock 4's frame (SDL) for a device held upright.
 *
 * Writers on another process cannot fence for us, so a torn read is caught by the checksum and
 * the last good snapshot is kept. */
#ifndef ISS_INPUT_SHM_H
#define ISS_INPUT_SHM_H
#include <stdint.h>
#include <string.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

enum { ISS_INPUT_SHM_SIZE = 256, ISS_INPUT_SHM_PAYLOAD_END = 144 };
#define ISS_INPUT_SHM_MAGIC 0x31535349u /* "ISS1" */
#define ISS_INPUT_SHM_VERSION 1u

enum {
    ISS_INPUT_F_MOBILE = 1u << 0, ISS_INPUT_F_SENSOR_MODE_SET = 1u << 1, ISS_INPUT_F_SENSOR_MODE = 1u << 2,
    ISS_INPUT_F_DPAD_SWIPE = 1u << 3, ISS_INPUT_F_MENU = 1u << 4, ISS_INPUT_F_AUTO = 1u << 5,
    ISS_INPUT_F_FINGER = 1u << 6, ISS_INPUT_F_MOTION_VALID = 1u << 7,
};
/* Bits 0..17 follow runtime_pad.c's ps_names[] order; 18 is both touchpad halves. */
enum { ISS_INPUT_B_NAMED = 18, ISS_INPUT_B_TOUCHPAD_BOTH = 18 };
enum { ISS_MOTION_OFF = 0, ISS_MOTION_AUTO = 1, ISS_MOTION_RAW = 2 };
enum { ISS_MOTION_OPT_INVERT_X = 1u << 0, ISS_MOTION_OPT_INVERT_Y = 1u << 1, ISS_MOTION_OPT_SWAP_SIDE = 1u << 2 };

typedef struct {
    uint32_t sequence, flags, buttons;
    uint8_t axes[6];
    int32_t tx, ty, tid;
    uint32_t motion_mode, motion_options;
    float aim_sensitivity, shake_gain, roll_enter_deg, roll_exit_deg;
    float gravity[3], accel[3], gyro[3], shake_level;
    double gyro_integral[3];
    uint64_t sensor_ns;
} IssInputState;

static inline uint32_t iss_input_fnv_more(uint32_t h, const unsigned char *p, size_t n) {
    for (size_t i = 0; i < n; ++i) { h ^= p[i]; h *= 16777619u; }
    return h;
}
static inline uint32_t iss_input_fnv(const unsigned char *p, size_t n) { return iss_input_fnv_more(2166136261u, p, n); }
/* The page's checksum: the payload, then the sequence, so a new sequence never pairs with an old
 * payload. `page` holds at least ISS_INPUT_SHM_PAYLOAD_END bytes. */
static inline uint32_t iss_input_checksum(const unsigned char *page) {
    return iss_input_fnv_more(iss_input_fnv(page + 20, ISS_INPUT_SHM_PAYLOAD_END - 20), page + 8, 4);
}
static inline uint32_t iss_input_u32(const unsigned char *p, size_t at) { uint32_t v; memcpy(&v, p + at, 4); return v; }
static inline float iss_input_f32(const unsigned char *p, size_t at) { float v; memcpy(&v, p + at, 4); return v; }

/* Maps `path` (created by the Java side). NULL when absent or invalid. */
static inline const volatile unsigned char *iss_input_shm_open(const char *path) {
    if (!path || !*path) return NULL;
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return NULL;
    void *map = mmap(NULL, ISS_INPUT_SHM_SIZE, PROT_READ, MAP_SHARED, fd, 0);
    close(fd);
    return map == MAP_FAILED ? NULL : (const volatile unsigned char *)map;
}

/* Copies a consistent snapshot into `out`; 0 (out untouched) when the page is torn, empty or of
 * another version, 1 when read, 2 when read and unchanged since `last_sequence`. */
static inline int iss_input_shm_read(const volatile unsigned char *shm, uint32_t last_sequence, IssInputState *out) {
    unsigned char b[ISS_INPUT_SHM_SIZE];
    for (int attempt = 0; attempt < 3; ++attempt) {
        for (size_t i = 0; i < ISS_INPUT_SHM_PAYLOAD_END; ++i) b[i] = shm[i];
        __atomic_thread_fence(__ATOMIC_ACQUIRE);
        if (iss_input_u32(b, 0) != ISS_INPUT_SHM_MAGIC || iss_input_u32(b, 4) != ISS_INPUT_SHM_VERSION) return 0;
        if (iss_input_u32(b, 16) != iss_input_checksum(b)) continue;
        const uint32_t sequence = iss_input_u32(b, 8);
        if (sequence == last_sequence) return 2;
        out->sequence = sequence;
        out->flags = iss_input_u32(b, 20);
        out->buttons = iss_input_u32(b, 24);
        memcpy(out->axes, b + 28, 6);
        memcpy(&out->tx, b + 36, 4); memcpy(&out->ty, b + 40, 4); memcpy(&out->tid, b + 44, 4);
        out->motion_mode = iss_input_u32(b, 48);
        out->aim_sensitivity = iss_input_f32(b, 52);
        out->shake_gain = iss_input_f32(b, 56);
        out->motion_options = iss_input_u32(b, 60);
        for (int i = 0; i < 3; ++i) {
            out->gravity[i] = iss_input_f32(b, 64 + 4 * i);
            out->accel[i] = iss_input_f32(b, 76 + 4 * i);
            out->gyro[i] = iss_input_f32(b, 88 + 4 * i);
            memcpy(&out->gyro_integral[i], b + 112 + 8 * i, 8);
        }
        out->shake_level = iss_input_f32(b, 100);
        out->roll_enter_deg = iss_input_f32(b, 104);
        out->roll_exit_deg = iss_input_f32(b, 108);
        memcpy(&out->sensor_ns, b + 136, 8);
        return 1;
    }
    return 0;
}
#endif
