package org.roomscreen.led.daemon;

import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Device and network information for Home Assistant, read every 60 seconds:
 *
 *   ip              IPv4 address of eth0, else of wlan0 (null without network)
 *   network         "Ethernet", "Wi-Fi" or "none"
 *   wifi_rssi       Wi-Fi signal in dBm from /proc/net/wireless (null when not on Wi-Fi)
 *   foreground_app  package of the resumed activity (dumpsys activity)
 *   last_boot       boot time, rounded to the minute (follows clock corrections; null while
 *                   the clock is not set)
 *
 * Firmware and MAC addresses are fixed values for the device block of the discovery.
 * The shell may not read /sys/class/net/<if>/address, so the MAC addresses come from
 * dumpsys ethernet and dumpsys wifi; they are read again while still missing. While Wi-Fi
 * is switched off, dumpsys wifi shows the placeholder 02:00:00:00:00:00, which is ignored.
 */
final class Device {
    interface Listener {
        void onDeviceChanged(Device device);
    }

    private static final long POLL_MS = 60000;
    private static final long CLOCK_SET_MS = 1577836800000L;   // 2020-01-01, earlier means the clock is not set
    private static final Pattern MAC = Pattern.compile("([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5})");
    private static final Pattern RESUMED = Pattern.compile("mResumedActivity: ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/");

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final String firmware;
    private volatile String macEthernet;
    private volatile String macWifi;
    private volatile JSONObject state = new JSONObject();

    Device() {
        String id = Main.systemProperty("ro.build.display.id", "");
        int space = id.indexOf(' ');
        firmware = space > 0 ? id.substring(0, space) : id;
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    /** Condeco firmware version, e.g. "8.3.14" (empty if unknown). */
    String firmware() {
        return firmware;
    }

    /** MAC address of eth0, null while unknown. */
    String macEthernet() {
        return macEthernet;
    }

    /** MAC address of wlan0, null while unknown. */
    String macWifi() {
        return macWifi;
    }

    /** Last read state (see class comment). */
    JSONObject state() {
        return state;
    }

    void start() {
        refresh();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(POLL_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    refresh();
                }
            }
        }, "device");
        t.setDaemon(true);
        t.start();
    }

    private void refresh() {
        if (macEthernet == null) {
            macEthernet = macAfter(dumpsys("ethernet", "MAC address:"), "MAC address:");
        }
        if (macWifi == null) {
            macWifi = macAfter(dumpsys("wifi", "mWifiInfo"), " MAC:");   // after BSSID (the access point)
        }
        JSONObject o = new JSONObject();
        try {
            String eth = ipv4("eth0");
            String wifi = ipv4("wlan0");
            String ip = eth != null ? eth : wifi;
            o.put("ip", ip == null ? JSONObject.NULL : ip);
            o.put("network", eth != null ? "Ethernet" : wifi != null ? "Wi-Fi" : "none");
            Integer rssi = eth == null && wifi != null ? wifiRssi() : null;
            o.put("wifi_rssi", rssi == null ? JSONObject.NULL : rssi);
            String app = foregroundApp();
            o.put("foreground_app", app == null ? JSONObject.NULL : app);
            String boot = lastBoot();
            o.put("last_boot", boot == null ? JSONObject.NULL : boot);
        } catch (JSONException e) {
            Log.w("Device information not read: " + e.getMessage());
            return;
        }
        boolean changed = !o.toString().equals(state.toString());
        state = o;
        if (changed) {
            for (Listener l : listeners) {
                l.onDeviceChanged(this);
            }
        }
    }

    private static String ipv4(String name) {
        try {
            NetworkInterface nif = NetworkInterface.getByName(name);
            if (nif == null || !nif.isUp()) {
                return null;
            }
            Enumeration<InetAddress> addrs = nif.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                    return a.getHostAddress();
                }
            }
        } catch (Exception e) {
            // no address
        }
        return null;
    }

    /** Signal level of wlan0 in dBm from /proc/net/wireless, null if not available. */
    private static Integer wifiRssi() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/net/wireless"))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("wlan0:")) {
                    String[] f = line.substring(6).trim().split("\\s+");
                    if (f.length >= 3) {
                        // fields: status, link quality, signal level, noise; "-58." or 8-bit "198."
                        int level = (int) Math.round(Double.parseDouble(f[2].replace(".", "")));
                        if (level >= 128) {
                            level -= 256;
                        }
                        return level < 0 ? level : null;
                    }
                }
            }
        } catch (Exception e) {
            // not available
        }
        return null;
    }

    private static String foregroundApp() {
        String line = dumpsys("activity", "mResumedActivity", "activities");
        if (line == null) {
            return null;
        }
        Matcher m = RESUMED.matcher(line);
        return m.find() ? m.group(1) : null;
    }

    /** Boot time, null while the clock is not set (before 2020). */
    private static String lastBoot() {
        long now = System.currentTimeMillis();
        if (now < CLOCK_SET_MS) {
            return null;
        }
        long boot = now - SystemClock.elapsedRealtime();
        boot = (boot + 30000) / 60000 * 60000;
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date(boot));
    }

    /** MAC address right after label in line, null if missing or a placeholder. */
    private static String macAfter(String line, String label) {
        int at = line == null ? -1 : line.indexOf(label);
        if (at < 0) {
            return null;
        }
        Matcher m = MAC.matcher(line.substring(at + label.length()).trim());
        if (!m.lookingAt()) {
            return null;
        }
        String mac = m.group(1).toLowerCase(Locale.US);
        // Android shows 02:00:00:00:00:00 while Wi-Fi is switched off
        return mac.equals("02:00:00:00:00:00") || mac.equals("00:00:00:00:00:00") ? null : mac;
    }

    /** Runs dumpsys and returns the first line containing marker, null if none. */
    private static String dumpsys(String service, String marker, String... args) {
        Process p = null;
        try {
            String[] cmd = new String[args.length + 2];
            cmd[0] = "/system/bin/dumpsys";
            cmd[1] = service;
            System.arraycopy(args, 0, cmd, 2, args.length);
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains(marker)) {
                        return line;
                    }
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }
}
