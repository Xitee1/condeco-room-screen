package org.roomscreen.led;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local control. All changes go to the LED daemon on 127.0.0.1, the same API
 * Home Assistant uses. Fits the screen without scrolling: two columns in
 * landscape, stacked in portrait.
 */
public class MainActivity extends Activity {

    private static final int[] PRESETS = {
            0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF, 0xFFFF00, 0x00FFFF, 0xFF00FF, 0xFF8000,
    };
    private static final String[] PRESET_NAMES = {
            "Red", "Green", "Blue", "White", "Yellow", "Cyan", "Magenta", "Orange",
    };
    private static final int POLL_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicReference<JSONObject> pending = new AtomicReference<>();

    private View preview;
    private Switch power;
    private SeekBar red;
    private SeekBar green;
    private SeekBar blue;
    private SeekBar brightness;
    private TextView status;
    private boolean updating;
    private boolean tracking;
    private boolean resumed;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            if (resumed) {
                handler.postDelayed(this, POLL_MS);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(poll);
        super.onPause();
    }

    // ---- UI -----------------------------------------------------------------

    private View buildUi() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        int pad = dp(16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(landscape ? pad : 0, landscape ? 0 : pad, 0, 0);
        root.addView(left, weighted(landscape));
        root.addView(right, weighted(landscape));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Room Screen LED");
        title.setTextSize(24);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button settings = new Button(this);
        settings.setText("Settings");
        settings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });
        head.addView(settings);
        left.addView(head);

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(0, dp(4), 0, dp(8));
        left.addView(status);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        preview = new View(this);
        top.addView(preview, new LinearLayout.LayoutParams(dp(56), dp(56)));
        power = new Switch(this);
        power.setText("LED on ");
        power.setTextSize(20);
        power.setPadding(dp(24), 0, 0, 0);
        power.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                if (!updating) {
                    send(json("on", checked));
                }
            }
        });
        top.addView(power);
        left.addView(top);

        red = slider(left, "Red");
        green = slider(left, "Green");
        blue = slider(left, "Blue");
        brightness = slider(left, "Brightness");

        LinearLayout row = null;
        for (int i = 0; i < PRESETS.length; i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                right.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            }
            final int rgb = PRESETS[i];
            Button b = new Button(this);
            b.setText(PRESET_NAMES[i]);
            b.setTextSize(18);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    send(json("rgb", LedState.hex(rgb)));
                }
            });
            row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        Button off = new Button(this);
        off.setText("Off");
        off.setTextSize(18);
        off.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(json("on", false));
            }
        });
        right.addView(off, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private SeekBar slider(LinearLayout parent, String name) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextSize(16);
        row.addView(label, new LinearLayout.LayoutParams(dp(100), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar s = new SeekBar(this);
        s.setMax(255);
        s.setPadding(dp(16), dp(14), dp(16), dp(14));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser && !updating) {
                    JSONObject c = new JSONObject();
                    try {
                        c.put("r", red.getProgress());
                        c.put("g", green.getProgress());
                        c.put("b", blue.getProgress());
                        c.put("brightness", brightness.getProgress());
                    } catch (Exception ignored) {
                        // values are ints
                    }
                    send(c);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                tracking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                tracking = false;
            }
        });
        row.addView(s, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return s;
    }

    private LinearLayout.LayoutParams weighted(boolean landscape) {
        return landscape
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
    }

    private void show(LedState s, String error) {
        updating = true;
        power.setChecked(s.on);
        if (!tracking) {
            red.setProgress(s.red());
            green.setProgress(s.green());
            blue.setProgress(s.blue());
            brightness.setProgress(s.brightness);
        }
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(s.on ? (0xFF000000 | s.output()) : Color.DKGRAY);
        d.setStroke(dp(2), Color.GRAY);
        preview.setBackground(d);
        status.setText(error != null ? "LED service error: " + error
                : String.format("LED %s, colour #%06X, brightness %d", s.on ? "on" : "off", s.rgb, s.brightness));
        updating = false;
    }

    private void showOffline(String why) {
        status.setText("LED daemon not reachable on port " + ApiClient.PORT + " (" + why + ")");
    }

    // ---- daemon calls -------------------------------------------------------

    /** Sends a command; while sliding only the newest command is sent. */
    private void send(JSONObject cmd) {
        pending.set(cmd);
        io.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject c = pending.getAndSet(null);
                if (c == null) {
                    return;
                }
                try {
                    deliver(ApiClient.post("led", c));
                } catch (Exception e) {
                    offline(e);
                }
            }
        });
    }

    private void refresh() {
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    deliver(ApiClient.get("led"));
                } catch (Exception e) {
                    offline(e);
                }
            }
        });
    }

    private void deliver(final JSONObject o) throws Exception {
        final LedState s = LedState.fromJson(o);
        final String err = o.isNull("error") ? null : o.optString("error");
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                show(s, err);
            }
        });
    }

    private void offline(final Exception e) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                showOffline(e.getMessage());
            }
        });
    }

    // ---- settings -----------------------------------------------------------

    private void openSettings() {
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject cfg = ApiClient.get("config");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            settingsDialog(cfg);
                        }
                    });
                } catch (Exception e) {
                    offline(e);
                }
            }
        });
    }

    private void settingsDialog(JSONObject cfg) {
        int pad = dp(20);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(pad, pad / 2, pad, 0);

        JSONObject mq = cfg.optJSONObject("mqtt");
        TextView info = new TextView(this);
        info.setTextIsSelectable(true);
        info.setText("HTTP API: port " + cfg.optInt("http_port") + ", token " + cfg.optString("api_token")
                + "\nMQTT topic: " + cfg.optString("mqtt_base_topic")
                + "\nMQTT status: " + (mq == null ? "?" : mq.optBoolean("connected") ? "connected"
                : mq.isNull("error") ? "not connected" : "not connected (" + mq.optString("error") + ")"));
        form.addView(info);

        final CheckBox enabled = new CheckBox(this);
        enabled.setText("MQTT enabled");
        enabled.setChecked(cfg.optBoolean("mqtt_enabled"));
        form.addView(enabled);
        final EditText host = field(form, "MQTT host", cfg.optString("mqtt_host"), InputType.TYPE_CLASS_TEXT);
        final EditText port = field(form, "MQTT port", Integer.toString(cfg.optInt("mqtt_port", 1883)), InputType.TYPE_CLASS_NUMBER);
        final EditText user = field(form, "MQTT user", cfg.optString("mqtt_user"), InputType.TYPE_CLASS_TEXT);
        final EditText password = field(form, "MQTT password", cfg.optString("mqtt_password"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final CheckBox newToken = new CheckBox(this);
        newToken.setText("Create a new API token");
        form.addView(newToken);

        new AlertDialog.Builder(this)
                .setTitle("Settings")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final JSONObject c = new JSONObject();
                        try {
                            c.put("mqtt_enabled", enabled.isChecked());
                            c.put("mqtt_host", host.getText().toString());
                            c.put("mqtt_port", Integer.parseInt(port.getText().toString().trim()));
                            c.put("mqtt_user", user.getText().toString());
                            c.put("mqtt_password", password.getText().toString());
                            c.put("new_token", newToken.isChecked());
                        } catch (Exception e) {
                            status.setText("Settings not saved: " + e.getMessage());
                            return;
                        }
                        io.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    ApiClient.post("config", c);
                                } catch (Exception e) {
                                    offline(e);
                                }
                            }
                        });
                    }
                })
                .show();
    }

    private EditText field(LinearLayout form, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        form.addView(e);
        return e;
    }

    private static JSONObject json(String key, Object value) {
        JSONObject o = new JSONObject();
        try {
            o.put(key, value);
        } catch (Exception ignored) {
            // key is a constant
        }
        return o;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
