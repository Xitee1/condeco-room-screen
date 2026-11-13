package org.roomscreen.led.daemon;

import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Switches the display off and on.
 *
 * The Condeco firmware never lets Android go to sleep: in
 * PowerManagerService.goToSleepNoUpdateLocked the boot check is inverted, so the
 * power key, KEYCODE_SLEEP and the screen timeout do nothing after boot. The
 * shell holds ACCESS_SURFACE_FLINGER, so the daemon switches the display through
 * SurfaceFlinger instead: SurfaceControl.setDisplayPowerMode(display, 0 = off,
 * 2 = normal). Android itself stays awake and does not switch the display on again.
 *
 * Before switching off, the black ScreenOffActivity of the app is opened. It
 * takes the first touch on the dark screen (nothing behind it gets tapped),
 * asks the daemon to switch the display on and closes. With "wake screen on touch"
 * switched off, a touch does not switch the display on (stored as
 * screen.wake_on_touch, default true).
 */
final class Screen {
    interface Listener {
        void onScreenChanged(boolean on);

        void onWakeOnTouchChanged(boolean enabled);
    }

    private static final int POWER_MODE_OFF = 0;
    private static final int POWER_MODE_NORMAL = 2;
    private static final String OFF_ACTIVITY = "org.roomscreen.led/.ScreenOffActivity";

    private final Store store;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean on = true;
    private volatile String lastError;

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
