package org.roomscreen.led.daemon;

import android.os.IBinder;
import android.os.Parcel;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Bluetooth LE iBeacon of the CSR1010 chip next to the card reader.
 *
 * The firmware's binder service "conblesys" (android.os.IConBLEsysService) passes the
 * commands to the daemon blemgr, which talks to the chip over /dev/ttymxc2:
 *
 *   transaction 1  StopAdvertising()
 *   transaction 2  StartAdvertising()
 *   transaction 3  SetMajor(String)   4 hex digits, "0010" = 16
 *   transaction 4  SetMinor(String)   4 hex digits
 *   transaction 5  SetUUID(String)    32 hex digits without dashes
 *
 * Each call returns the number of bytes sent to the chip. After a reboot the chip
 * does not advertise, and a start without new values sends its factory values
 * (CSR example UUID, major 3301, minor 0). So the daemon sets UUID, major and minor
 * at every start and then starts or stops advertising.
 */
final class Beacon {
    interface Listener {
        void onBeaconChanged(Beacon beacon);
    }

    private static final String SERVICE = "conblesys";
    private static final int TRANSACTION_STOP = 1;
    private static final int TRANSACTION_START = 2;
    private static final int TRANSACTION_MAJOR = 3;
    private static final int TRANSACTION_MINOR = 4;
    private static final int TRANSACTION_UUID = 5;

    private final Store store;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile String lastError;
    private IBinder binder;

    Beacon(Store store) {
        this.store = store;
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    boolean isOn() {
        return store.getBool("beacon.enabled");
    }

    /** UUID as 32 upper-case hex digits. */
    String uuid() {
        return store.get("beacon.uuid");
    }

    int major() {
        return store.getInt("beacon.major", 1);
    }

    int minor() {
        return store.getInt("beacon.minor", 1);
    }

    String lastError() {
        return lastError;
    }

    /**
     * Applies the stored settings in the background. At boot the service may not be
     * there yet, so it tries again a few times.
     */
    void start() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int attempt = 1; attempt <= 10; attempt++) {
                    if (apply()) {
                        return;
                    }
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                Log.w("Beacon not applied after 10 attempts: " + lastError);
            }
        }, "beacon-start");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Changes the settings; null keeps a value. Stores them and applies them to the chip.
     *
     * @throws IllegalArgumentException for an invalid UUID, major or minor
     */
    synchronized boolean set(Boolean on, String uuid, Integer major, Integer minor) {
        String u = uuid == null ? uuid() : normalizeUuid(uuid);
        int ma = major == null ? major() : checkRange("major", major);
        int mi = minor == null ? minor() : checkRange("minor", minor);
        store.set("beacon.enabled", Boolean.toString(on == null ? isOn() : on));
        store.set("beacon.uuid", u);
        store.set("beacon.major", Integer.toString(ma));
        store.set("beacon.minor", Integer.toString(mi));
        store.saveConfig();
        return apply();
    }

    /** Sends the stored settings to the chip and tells the listeners. */
    synchronized boolean apply() {
        boolean ok;
        try {
            call(TRANSACTION_STOP, null);
            if (isOn()) {
                call(TRANSACTION_UUID, uuid());
                call(TRANSACTION_MAJOR, hex4(major()));
                call(TRANSACTION_MINOR, hex4(minor()));
                call(TRANSACTION_START, null);
                Log.i("Beacon on: " + uuidWithDashes(uuid()) + " major " + major() + " minor " + minor());
            } else {
                Log.i("Beacon off");
            }
            lastError = null;
            ok = true;
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            Log.w("Beacon not applied: " + lastError);
            ok = false;
        }
        for (Listener l : listeners) {
            l.onBeaconChanged(this);
        }
        return ok;
    }

    /** Accepts a UUID with or without dashes, returns 32 upper-case hex digits. */
    static String normalizeUuid(String s) {
        String u = s.trim().replace("-", "").toUpperCase(Locale.ROOT);
        if (!u.matches("[0-9A-F]{32}")) {
            throw new IllegalArgumentException("UUID must have 32 hex digits (dashes allowed): " + s);
        }
        return u;
    }

    /** 32 hex digits as 8-4-4-4-12, lower case. */
    static String uuidWithDashes(String hex) {
        String h = hex.toLowerCase(Locale.ROOT);
        if (h.length() != 32) {
            return h;
        }
        return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16) + "-"
                + h.substring(16, 20) + "-" + h.substring(20);
    }

    static String newUuid() {
        return java.util.UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
    }

    private static int checkRange(String name, int v) {
        if (v < 0 || v > 65535) {
            throw new IllegalArgumentException(name + " must be 0 to 65535: " + v);
        }
        return v;
    }

    private static String hex4(int v) {
        return String.format(Locale.ROOT, "%04X", v);
    }

    // ---- binder -------------------------------------------------------------

    private void call(int transaction, String arg) throws Exception {
        IBinder b = service();
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(b.getInterfaceDescriptor());
            if (arg != null) {
                data.writeString(arg);
            }
            b.transact(transaction, data, reply, 0);
            reply.readException();
            int sent = reply.readInt();
            if (sent <= 0) {
                throw new IllegalStateException("chip did not take command " + transaction + " (" + sent + ")");
            }
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** The binder of conblesys, fetched once and again after an error. */
    private IBinder service() throws Exception {
        if (binder != null && binder.isBinderAlive()) {
            return binder;
        }
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Method get = sm.getMethod("getService", String.class);
        IBinder b = (IBinder) get.invoke(null, SERVICE);
        if (b == null) {
            throw new IllegalStateException("Service not found: " + SERVICE);
        }
        binder = b;
        return b;
    }
}
