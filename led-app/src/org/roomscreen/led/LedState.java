package org.roomscreen.led;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * LED state: on/off, colour (0xRRGGBB at full brightness) and brightness (0-255).
 * The LED gets the colour scaled by the brightness. Immutable.
 */
public final class LedState {
    public final boolean on;
    public final int rgb;
    public final int brightness;

    public LedState(boolean on, int rgb, int brightness) {
        this.on = on;
        this.rgb = rgb & 0xFFFFFF;
        this.brightness = clamp(brightness);
    }

    public int red() {
        return (rgb >> 16) & 0xFF;
    }

    public int green() {
        return (rgb >> 8) & 0xFF;
    }

    public int blue() {
        return rgb & 0xFF;
    }

    /** Colour actually sent to the LED. */
    public int output() {
        if (!on) {
            return 0;
        }
        int r = red() * brightness / 255;
        int g = green() * brightness / 255;
        int b = blue() * brightness / 255;
        return (r << 16) | (g << 8) | b;
    }

    public LedState withOn(boolean value) {
        return new LedState(value, rgb, brightness);
    }

    public LedState withRgb(int value) {
        return new LedState(on, value, brightness);
    }

    public LedState withRgb(int r, int g, int b) {
        return withRgb((clamp(r) << 16) | (clamp(g) << 8) | clamp(b));
    }

    public LedState withBrightness(int value) {
        return new LedState(on, rgb, value);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("on", on);
        o.put("rgb", hex(rgb));
        o.put("r", red());
        o.put("g", green());
        o.put("b", blue());
        o.put("brightness", brightness);
        o.put("output", hex(output()));
        return o;
    }

    public static LedState fromJson(JSONObject o) throws JSONException {
        return new LedState(o.getBoolean("on"), parseHex(o.getString("rgb")), o.getInt("brightness"));
    }

    /**
     * Applies a command. Keys (all optional): on, rgb ("RRGGBB" or "#RRGGBB"),
     * r, g, b, brightness. A colour or brightness without "on" switches the LED on.
     */
    public LedState merge(JSONObject c) throws JSONException {
        LedState s = this;
        boolean lightChange = false;
        if (c.has("rgb")) {
            s = s.withRgb(parseHex(c.getString("rgb")));
            lightChange = true;
        }
        if (c.has("r") || c.has("g") || c.has("b")) {
            s = s.withRgb(c.optInt("r", s.red()), c.optInt("g", s.green()), c.optInt("b", s.blue()));
            lightChange = true;
        }
        if (c.has("brightness")) {
            s = s.withBrightness(c.getInt("brightness"));
            lightChange = true;
        }
        if (c.has("on")) {
            s = s.withOn(c.getBoolean("on"));
        } else if (lightChange) {
            s = s.withOn(true);
        }
        return s;
    }

    public static String hex(int rgb) {
        return String.format("%06X", rgb & 0xFFFFFF);
    }

    public static int parseHex(String s) {
        String v = s.trim();
        if (v.startsWith("#")) {
            v = v.substring(1);
        }
        if (!v.matches("[0-9A-Fa-f]{6}")) {
            throw new IllegalArgumentException("Colour is not RRGGBB: " + s);
        }
        return Integer.parseInt(v, 16);
    }

    public static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
