package org.roomscreen.led;

import android.os.IBinder;
import android.os.Parcel;

import java.lang.reflect.Method;

/**
 * Talks to the RGB LED service of the Condeco firmware.
 *
 * The firmware registers the binder service "conrgbledsys"
 * (android.os.IConRGBLEDsysService) in system_server. Its only method,
 * setrgb(int), takes the colour as 0xRRGGBB (transaction code 1).
 * android.os.ServiceManager is a hidden API; Android 8 allows reflection on it.
 */
public final class LedController {
    private static final String SERVICE = "conrgbledsys";
    private static final int TRANSACTION_SETRGB = 1;

    private LedController() {
    }

    /** Sets the LED to 0xRRGGBB. 0 switches it off. */
    public static void setRgb(int rgb) throws Exception {
        IBinder binder = service();
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(binder.getInterfaceDescriptor());
            data.writeInt(rgb & 0xFFFFFF);
            binder.transact(TRANSACTION_SETRGB, data, reply, 0);
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** True if the firmware provides the LED service. */
    public static boolean available() {
        try {
            return service() != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static IBinder service() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Method get = sm.getMethod("getService", String.class);
        IBinder binder = (IBinder) get.invoke(null, SERVICE);
        if (binder == null) {
            throw new IllegalStateException("Service not found: " + SERVICE);
        }
        return binder;
    }
}
