package org.roomscreen.led;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Black page the daemon opens before it switches the display off. It takes the
 * touches on the dark screen, so nothing behind it gets tapped, and reports them
 * to the daemon. The daemon switches the display on if "wake screen on touch" is on.
 * The page closes as soon as the display is on, also when it was switched on
 * another way (Home Assistant, HTTP API).
 */
public class ScreenOffActivity extends Activity {
    private static final int POLL_MS = 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean waking;
    private boolean resumed;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (ApiClient.get("screen").optBoolean("on", true)) {
                            close();
                        }
                    } catch (Exception ignored) {
                        // daemon not reachable: stay, a touch still closes the page
                    }
                }
            });
            if (resumed) {
                handler.postDelayed(this, POLL_MS);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        View black = new View(this);
        black.setBackgroundColor(Color.BLACK);
        black.setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        setContentView(black);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        handler.postDelayed(poll, POLL_MS);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            wake();
        }
        return true;
    }

    @Override
    public void onBackPressed() {
        wake();
    }

    private void wake() {
        if (waking) {
            return;
        }
        waking = true;
        io.execute(new Runnable() {
            @Override
            public void run() {
                boolean on = true;
                try {
                    JSONObject touch = new JSONObject();
                    touch.put("touch", true);
                    on = ApiClient.post("screen", touch).optBoolean("on", true);
                } catch (Exception ignored) {
                    // daemon not reachable: close, the display may already be on
                }
                if (on) {
                    close();
                } else {
                    // "wake screen on touch" is off: stay dark and keep taking touches
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            waking = false;
                        }
                    });
                }
            }
        });
    }

    private void close() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    finish();
                    overridePendingTransition(0, 0);
                }
            }
        });
    }
}
