package org.roomscreen.led.daemon;

import java.lang.reflect.Method;

/**
 * LED daemon. Runs as the shell user via app_process, because only system
 * processes and the shell may call the firmware's LED service:
 *
 *   CLASSPATH=/data/app/org.roomscreen.led-.../base.apk \
 *       app_process /system/bin org.roomscreen.led.daemon.Main
 *
 * Restores the last LED state, then serves the HTTP API and the MQTT bridge.
 */
public final class Main {
    static final String VERSION = "0.2";

    private Main() {
    }

    public static void main(String[] args) {
        String serial = systemProperty("ro.serialno", "unknown");
        Log.i("Room Screen LED daemon " + VERSION + " starting (serial " + serial + ")");

        Store store = new Store();
        store.load();
        Led led = new Led(store);
        led.apply(led.state());

        Mqtt mqtt = new Mqtt(led, store, serial);
        led.addListener(mqtt);

        HttpApi api;
        try {
            api = new HttpApi(led, store, mqtt, serial, store.getInt("http.port", 8765));
        } catch (Exception e) {
            Log.w("HTTP port not opened (daemon already running?): " + e.getMessage());
            System.exit(1);
            return;
        }
        Log.i("HTTP API on port " + api.port());
        mqtt.start();
        api.serve();
    }

    private static String systemProperty(String key, String fallback) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            String v = (String) get.invoke(null, key, fallback);
            return v == null || v.isEmpty() ? fallback : v;
        } catch (Exception e) {
            return fallback;
        }
    }
}
