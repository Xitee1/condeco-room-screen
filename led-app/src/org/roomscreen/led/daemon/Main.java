package org.roomscreen.led.daemon;

import java.lang.reflect.Method;

/**
 * LED, card reader and display daemon. Runs as the shell user via app_process, because only
 * system processes and the shell may call the firmware's LED and card reader services
 * and switch the display through SurfaceFlinger:
 *
 *   CLASSPATH=/data/app/org.roomscreen.led-.../base.apk \
 *       app_process /system/bin org.roomscreen.led.daemon.Main
 *
 * Restores the last LED state, reads the card reader, sets the Bluetooth beacon, reads the
 * device and network information, then serves the HTTP API and the MQTT bridge.
 */
public final class Main {
    static final String VERSION = "0.11";

    private Main() {
    }

    public static void main(String[] args) {
        String serial = systemProperty("ro.serialno", "unknown");
        Log.i("Room Screen LED daemon " + VERSION + " starting (serial " + serial + ")");

        Store store = new Store();
        store.load();
        Led led = new Led(store);
        led.apply(led.state());

        Rfid rfid = new Rfid(store);
        Screen screen = new Screen(store);
        screen.init();
        Beacon beacon = new Beacon(store);
        Device device = new Device();
        Mqtt mqtt = new Mqtt(led, rfid, screen, beacon, device, store, serial);
        led.addListener(mqtt);
        rfid.addListener(mqtt);
        screen.addListener(mqtt);
        beacon.addListener(mqtt);
        device.addListener(mqtt);

        HttpApi api;
        try {
            api = new HttpApi(led, rfid, screen, beacon, store, mqtt, serial, store.getInt("http.port", 8765));
        } catch (Exception e) {
            Log.w("HTTP port not opened (daemon already running?): " + e.getMessage());
            System.exit(1);
            return;
        }
        Log.i("HTTP API on port " + api.port());
        rfid.start();
        beacon.start();
        device.start();
        mqtt.start();
        api.serve();
    }

    static String systemProperty(String key, String fallback) {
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
