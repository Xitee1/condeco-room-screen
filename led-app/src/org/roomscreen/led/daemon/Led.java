package org.roomscreen.led.daemon;

import org.roomscreen.led.LedController;
import org.roomscreen.led.LedState;

import java.util.concurrent.CopyOnWriteArrayList;

/** Single place that changes the LED. HTTP API and MQTT go through it. */
final class Led {
    interface Listener {
        void onLedChanged(LedState state);
    }

    private final Store store;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private LedState state;
    private String lastError;

    Led(Store store) {
        this.store = store;
        this.state = store.loadState();
    }

    synchronized LedState state() {
        return state;
    }

    synchronized String lastError() {
        return lastError;
    }

    /** Writes the state to the LED, stores it and notifies listeners. */
    boolean apply(LedState next) {
        boolean ok;
        synchronized (this) {
            state = next;
            store.saveState(next);
            try {
                LedController.setRgb(next.output());
                lastError = null;
                ok = true;
            } catch (Exception e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                lastError = cause.getClass().getSimpleName() + ": " + cause.getMessage();
                Log.w("LED not set: " + lastError);
                ok = false;
            }
        }
        for (Listener l : listeners) {
            l.onLedChanged(next);
        }
        return ok;
    }

    void addListener(Listener l) {
        listeners.addIfAbsent(l);
    }
}
