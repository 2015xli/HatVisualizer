package com.example.hatviz;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import com.google.android.things.pio.Gpio;
import com.google.android.things.pio.GpioCallback;
import com.google.android.things.pio.PeripheralManager;
import com.google.android.things.pio.SpiDevice;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class VisualizerService extends Service {
    private static final String TAG = "HatViz";
    private static final String SPI_BUS = "SPI3.1";   // Rainbow HAT LEDs on PICO i.MX7D
    private static final boolean FLIP = false;        // set true if bass is on the wrong side
    private static final int LEDS = 7;
    // Band edges in Hz: 7 bands need 8 edges
    private static final int[] EDGES = {40, 100, 250, 600, 1500, 3500, 8000, 18000};
    private static final int[][] COLORS = {   // R, G, B
            {255, 0, 0}, {255, 90, 0}, {255, 200, 0}, {0, 255, 0},
            {0, 180, 255}, {0, 0, 255}, {160, 0, 255}};

    private SpiDevice spi;
    private Visualizer visualizer;
    private final float[] level = new float[LEDS];
    private float peak = 20f;
    private long lastLog;

    private static final String AIRPLAY = "io.github.jqssun.airplay";
    private static final String[] BUTTONS = {"GPIO6_IO14", "GPIO6_IO15", "GPIO2_IO07"}; // A, B, C
    private static final String[] SMALL_LEDS = {"GPIO2_IO02", "GPIO2_IO00", "GPIO2_IO05"};
    private static final float[] DIM = {0.15f, 0.4f, 1.0f, 0f};   // last one = LEDs off

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Gpio> pins = new ArrayList<>();
    private HatDisplay display;
    private SharedPreferences prefs;
    private int style;          // A: 0 spectrum, 1 volume meter, 2 color pulse
    private int dim;            // B: index into DIM
    private boolean clockOnly;  // C
    private long lastSound;
    private String scrollText = "";
    private int scrollPos;
    private String notice = "";
    private long noticeUntil;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateDisplay();
            handler.postDelayed(this, 300);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(
                new NotificationChannel("viz", "Visualizer", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, "viz")
                .setContentTitle("Hat Visualizer")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build());
        prefs = getSharedPreferences("hat", MODE_PRIVATE);
        style = prefs.getInt("style", 0);
        dim = prefs.getInt("dim", 0);
        clockOnly = prefs.getBoolean("clock", false);
        setUpExtras();
        try {
            PeripheralManager pm = PeripheralManager.getInstance();
            Log.i(TAG, "SPI buses: " + pm.getSpiBusList());
            spi = pm.openSpiDevice(SPI_BUS);
            spi.setMode(SpiDevice.MODE2);
            spi.setFrequency(1_000_000);
            spi.setBitsPerWord(8);
            show();

            visualizer = new Visualizer(0);   // 0 = the system's output mix
            visualizer.setCaptureSize(Visualizer.getCaptureSizeRange()[1]);
            visualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer v, byte[] wave, int rate) { }

                @Override
                public void onFftDataCapture(Visualizer v, byte[] fft, int rate) {
                    update(fft, rate / 1000);   // rate arrives in milliHertz
                }
            }, Visualizer.getMaxCaptureRate(), false, true);
            visualizer.setEnabled(true);
            Log.i(TAG, "Visualizer running");
        } catch (Exception e) {
            Log.e(TAG, "Start failed", e);
            stopSelf();
        }
    }

    private void update(byte[] fft, int sampleRate) {
        int n = fft.length;
        float[] now = new float[LEDS];
        float max = 0;
        for (int b = 0; b < LEDS; b++) {
            int from = Math.max(1, EDGES[b] * n / sampleRate);
            int to = Math.min(n / 2, Math.max(from + 1, EDGES[b + 1] * n / sampleRate));
            for (int k = from; k < to; k++) {
                now[b] = Math.max(now[b], (float) Math.hypot(fft[2 * k], fft[2 * k + 1]));
            }
            max = Math.max(max, now[b]);
        }
        peak = Math.max(20f, Math.max(max, peak * 0.99f));   // automatic gain
        for (int b = 0; b < LEDS; b++) {
            level[b] = Math.max(now[b] / peak, level[b] * 0.8f);   // fast rise, slow fall
        }
        if (System.currentTimeMillis() - lastLog > 1000) {
            lastLog = System.currentTimeMillis();
            Log.i(TAG, "loudest=" + (int) max);
        }
        if (max > 3) lastSound = System.currentTimeMillis();
        show();
    }

    private void show() {
        // APA102: 4 zero bytes, then [brightness, B, G, R] per LED, then an end frame
        byte[] out = new byte[4 + LEDS * 4 + 4];
        float average = 0;
        for (float l : level) average += l / LEDS;
        for (int i = 0; i < LEDS; i++) {
            int b = FLIP ? LEDS - 1 - i : i;
            int[] color = COLORS[b];
            float v = level[b] * level[b];
            if (style == 1) {               // volume meter: more LEDs when louder
                v = average * LEDS * 1.3f > b ? 1f : 0f;
            } else if (style == 2) {        // one slowly changing color, pulsing
                float hue = (System.currentTimeMillis() / 50f) % 360;
                int c = Color.HSVToColor(new float[]{hue, 1f, 1f});
                color = new int[]{Color.red(c), Color.green(c), Color.blue(c)};
                v = average * average;
            }
            v *= DIM[dim];
            int o = 4 + i * 4;
            out[o] = (byte) (0xE0 | 1);     // lowest global brightness step
            out[o + 1] = (byte) (color[2] * v);
            out[o + 2] = (byte) (color[1] * v);
            out[o + 3] = (byte) (color[0] * v);
        }
        for (int i = out.length - 4; i < out.length; i++) out[i] = (byte) 0xFF;
        try {
            spi.write(out, out.length);
        } catch (Exception e) {
            Log.e(TAG, "LED write failed", e);
        }
    }

    /** Display and buttons. A failure here is logged and leaves the visualizer running. */
    private void setUpExtras() {
        PeripheralManager pm = PeripheralManager.getInstance();
        try {
            display = new HatDisplay();
        } catch (IOException e) {
            Log.e(TAG, "Display failed", e);
        }
        for (int i = 0; i < BUTTONS.length; i++) {
            final int button = i;
            try {
                Gpio pin = pm.openGpio(BUTTONS[i]);
                pins.add(pin);
                pin.setDirection(Gpio.DIRECTION_IN);
                pin.setActiveType(Gpio.ACTIVE_LOW);
                pin.setEdgeTriggerType(Gpio.EDGE_BOTH);
                pin.registerGpioCallback(new GpioCallback() {
                    @Override
                    public boolean onGpioEdge(Gpio gpio) {
                        try {
                            if (gpio.getValue()) press(button);   // true = touched
                        } catch (IOException e) {
                            Log.e(TAG, "Button read failed", e);
                        }
                        return true;
                    }
                });
            } catch (IOException e) {
                Log.e(TAG, "Button " + BUTTONS[i] + " failed", e);
            }
        }
        for (String name : SMALL_LEDS) {   // keep the little red/green/blue LEDs off
            try {
                Gpio led = pm.openGpio(name);
                pins.add(led);
                led.setDirection(Gpio.DIRECTION_OUT_INITIALLY_LOW);
            } catch (IOException e) {
                Log.e(TAG, "LED " + name + " failed", e);
            }
        }
        handler.post(tick);
    }

    private void press(int button) {
        if (button == 0) {
            style = (style + 1) % 3;
            notice = "STY" + (style + 1);
        } else if (button == 1) {
            dim = (dim + 1) % DIM.length;
            notice = DIM[dim] == 0 ? "OFF" : "DIM" + (dim + 1);
        } else {
            clockOnly = !clockOnly;
            notice = clockOnly ? "CLOK" : "AUTO";
        }
        noticeUntil = System.currentTimeMillis() + 1000;
        prefs.edit().putInt("style", style).putInt("dim", dim)
                .putBoolean("clock", clockOnly).apply();
    }

    private void updateDisplay() {
        if (display == null) return;
        long now = System.currentTimeMillis();
        try {
            if (now < noticeUntil) {
                display.show(notice, -1);
                return;
            }
            String track = (!clockOnly && now - lastSound < 5000) ? trackName() : null;
            if (track == null) {
                String time = new SimpleDateFormat("hhmm", Locale.US).format(new Date(now));
                if (time.charAt(0) == '0') time = " " + time.substring(1);
                display.show(time, (now / 1000) % 2 == 0 ? 1 : -1);
                return;
            }
            String text = "    " + HatDisplay.clean(track);
            if (!text.equals(scrollText)) {
                scrollText = text;
                scrollPos = 0;
            }
            display.show(scrollText.substring(scrollPos), -1);
            scrollPos = (scrollPos + 1) % scrollText.length();
        } catch (IOException e) {
            Log.e(TAG, "Display write failed", e);
        }
    }

    private String trackName() {
        try {
            MediaSessionManager sessions =
                    (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            for (MediaController c : sessions.getActiveSessions(
                    new ComponentName(this, TrackListener.class))) {
                MediaMetadata data = c.getMetadata();
                if (!AIRPLAY.equals(c.getPackageName()) || data == null) continue;
                String title = data.getString(MediaMetadata.METADATA_KEY_TITLE);
                String artist = data.getString(MediaMetadata.METADATA_KEY_ARTIST);
                if (title != null) return artist == null ? title : artist + " - " + title;
            }
        } catch (SecurityException e) {
            // Track access not enabled yet: the clock is shown instead.
        }
        return null;
    }

    private void launchAirPlay() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(AIRPLAY);
        if (launch != null) {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else {
            Log.e(TAG, "AirPlay Server is not installed");
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("boot", false)) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    launchAirPlay();
                }
            }, 15000);   // give the network time to come up
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (visualizer != null) visualizer.release();
        if (display != null) display.close();
        for (Gpio pin : pins) {
            try { pin.close(); } catch (IOException ignored) { }
        }
        if (spi != null) {
            java.util.Arrays.fill(level, 0);
            show();
            try { spi.close(); } catch (Exception ignored) { }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
