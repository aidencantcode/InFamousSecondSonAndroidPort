package ro.cobrabm.fexdroid;

import android.app.Activity;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.Surface;

/**
 * The device's gyroscope and accelerometer as the DualShock 4's motion sensors
 * (port/src/iss_phone_motion.h decides what the game sees).
 *
 * Runs on its own thread at the sensor's game rate. Each sample is turned into the landscape
 * screen frame (x right, y up along the screen, z toward the player, as a DS4 held upright),
 * gravity is low-passed, shake energy is measured from what remains, and the gyro is integrated
 * so the game loses no rotation between two pad polls.
 */
final class MotionSensors implements SensorEventListener {
    static final String PREF_MODE = "motion_mode", PREF_AIM = "motion_aim", PREF_SHAKE = "motion_shake",
            PREF_INVERT_X = "motion_invert_x", PREF_INVERT_Y = "motion_invert_y", PREF_SWAP = "motion_swap_side",
            PREF_ROLL = "motion_roll_deg";

    private final Activity activity;
    private final InputChannel channel;
    private final SensorManager manager;
    private final Sensor gyroscope, accelerometer;
    private HandlerThread thread;
    private boolean running;
    private int rotation;
    // Sensor state (sensor thread only)
    private final float[] gravity = new float[3], accel = new float[3], gyro = new float[3];
    private final double[] integral = new double[3];
    private boolean haveGravity;
    private long lastGyroNs, lastAccelNs;
    private float shakeEnergy;

    MotionSensors(Activity activity, InputChannel channel) {
        this.activity = activity;
        this.channel = channel;
        manager = (SensorManager) activity.getSystemService(Activity.SENSOR_SERVICE);
        gyroscope = manager == null ? null : manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        accelerometer = manager == null ? null : manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    }

    boolean available() { return gyroscope != null && accelerometer != null; }

    static int mode(SharedPreferences p) { return p.getInt(PREF_MODE, InputChannel.MOTION_AUTO); }

    /** Pushes the player's motion settings to the game (live). */
    void applySettings(SharedPreferences p) {
        int options = (p.getBoolean(PREF_INVERT_X, false) ? InputChannel.OPT_INVERT_X : 0)
                | (p.getBoolean(PREF_INVERT_Y, false) ? InputChannel.OPT_INVERT_Y : 0)
                | (p.getBoolean(PREF_SWAP, false) ? InputChannel.OPT_SWAP_SIDE : 0);
        float enter = p.getInt(PREF_ROLL, 40);
        channel.motionSettings(available() ? mode(p) : InputChannel.MOTION_OFF,
                p.getInt(PREF_AIM, 100) / 100f, p.getInt(PREF_SHAKE, 100) / 100f, options,
                enter, Math.max(5f, enter - 15f));
    }

    void start() {
        if (running || !available() || mode(activity.getSharedPreferences("iss", 0)) == InputChannel.MOTION_OFF) return;
        rotation = activity.getWindowManager().getDefaultDisplay().getRotation();
        thread = new HandlerThread("iss-motion", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        haveGravity = false; lastGyroNs = lastAccelNs = 0; shakeEnergy = 0f;
        // Game rate (~50-200 Hz depending on the device) is plenty for shake detection and aim;
        // the gyro integral keeps every rotation regardless.
        manager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME, handler);
        manager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME, handler);
        running = true;
    }

    void stop() {
        if (!running) return;
        manager.unregisterListener(this);
        thread.quitSafely();
        thread = null;
        running = false;
        channel.motionStopped();
    }

    /** The display turned (sensorLandscape): sensor axes are remapped to the new screen frame. */
    void displayRotated() { rotation = activity.getWindowManager().getDefaultDisplay().getRotation(); }

    private void toScreen(float[] v, float[] out) {
        switch (rotation) {
            case Surface.ROTATION_90: out[0] = -v[1]; out[1] = v[0]; break;
            case Surface.ROTATION_180: out[0] = -v[0]; out[1] = -v[1]; break;
            case Surface.ROTATION_270: out[0] = v[1]; out[1] = -v[0]; break;
            default: out[0] = v[0]; out[1] = v[1]; break;
        }
        out[2] = v[2];
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            toScreen(e.values, gyro);
            if (lastGyroNs != 0) {
                double dt = Math.min((e.timestamp - lastGyroNs) * 1e-9, 0.1);
                for (int i = 0; i < 3; ++i) integral[i] += gyro[i] * dt;
            }
            lastGyroNs = e.timestamp;
        } else {
            toScreen(e.values, accel);
            float dt = lastAccelNs != 0 ? Math.min((e.timestamp - lastAccelNs) * 1e-9f, 0.1f) : 0.02f;
            lastAccelNs = e.timestamp;
            if (!haveGravity) { System.arraycopy(accel, 0, gravity, 0, 3); haveGravity = true; }
            // Gravity: ~0.25 s low-pass. Shake: energy of the rest, ~0.15 s envelope.
            float a = dt / (0.25f + dt);
            float hp2 = 0f;
            for (int i = 0; i < 3; ++i) {
                gravity[i] += (accel[i] - gravity[i]) * a;
                float hp = accel[i] - gravity[i];
                hp2 += hp * hp;
            }
            float b = dt / (0.15f + dt);
            shakeEnergy += (hp2 - shakeEnergy) * b;
        }
        // RMS of the non-gravity acceleration: ~9 m/s^2 (a brisk wrist shake) reads as 0.6.
        float level = Math.min(1f, (float) Math.sqrt(shakeEnergy) / 15f);
        if (haveGravity) channel.motion(gravity, accel, gyro, level, integral, e.timestamp);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
