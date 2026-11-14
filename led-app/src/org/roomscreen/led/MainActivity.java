package org.roomscreen.led;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local control. All changes go to the LED daemon on 127.0.0.1, the same API
 * Home Assistant uses. The main screen fits without scrolling: two columns in
 * landscape, stacked in portrait. Settings open as a second screen and fit
 * without scrolling in landscape (the scroll view stays for the soft keyboard).
 * Both always leave room at the bottom for a navigation bar app (e.g. the
 * VirtualSoftKeys overlay, which Android does not report to apps).
 */
public class MainActivity extends Activity {

    private static final int[] PRESETS = {
            0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF, 0xFFFF00, 0x00FFFF, 0xFF00FF, 0xFF8000,
    };
    private static final int COLOR_OK = 0xFF4CAF50;
    private static final int COLOR_ERROR = 0xFFF44336;
    private static final String[] PRESET_NAMES = {
            "Red", "Green", "Blue", "White", "Yellow", "Cyan", "Magenta", "Orange",
    };
    private static final int POLL_MS = 2000;
    private static final String PREF_DARK = "dark_mode";
    /** Card types of the reader, bit values of reader command M. */
    private static final int[] CARD_TYPES = {0x04, 0x08, 0x02, 0x01};
    private static final String[] CARD_TYPE_NAMES = {
            "ISO 14443A (Mifare, DESFire, NTAG)", "ISO 15693", "HID iClass", "HID Prox 125 kHz",
    };
    private static final String[] CARD_TYPE_SHORT = {"ISO 14443A", "ISO 15693", "HID iClass", "HID Prox"};
    /** Room kept free at the bottom for a navigation bar app (VirtualSoftKeys: 48 px at mdpi). */
    private static final int NAV_BAR_DP = 48;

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
    private TextView card;
    private TextView mqttLine;
    private TextView readerLine;
    private SharedPreferences prefs;
    private boolean inSettings;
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
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        setTheme(prefs.getBoolean(PREF_DARK, false)
                ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        showMain();
    }

    @Override
    public void onBackPressed() {
        if (inSettings) {
            showMain();
        } else {
            super.onBackPressed();
        }
    }

