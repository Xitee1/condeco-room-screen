package org.roomscreen.led.daemon;

import org.roomscreen.led.LedState;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.Properties;

/**
 * Settings, LED state and last card of the daemon, stored as properties files in a
 * folder the shell user may write: /data/local/tmp/roomscreen-led.
 */
final class Store {
    static final String DIR = "/data/local/tmp/roomscreen-led";

    private final File dir = new File(DIR);
    private final File configFile = new File(dir, "config.properties");
    private final File stateFile = new File(dir, "state.properties");
    private final File cardFile = new File(dir, "card.properties");
    private final Properties config = new Properties();

    synchronized void load() {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w("Folder not created: " + dir);
        }
        read(configFile, config);
        boolean changed = false;
        changed |= defaults("http.port", "8765");
        changed |= defaults("mqtt.enabled", "false");
        changed |= defaults("mqtt.host", "");
        changed |= defaults("mqtt.port", "1883");
        changed |= defaults("mqtt.user", "");
        changed |= defaults("mqtt.password", "");
        changed |= defaults("mqtt.discovery_prefix", "homeassistant");
        changed |= defaults("screen.wake_on_touch", "true");
        changed |= defaults("beacon.enabled", "false");
        changed |= defaults("beacon.uuid", Beacon.newUuid());
        changed |= defaults("beacon.major", "1");
        changed |= defaults("beacon.minor", "1");
        if (config.getProperty("api.token", "").isEmpty()) {
            config.setProperty("api.token", newToken());
            changed = true;
        }
        if (changed) {
            saveConfig();
        }
    }

    synchronized String get(String key) {
        return config.getProperty(key, "");
    }

    synchronized int getInt(String key, int fallback) {
        try {
            return Integer.parseInt(get(key).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    synchronized boolean getBool(String key) {
        return Boolean.parseBoolean(get(key).trim());
    }

    synchronized void set(String key, String value) {
        config.setProperty(key, value == null ? "" : value);
    }

    synchronized void saveConfig() {
        write(configFile, config, "Room Screen LED daemon settings");
    }

    synchronized LedState loadState() {
        Properties p = new Properties();
        read(stateFile, p);
        try {
            return new LedState(Boolean.parseBoolean(p.getProperty("on", "false")),
                    LedState.parseHex(p.getProperty("rgb", "FFFFFF")),
                    Integer.parseInt(p.getProperty("brightness", "255")));
        } catch (RuntimeException e) {
            return new LedState(false, 0xFFFFFF, 255);
        }
    }

    synchronized void saveState(LedState s) {
        Properties p = new Properties();
        p.setProperty("on", Boolean.toString(s.on));
        p.setProperty("rgb", LedState.hex(s.rgb));
        p.setProperty("brightness", Integer.toString(s.brightness));
        write(stateFile, p, "Room Screen LED state");
    }

    synchronized Rfid.Card loadCard() {
        Properties p = new Properties();
        read(cardFile, p);
        String id = p.getProperty("id", "");
        if (id.isEmpty()) {
            return null;
        }
        try {
            return new Rfid.Card(id, Long.parseLong(p.getProperty("time", "0")));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    synchronized void saveCard(Rfid.Card c) {
        Properties p = new Properties();
        p.setProperty("id", c.id);
        p.setProperty("time", Long.toString(c.time));
        write(cardFile, p, "Room Screen last card");
    }

    static String newToken() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xFF));
        }
        return sb.toString();
    }

    private boolean defaults(String key, String value) {
        if (config.getProperty(key) == null) {
            config.setProperty(key, value);
            return true;
        }
        return false;
    }

    private static void read(File f, Properties p) {
        if (!f.isFile()) {
            return;
        }
        try (InputStream in = new FileInputStream(f)) {
            p.load(in);
        } catch (IOException e) {
            Log.w("Not read: " + f + " (" + e.getMessage() + ")");
        }
    }

    private static void write(File f, Properties p, String comment) {
        File tmp = new File(f.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            p.store(out, comment);
        } catch (IOException e) {
            Log.w("Not written: " + f + " (" + e.getMessage() + ")");
            return;
        }
        if (!tmp.renameTo(f)) {
            Log.w("Not written: " + f + " (rename failed)");
        }
    }
}
