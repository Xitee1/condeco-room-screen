package org.roomscreen.led.daemon;

import android.os.IBinder;
import android.os.Parcel;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Card reader of the Condeco firmware.
 *
 * The reader (TI TRF7970A driven by an NXP LPC1752) is managed by the native
 * daemon rfidmanagerd. It writes every card as "$[ID]" and every command answer
 * as "$<letter><value>" into a queue. The binder service "conrfidsys"
 * (android.os.IConRFIDsysService, system_server) gives access to that queue:
 *
 *   transaction 2  read_timed(int size, int timeoutMs) -> String
 *   transaction 3  write(String)                       sends "$<command>\r\n" to the reader
 *
 * Only one process should read the queue. The Condeco test app and the Condeco
 * app read it as well while they run.
 *
 * Card types ("formats", reader command M, stored in the reader's flash):
 *   0x01 HID Prox 125 kHz, 0x02 iClass, 0x04 ISO 14443A (Mifare, DESFire, NTAG), 0x08 ISO 15693
 * Once, with all types enabled, the reader detected phones but no cards; later all types worked.
 * If cards are not detected, enable only the types in use; a phone shows whether the reader works.
 * The setting does not survive a reboot (rfidmanagerd seems to reload the reader
 * firmware at boot), so the daemon stores it (rfid.card_types) and sets it again
 * at every start.
 */
final class Rfid {
    interface Listener {
        void onCard(Card card);

        void onCardTypes(int types);
    }

    /** One presentation of a card. */
    static final class Card {
        final String id;
        final long time;

        Card(String id, long time) {
            this.id = id;
            this.time = time;
        }

        String isoTime() {
            return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date(time));
        }
    }

    static final int FORMAT_HID = 0x01;
    static final int FORMAT_ICLASS = 0x02;
    static final int FORMAT_ISO14443A = 0x04;
    static final int FORMAT_ISO15693 = 0x08;

    private static final String SERVICE = "conrfidsys";
    private static final int TRANSACTION_READ_TIMED = 2;
    private static final int TRANSACTION_WRITE = 3;
    /** The reader repeats a card about every 0.5 to 2 s while it lies on the reader. */
    private static final long SAME_PRESENTATION_MS = 3000;
    private static final long ANSWER_TIMEOUT_MS = 3000;
    private static final long QUERY_RETRY_MS = 60000;
    /** read_timed sometimes returns at once with nothing; then wait this long. */
    private static final long EMPTY_READ_PAUSE_MS = 300;

    private final Store store;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Object answerLock = new Object();
    private final StringBuilder buffer = new StringBuilder();

    private volatile Card last;
    private volatile long lastSeen;
    private volatile int formats = -1;
    private volatile String lastError;
    private String expectedAnswer;
    private String answer;
    private IBinder binder;

    Rfid(Store store) {
        this.store = store;
        this.last = store.loadCard();
    }

    Card last() {
        return last;
    }

    /** Card types reported by the reader, -1 if unknown. */
    int formats() {
        return formats;
    }

    String lastError() {
        return lastError;
    }

    void addListener(Listener l) {
        listeners.addIfAbsent(l);
    }

    void start() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                drain();
                Thread q = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        // asks again until the reader answers (it may hang in reset after boot)
                        boolean first = true;
                        while (formats < 0) {
                            if (!first) {
                                try {
                                    Thread.sleep(QUERY_RETRY_MS);
                                } catch (InterruptedException e) {
                                    return;
                                }
                            }
                            try {
                                Integer f = queryFormats();
                                if (f == null) {
                                    if (first) {
                                        Log.w("Card reader: not responding, asking again every "
                                                + QUERY_RETRY_MS / 1000 + " s");
                                    }
                                } else {
                                    Log.i(String.format("Card reader: card types 0x%02X", f));
                                    int wanted = store.getInt("rfid.card_types", -1);
                                    if (wanted >= 0 && wanted != f) {
                                        Log.i(String.format("Card reader: restoring saved card types 0x%02X", wanted));
                                        setFormats(wanted);
                                    }
                                }
                            } catch (Exception e) {
                                Log.w("Card reader: card types not read: " + e.getMessage());
                            }
                            first = false;
                        }
                    }
                }, "rfid-query");
                q.setDaemon(true);
                q.start();
                loop();
            }
        }, "rfid");
        t.setDaemon(true);
        t.start();
    }

    /** Discards what the queue collected while no one read it (old cards and answers). */
    private void drain() {
        int dropped = 0;
        try {
            String chunk;
            while ((chunk = readTimed(4096, 300)) != null && !chunk.isEmpty()) {
                dropped += chunk.length();
            }
        } catch (Exception e) {
            Log.w("Card reader queue not emptied: " + e.getMessage());
        }
        if (dropped > 0) {
            Log.i("Card reader: " + dropped + " old characters dropped from the queue");
        }
    }

    /** Asks the reader for its card types. Returns null if it does not answer. */
    Integer queryFormats() throws Exception {
        String a = command("M", "M");
        if (a == null) {
            return null;
        }
        formats = Integer.parseInt(a, 16);
        notifyTypes();
        return formats;
    }

    /** Stores new card types in the reader. Returns the types the reader reports afterwards. */
    Integer setFormats(int value) throws Exception {
        String a = command(String.format("M%02X", value & 0x0F), "M");
        if (a == null) {
            return null;
        }
        formats = Integer.parseInt(a, 16);
        store.set("rfid.card_types", Integer.toString(formats));
        store.saveConfig();
        Log.i(String.format("Card reader: card types set to 0x%02X", formats));
        notifyTypes();
        return formats;
    }

    private void notifyTypes() {
        for (Listener l : listeners) {
            l.onCardTypes(formats);
        }
    }

    /** Sends "$<cmd>" and waits for the answer line "$<letter><value>"; returns the value. */
    private String command(String cmd, String answerLetter) throws Exception {
        synchronized (answerLock) {
            expectedAnswer = answerLetter;
            answer = null;
            write("$" + cmd + "\r\n");
            long end = System.currentTimeMillis() + ANSWER_TIMEOUT_MS;
            while (answer == null) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                answerLock.wait(left);
            }
            expectedAnswer = null;
            return answer;
        }
    }

    private void loop() {
        int delay = 1;
        while (true) {
            try {
                long t0 = System.currentTimeMillis();
                String chunk = readTimed(256, 1000);
                lastError = null;
                delay = 1;
                if (chunk == null || chunk.isEmpty()) {
                    // no data; when the call came back at once, pause instead of spinning
                    if (System.currentTimeMillis() - t0 < EMPTY_READ_PAUSE_MS) {
                        Thread.sleep(EMPTY_READ_PAUSE_MS);
                    }
                } else {
                    buffer.append(chunk);
                    int nl;
                    while ((nl = buffer.indexOf("\n")) >= 0) {
                        String line = buffer.substring(0, nl).trim();
                        buffer.delete(0, nl + 1);
                        handleLine(line);
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                binder = null;   // fetch the service again after an error
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                String err = cause.getClass().getSimpleName() + ": " + cause.getMessage();
                if (!err.equals(lastError)) {
                    Log.w("Card reader not read: " + err);
                }
                lastError = err;
                try {
                    Thread.sleep(delay * 1000L);
                } catch (InterruptedException ie) {
                    return;
                }
                delay = Math.min(delay * 2, 60);
            }
        }
    }

    private void handleLine(String line) {
        if (line.startsWith("$[") && line.endsWith("]") && line.length() > 3) {
            onRead(line.substring(2, line.length() - 1).toUpperCase(Locale.US));
        } else if (line.startsWith("$") && line.length() >= 2) {
            synchronized (answerLock) {
                if (expectedAnswer != null && line.startsWith("$" + expectedAnswer)) {
                    answer = line.substring(1 + expectedAnswer.length());
                    answerLock.notifyAll();
                }
            }
        }
    }

    private void onRead(String id) {
        long now = System.currentTimeMillis();
        Card prev = last;
        boolean same = prev != null && prev.id.equals(id) && now - lastSeen < SAME_PRESENTATION_MS;
        lastSeen = now;
        if (same) {
            return;
        }
        Card card = new Card(id, now);
        last = card;
        store.saveCard(card);
        Log.i("Card read: " + id);
        for (Listener l : listeners) {
            l.onCard(card);
        }
    }

    // ---- binder -------------------------------------------------------------

    private String readTimed(int size, int timeoutMs) throws Exception {
        IBinder binder = service();
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(binder.getInterfaceDescriptor());
            data.writeInt(size);
            data.writeInt(timeoutMs);
            binder.transact(TRANSACTION_READ_TIMED, data, reply, 0);
            reply.readException();
            return reply.readString();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void write(String s) throws Exception {
        IBinder binder = service();
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(binder.getInterfaceDescriptor());
            data.writeString(s);
            binder.transact(TRANSACTION_WRITE, data, reply, 0);
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** The binder of conrfidsys, fetched once and again after an error. */
    private synchronized IBinder service() throws Exception {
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