    private void showMain() {
        inSettings = false;
        setContentView(buildUi());
        refresh();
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
        root.setPadding(pad, pad, pad, pad + dp(NAV_BAR_DP));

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
        Button screenOff = new Button(this);
        screenOff.setText("Screen off");
        screenOff.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                io.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ApiClient.post("screen", json("on", false));
                        } catch (Exception e) {
                            offline(e);
                        }
                    }
                });
            }
        });
        head.addView(screenOff);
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

        card = new TextView(this);
        card.setTextSize(16);
        card.setPadding(0, dp(12), 0, 0);
        card.setText("Last card: none");
        left.addView(card);

        mqttLine = new TextView(this);
        mqttLine.setTextSize(16);
        mqttLine.setPadding(0, dp(12), 0, 0);
        left.addView(mqttLine);
        readerLine = new TextView(this);
        readerLine.setTextSize(16);
        readerLine.setPadding(0, dp(4), 0, 0);
        left.addView(readerLine);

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
        if (status != null && !inSettings) {
            status.setText("LED daemon not reachable on port " + ApiClient.PORT + " (" + why + ")");
        }
    }

    private void showStatus(JSONObject st) {
        if (card == null || inSettings) {
            return;
        }
        JSONObject reader = st.optJSONObject("card_reader");
        JSONObject c = reader == null ? null : reader.optJSONObject("last_card");
        card.setText(c == null || c.isNull("id") ? "Last card: none"
                : "Last card: " + c.optString("id") + "   " + shortTime(c.optString("time")));
        JSONObject mq = st.optJSONObject("mqtt");
        mqttLine.setText("MQTT: " + mqttState(mq));
        mqttLine.setTextColor(mqttOk(mq) ? COLOR_OK : COLOR_ERROR);
        readerLine.setText("Card reader: " + readerState(reader));
        readerLine.setTextColor(readerOk(reader) ? COLOR_OK : COLOR_ERROR);
    }

    // Status texts, the same on the main screen and in the settings.

    private static boolean mqttOk(JSONObject mq) {
        return mq != null && mq.optBoolean("connected");
    }

    private static String mqttState(JSONObject mq) {
        if (mq == null) {
            return "unknown";
        }
        if (mq.optBoolean("connected")) {
            return "connected";
        }
        if (!mq.optBoolean("enabled", true)) {
            return "disabled";
        }
        return mq.isNull("error") ? "not connected" : "not connected (" + mq.optString("error") + ")";
    }

    private static boolean readerOk(JSONObject r) {
        return r != null && r.isNull("error") && !r.isNull("card_types");
    }

    private static String readerState(JSONObject r) {
        if (r == null) {
            return "unknown";
        }
        if (!r.isNull("error")) {
            return "error (" + r.optString("error") + ")";
        }
        if (r.isNull("card_types")) {
            return "not responding";
        }
        int types = r.optInt("card_types");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < CARD_TYPES.length; i++) {
            if ((types & CARD_TYPES[i]) != 0) {
                b.append(b.length() == 0 ? "" : ", ").append(CARD_TYPE_SHORT[i]);
            }
        }
        return "ready (" + (b.length() == 0 ? "no card types" : b) + ")";
    }

    /** "2026-11-13T22:50:09+01:00" -> "13.11. 22:50:09". */
    private static String shortTime(String iso) {
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
            return new SimpleDateFormat("dd.MM. HH:mm:ss", Locale.US).format(in.parse(iso));
        } catch (Exception e) {
            return iso;
        }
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
        if (inSettings) {
            return;
        }
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    deliver(ApiClient.get("led"));
                    final JSONObject st = ApiClient.get("status");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showStatus(st);
                        }
                    });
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
                if (!inSettings) {
                    show(s, err);
                }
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
                            inSettings = true;
                            setContentView(buildSettings(cfg));
                        }
                    });
                } catch (Exception e) {
                    offline(e);
                }
            }
        });
    }

    private View buildSettings(final JSONObject cfg) {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        int pad = dp(16);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(pad, pad / 2, pad, pad / 2 + dp(NAV_BAR_DP));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Button back = new Button(this);
        back.setText("Back");
        head.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(16), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText("Settings");
        title.setTextSize(24);
        titles.addView(title);
        TextView about = new TextView(this);
        about.setText("Room Screen LED " + cfg.optString("version") + ", device " + cfg.optString("serial"));
        about.setTextSize(12);
        titles.addView(about);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button save = new Button(this);
        save.setText("Save");
        head.addView(save);
        page.addView(head);

        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(landscape ? dp(32) : 0, 0, 0, 0);
        columns.addView(left, landscape
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        columns.addView(right, landscape
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(columns);
        page.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Left: appearance and Home Assistant
        section(left, "Appearance");
        final Switch dark = new Switch(this);
        dark.setText("Dark mode");
        dark.setTextSize(16);
        dark.setChecked(prefs.getBoolean(PREF_DARK, false));
        left.addView(dark);

        section(left, "Screen");
        JSONObject scr = cfg.optJSONObject("screen");
        final boolean wakeBefore = scr == null || scr.optBoolean("wake_on_touch", true);
        final Switch wakeOnTouch = new Switch(this);
        wakeOnTouch.setText("Wake screen on touch");
        wakeOnTouch.setTextSize(16);
        wakeOnTouch.setChecked(wakeBefore);
        left.addView(wakeOnTouch);
        note(left, "When off, touching the dark screen does not switch it on."
                + " Then only Home Assistant or the HTTP API switch it on.");

        section(left, "Home Assistant (MQTT)");
        JSONObject mq = cfg.optJSONObject("mqtt");
        TextView mqttStatus = note(left, "Status: " + mqttState(mq));
        mqttStatus.setTextColor(mqttOk(mq) ? COLOR_OK : COLOR_ERROR);
        final Switch enabled = new Switch(this);
        enabled.setText("MQTT enabled");
        enabled.setTextSize(16);
        enabled.setChecked(cfg.optBoolean("mqtt_enabled"));
        left.addView(enabled);
        final EditText host = field(left, "Host", cfg.optString("mqtt_host"), InputType.TYPE_CLASS_TEXT);
        final EditText port = field(left, "Port", Integer.toString(cfg.optInt("mqtt_port", 1883)),
                InputType.TYPE_CLASS_NUMBER);
        final EditText user = field(left, "User", cfg.optString("mqtt_user"), InputType.TYPE_CLASS_TEXT);
        final EditText password = field(left, "Password", cfg.optString("mqtt_password"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText prefix = field(left, "Discovery prefix", cfg.optString("mqtt_discovery_prefix"),
                InputType.TYPE_CLASS_TEXT);
        note(left, "Topics: " + cfg.optString("mqtt_base_topic") + "/...");

        // Right: card reader, beacon, HTTP API
        section(right, "Card reader");
        JSONObject reader = cfg.optJSONObject("card_reader");
        final int types = reader == null || reader.isNull("card_types") ? -1 : reader.optInt("card_types");
        TextView readerStatus = note(right, "Status: " + readerState(reader));
        readerStatus.setTextColor(readerOk(reader) ? COLOR_OK : COLOR_ERROR);
        final CheckBox[] typeBoxes = new CheckBox[CARD_TYPES.length];
        LinearLayout typeRow = null;
        for (int i = 0; i < CARD_TYPES.length; i++) {
            if (i % 2 == 0) {
                typeRow = new LinearLayout(this);
                right.addView(typeRow);
            }
            CheckBox b = new CheckBox(this);
            b.setText(CARD_TYPE_NAMES[i]);
            b.setTextSize(15);
            b.setChecked(types >= 0 && (types & CARD_TYPES[i]) != 0);
            b.setEnabled(types >= 0);
            typeRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            typeBoxes[i] = b;
        }
        note(right, "If cards are not detected, enable only the card types you use. If in doubt, test with a phone."
                + " Hold cards on the screen just above the blue LED.");

        section(right, "Bluetooth beacon");
        JSONObject bea = cfg.optJSONObject("beacon");
        String beaconError = bea == null || bea.isNull("error") ? null : bea.optString("error");
        note(right, beaconError != null ? "Status: error (" + beaconError + ")"
                : bea != null && bea.optBoolean("on") ? "Status: sending" : "Status: off");
        final Switch beaconOn = new Switch(this);
        beaconOn.setText("Send iBeacon");
        beaconOn.setTextSize(16);
        beaconOn.setChecked(bea != null && bea.optBoolean("on"));
        right.addView(beaconOn);
        final EditText beaconUuid = field(right, "UUID", bea == null ? "" : bea.optString("uuid"),
                InputType.TYPE_CLASS_TEXT);
        final EditText beaconMajor = field(right, "Major, minor",
                bea == null ? "1" : Integer.toString(bea.optInt("major", 1)), InputType.TYPE_CLASS_NUMBER);
        final EditText beaconMinor = new EditText(this);
        beaconMinor.setText(bea == null ? "1" : Integer.toString(bea.optInt("minor", 1)));
        beaconMinor.setSingleLine(true);
        beaconMinor.setInputType(InputType.TYPE_CLASS_NUMBER);
        ((LinearLayout) beaconMajor.getParent()).addView(beaconMinor,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        note(right, "Major and minor 0-65535. Each screen gets a random UUID at its first start. The Home"
                + " Assistant app on a phone can report the nearest screen (sensor \"Beacon Monitor\").");

        section(right, "HTTP API");
        note(right, "Port " + cfg.optInt("http_port") + ", from other devices with this token:");
        LinearLayout tokenRow = new LinearLayout(this);
        tokenRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView token = new TextView(this);
        token.setText(cfg.optString("api_token"));
        token.setTextSize(16);
        token.setTextIsSelectable(true);
        tokenRow.addView(token, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button newToken = new Button(this);
        newToken.setText("Create new token");
        tokenRow.addView(newToken);
        right.addView(tokenRow);

        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMain();
            }
        });
        newToken.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                post(json("new_token", true), new Done() {
                    @Override
                    public void ok(JSONObject result) {
                        token.setText(result.optString("api_token"));
                        toast("New token created");
                    }
                });
            }
        });
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final JSONObject c = new JSONObject();
                try {
                    c.put("mqtt_enabled", enabled.isChecked());
                    c.put("mqtt_host", host.getText().toString());
                    c.put("mqtt_port", Integer.parseInt(port.getText().toString().trim()));
                    c.put("mqtt_user", user.getText().toString());
                    c.put("mqtt_password", password.getText().toString());
                    c.put("mqtt_discovery_prefix", prefix.getText().toString());
                    c.put("beacon_on", beaconOn.isChecked());
                    c.put("beacon_uuid", beaconUuid.getText().toString().trim());
                    c.put("beacon_major", Integer.parseInt(beaconMajor.getText().toString().trim()));
                    c.put("beacon_minor", Integer.parseInt(beaconMinor.getText().toString().trim()));
                    if (types >= 0) {
                        int wanted = 0;
                        for (int i = 0; i < CARD_TYPES.length; i++) {
                            if (typeBoxes[i].isChecked()) {
                                wanted |= CARD_TYPES[i];
                            }
                        }
                        c.put("card_types", wanted);
                    }
                } catch (Exception e) {
                    toast("Settings not saved: " + e.getMessage());
                    return;
                }
                if (wakeOnTouch.isChecked() != wakeBefore) {
                    final JSONObject wake = json("wake_on_touch", wakeOnTouch.isChecked());
                    io.execute(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                ApiClient.post("screen", wake);
                            } catch (Exception e) {
                                offline(e);
                            }
                        }
                    });
                }
                final boolean darkChanged = dark.isChecked() != prefs.getBoolean(PREF_DARK, false);
                prefs.edit().putBoolean(PREF_DARK, dark.isChecked()).apply();
                post(c, new Done() {
                    @Override
                    public void ok(JSONObject result) {
                        toast("Settings saved");
                        if (darkChanged) {
                            recreate();
                        } else {
                            showMain();
                        }
                    }
                });
            }
        });
        return page;
    }

    private interface Done {
        void ok(JSONObject result);
    }

    /** Posts settings to the daemon and calls back on the UI thread. */
    private void post(final JSONObject body, final Done done) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject r = ApiClient.post("config", body);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            done.ok(r);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("Settings not saved: " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void section(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(18);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(accent());
        t.setPadding(0, dp(16), 0, dp(4));
        parent.addView(t);
    }

    private TextView note(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setPadding(0, dp(2), 0, dp(4));
        parent.addView(t);
        return t;
    }

    private EditText field(LinearLayout parent, String label, String value, int type) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(16);
        row.addView(l, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(type);   // after setSingleLine, which would undo the password masking
        row.addView(e, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return e;
    }

    private int accent() {
        TypedArray a = obtainStyledAttributes(new int[]{android.R.attr.colorAccent});
        int c = a.getColor(0, Color.GRAY);
        a.recycle();
        return c;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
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
