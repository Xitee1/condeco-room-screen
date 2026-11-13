package org.roomscreen.led.daemon;

/** Logs to logcat (tag RoomScreenLed) and stdout. */
final class Log {
    private static final String TAG = "RoomScreenLed";

    private Log() {
    }

    static void i(String msg) {
        android.util.Log.i(TAG, msg);
        System.out.println("[info] " + msg);
    }

    static void w(String msg) {
        android.util.Log.w(TAG, msg);
        System.out.println("[warn] " + msg);
    }
}
