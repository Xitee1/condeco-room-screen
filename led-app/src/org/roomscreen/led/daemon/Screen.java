package org.roomscreen.led.daemon;

import android.os.IBinder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Switches the display off and on.
 *
 * The Condeco firmware emptied PowerManagerService$BinderService.goToSleep (it only
 * checks the event time and returns), so the power key, KEYCODE_SLEEP and apps
 * cannot put Android to sleep. The screen timeout inside the power manager still
 * works, but is not used here. The shell holds ACCESS_SURFACE_FLINGER, so the daemon switches the display through
 * SurfaceFlinger instead: SurfaceControl.setDisplayPowerMode(display, 0 = off,
 * 2 = normal). Android itself stays awake and does not switch the display on again.
 *
 * Before switching off, the black ScreenOffActivity of the app is opened. It
 * takes the first touch on the dark screen (nothing behind it gets tapped),
 * asks the daemon to switch the display on and closes. With "wake screen on touch"
 * switched off, a touch does not switch the display on (stored as
 * screen.wake_on_touch, default true).
 *
 * Brightness: Android's setting screen_brightness (10 to 255, set to manual mode),
 * shown as 1 to 100 %. The shell may change it with the settings tool. Changes
 * made on the tablet itself are picked up every 10 seconds.
 */
final class Screen {
    interface Listener {
        void onScreenChanged(boolean on);

        void onWakeOnTouchChanged(boolean enabled);

        void onBrightnessChanged(int percent);
    }

    private static final int BRIGHTNESS_MIN = 10;
    private static final int BRIGHTNESS_MAX = 255;
    private static final long BRIGHTNESS_POLL_MS = 10000;
    private static final int POWER_MODE_OFF = 0;
    private static final int POWER_MODE_NORMAL = 2;
    private static final String OFF_ACTIVITY = "org.roomscreen.led/.ScreenOffActivity";

    private final Store store;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean on = true;
    private volatile String lastError;
    private volatile int brightness = -1;

    Screen(Store store) {
        this.store = store;
    }

    boolean isOn() {
        return on;
    }

    boolean wakeOnTouch() {
        return store.getBool("screen.wake_on_touch");
    }

    void setWakeOnTouch(boolean enabled) {
        store.set("screen.wake_on_touch", Boolean.toString(enabled));
        store.saveConfig();
        Log.i("Wake screen on touch " + (enabled ? "on" : "off"));
        for (Listener l : listeners) {
            l.onWakeOnTouchChanged(enabled);
        }
    }

    /** A touch on the dark screen: switches on if "wake screen on touch" is on. */
    boolean touch() {
        if (!wakeOnTouch()) {
            return false;
        }
        return set(true);
    }

    String lastError() {
        return lastError;
    }

    void addListener(Listener l) {
        listeners.addIfAbsent(l);
    }

    /** Makes sure the display is on, e.g. after the daemon restarted while it was off. */
    void init() {
        try {
            powerMode(POWER_MODE_NORMAL);
        } catch (Exception e) {
            lastError = describe(e);
            Log.w("Display not switched on: " + lastError);
        }
        brightness = readBrightness();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(BRIGHTNESS_POLL_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    int now = readBrightness();
                    if (now >= 0 && now != brightness) {
                        brightness = now;
                        for (Listener l : listeners) {
                            l.onBrightnessChanged(now);
                        }
                    }
                }
            }
        }, "brightness");
        t.setDaemon(true);
        t.start();
    }

    /** Brightness in percent (1 to 100), -1 if unknown. */
    int brightness() {
        return brightness;
    }

    /** Sets the brightness in percent (1 to 100); returns false if the setting was refused. */
    boolean setBrightness(int percent) {
        int p = Math.max(1, Math.min(100, percent));
        int raw = BRIGHTNESS_MIN + Math.round((p - 1) * (BRIGHTNESS_MAX - BRIGHTNESS_MIN) / 99f);
        boolean ok = settings("put", "system", "screen_brightness_mode", "0") != null
                && settings("put", "system", "screen_brightness", Integer.toString(raw)) != null;
        if (ok) {
            brightness = p;
            Log.i("Screen brightness " + p + " % (" + raw + ")");
        } else {
            Log.w("Screen brightness not set: " + p + " %");
        }
        for (Listener l : listeners) {
            l.onBrightnessChanged(brightness);
        }
        return ok;
    }

    private static int readBrightness() {
        String v = settings("get", "system", "screen_brightness");
        try {
            int raw = Integer.parseInt(v.trim());
            raw = Math.max(BRIGHTNESS_MIN, Math.min(BRIGHTNESS_MAX, raw));
            return 1 + Math.round((raw - BRIGHTNESS_MIN) * 99f / (BRIGHTNESS_MAX - BRIGHTNESS_MIN));
        } catch (Exception e) {
            return -1;
        }
    }

    /** Runs /system/bin/settings; returns its output, null if it failed. */
    private static String settings(String... args) {
        try {
            String[] cmd = new String[args.length + 1];
            cmd[0] = "/system/bin/settings";
            System.arraycopy(args, 0, cmd, 1, args.length);
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[256];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            return p.waitFor() == 0 ? out.toString("UTF-8") : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Switches the display; returns false if SurfaceFlinger refused. */
    boolean set(boolean wanted) {
        boolean ok = true;
        synchronized (this) {
            if (wanted == on) {
                return true;
            }
            boolean before = on;
            // set first: the off page closes itself as soon as it sees "on"
            on = wanted;
            try {
                if (!wanted) {
                    openOffActivity();
                    powerMode(POWER_MODE_OFF);
                } else {
                    powerMode(POWER_MODE_NORMAL);
                }
                lastError = null;
                Log.i("Display " + (wanted ? "on" : "off"));
            } catch (Exception e) {
                lastError = describe(e);
                Log.w("Display not switched " + (wanted ? "on" : "off") + ": " + lastError);
                on = before;
                ok = false;
            }
        }
        for (Listener l : listeners) {
            l.onScreenChanged(on);
        }
        return ok;
    }

    private static void openOffActivity() {
        try {
            Process p = new ProcessBuilder("/system/bin/am", "start", "-W", "-n", OFF_ACTIVITY)
                    .redirectErrorStream(true).start();
            p.getInputStream().close();
            p.waitFor();
            Thread.sleep(300);
        } catch (Exception e) {
            Log.w("Screen off page not opened: " + e.getMessage());
        }
    }

    private static void powerMode(int mode) throws Exception {
        Class<?> sc = Class.forName("android.view.SurfaceControl");
        Object display = sc.getMethod("getBuiltInDisplay", int.class).invoke(null, 0);
        if (display == null) {
            throw new IllegalStateException("built-in display not found");
        }
        Method set = sc.getMethod("setDisplayPowerMode", IBinder.class, int.class);
        set.invoke(null, display, mode);
    }

    private static String describe(Exception e) {
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }
}
