package ro.cobrabm.fexdroid;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Shared-memory pad and motion state for the game process (port/src/iss_input_shm.h).
 * Replaces the text state file: the runtime reads this page each time the game polls the pad,
 * with no file system calls. Layout, flags and the FNV-1a checksum must match the C header.
 * Written from the UI thread (pad) and the sensor thread (motion): every publication holds the
 * object's lock, so the checksum always covers one consistent snapshot.
 */
final class InputChannel {
    static final int SIZE = 256, PAYLOAD_END = 144;
    static final int MAGIC = 0x31535349, VERSION = 1;
    static final int F_MOBILE = 1, F_SENSOR_MODE_SET = 1 << 1, F_SENSOR_MODE = 1 << 2, F_DPAD_SWIPE = 1 << 3,
            F_MENU = 1 << 4, F_AUTO = 1 << 5, F_FINGER = 1 << 6, F_MOTION_VALID = 1 << 7;
    static final int MOTION_OFF = 0, MOTION_AUTO = 1, MOTION_RAW = 2;
    static final int OPT_INVERT_X = 1, OPT_INVERT_Y = 1 << 1, OPT_SWAP_SIDE = 1 << 2;
    /** Bit order of runtime_pad.c's ps_names[0..17]; "touchpad_both" is bit 18. */
    static final String[] BUTTONS = {"cross", "circle", "square", "triangle", "l1", "r1", "l2", "r2", "l3", "r3",
            "options", "touchpad", "touchpad_left", "touchpad_right", "up", "down", "left", "right", "touchpad_both"};

    private final File file;
    private MappedByteBuffer page;
    private int sequence;
    // Pad
    private int flags, buttons, tx, ty, tid;
    private final byte[] axes = {(byte) 128, (byte) 128, (byte) 128, (byte) 128, 0, 0};
    // Motion
    private int motionMode = MOTION_AUTO, motionOptions;
    private float aimSensitivity = 1f, shakeGain = 1f, rollEnter = 40f, rollExit = 25f;
    private final float[] gravity = new float[3], accel = new float[3], gyro = new float[3];
    private float shakeLevel;
    private final double[] integral = new double[3];
    private long sensorNs;
    private boolean motionValid;

    InputChannel(File file) { this.file = file; }

    String path() { return file.getPath(); }

    synchronized boolean open() {
        try {
            file.getParentFile().mkdirs();
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.setLength(SIZE);
                page = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, SIZE);
            }
            page.order(ByteOrder.LITTLE_ENDIAN);
            page.putInt(0, MAGIC);
            page.putInt(4, VERSION);
            publish();
            return true;
        } catch (Exception e) {
            android.util.Log.e("InFamousSecondSon", "Input channel unavailable", e);
            page = null;
            return false;
        }
    }

    static int buttonBit(String name) {
        for (int i = 0; i < BUTTONS.length; ++i) if (BUTTONS[i].equals(name)) return 1 << i;
        return 0;
    }

    synchronized void pad(int flags, int buttons, int lx, int ly, int rx, int ry, int l2, int r2,
                          int touchX, int touchY, int touchId) {
        this.flags = flags; this.buttons = buttons;
        axes[0] = (byte) lx; axes[1] = (byte) ly; axes[2] = (byte) rx; axes[3] = (byte) ry;
        axes[4] = (byte) l2; axes[5] = (byte) r2;
        tx = touchX; ty = touchY; tid = touchId;
        publish();
    }

    synchronized void motionSettings(int mode, float sensitivity, float shake, int options, float enter, float exit) {
        motionMode = mode; aimSensitivity = sensitivity; shakeGain = shake; motionOptions = options;
        rollEnter = enter; rollExit = exit;
        publish();
    }

    synchronized void motion(float[] g, float[] a, float[] w, float shake, double[] gyroIntegral, long ns) {
        System.arraycopy(g, 0, gravity, 0, 3);
        System.arraycopy(a, 0, accel, 0, 3);
        System.arraycopy(w, 0, gyro, 0, 3);
        System.arraycopy(gyroIntegral, 0, integral, 0, 3);
        shakeLevel = shake; sensorNs = ns; motionValid = true;
        publish();
    }

    synchronized void motionStopped() { motionValid = false; shakeLevel = 0f; publish(); }

    private void publish() {
        MappedByteBuffer p = page;
        if (p == null) return;
        p.putInt(20, flags | (motionValid ? F_MOTION_VALID : 0));
        p.putInt(24, buttons);
        for (int i = 0; i < 6; ++i) p.put(28 + i, axes[i]);
        p.putInt(36, tx); p.putInt(40, ty); p.putInt(44, tid);
        p.putInt(48, motionMode);
        p.putFloat(52, aimSensitivity); p.putFloat(56, shakeGain);
        p.putInt(60, motionOptions);
        for (int i = 0; i < 3; ++i) {
            p.putFloat(64 + 4 * i, gravity[i]);
            p.putFloat(76 + 4 * i, accel[i]);
            p.putFloat(88 + 4 * i, gyro[i]);
            p.putDouble(112 + 8 * i, integral[i]);
        }
        p.putFloat(100, shakeLevel);
        p.putFloat(104, rollEnter); p.putFloat(108, rollExit);
        p.putLong(136, sensorNs);
        // Checksum: the payload, then the sequence (iss_input_checksum), written last.
        int seq = ++sequence;
        int h = 0x811c9dc5;
        for (int i = 20; i < PAYLOAD_END; ++i) { h ^= p.get(i) & 0xff; h *= 16777619; }
        for (int i = 0; i < 4; ++i) { h ^= (seq >>> (8 * i)) & 0xff; h *= 16777619; }
        p.putInt(8, seq);
        p.putInt(16, h);
    }
}
