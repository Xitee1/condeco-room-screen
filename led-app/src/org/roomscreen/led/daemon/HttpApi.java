package org.roomscreen.led.daemon;

import org.json.JSONException;
import org.json.JSONObject;
import org.roomscreen.led.LedState;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small HTTP/1.0 JSON API.
 *
 *   GET  /api/led      current state
 *   POST /api/led      change state, body e.g. {"rgb":"FF8000","brightness":128} or {"on":false}
 *   GET  /api/card     last card read by the card reader
 *   GET  /api/screen   display state {"on":true}
 *   POST /api/screen   switch the display, body {"on":false} or {"on":true}; {"wake_on_touch":false}
 *                      stops touches on the dark screen from switching it on; {"touch":true}
 *                      is a touch on the dark screen (sent by the app's black page);
 *                      {"brightness":60} sets the screen brightness in percent (1 to 100)
 *   GET  /api/beacon   Bluetooth beacon {"on":false,"uuid":"…","major":1,"minor":1}
 *   POST /api/beacon   change the beacon, all keys optional: on, uuid (dashes allowed),
 *                      major and minor (0 to 65535)
 *   GET  /api/status   daemon, LED service, card reader, beacon and MQTT status
 *   GET  /api/config   settings (only from this device)
 *   POST /api/config   change settings (only from this device), incl. beacon_on, beacon_uuid,
 *                      beacon_major, beacon_minor
 *
 * Requests from other hosts need the token: header "Authorization: Bearer TOKEN"
 * or query parameter ?token=TOKEN. Requests from 127.0.0.1 need none.
 */
final class HttpApi {
    private static final int MAX_BODY = 8192;

    private final Led led;
    private final Rfid rfid;
    private final Screen screen;
    private final Beacon beacon;
    private final Store store;
    private final Mqtt mqtt;
    private final String serial;
    private final ServerSocket server;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    HttpApi(Led led, Rfid rfid, Screen screen, Beacon beacon, Store store, Mqtt mqtt, String serial,
            int port)
            throws IOException {
        this.led = led;
        this.rfid = rfid;
        this.screen = screen;
        this.beacon = beacon;
        this.store = store;
        this.mqtt = mqtt;
        this.serial = serial;
        this.server = new ServerSocket(port, 16, InetAddress.getByName("0.0.0.0"));
    }

    int port() {
        return server.getLocalPort();
    }

    /** Accepts connections until the process ends. */
    void serve() {
        while (true) {
            try {
                final Socket s = server.accept();
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        handle(s);
                    }
                });
            } catch (IOException e) {
                Log.w("HTTP accept failed: " + e.getMessage());
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                respond(s, 400, error("Bad request"));
                return;
            }
            String method = parts[0];
            String target = parts[1];
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) {
                    headers.put(line.substring(0, c).trim().toLowerCase(), line.substring(c + 1).trim());
                }
            }
            String path = target;
            Map<String, String> query = new HashMap<>();
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                parseQuery(target.substring(q + 1), query);
            }
            int length = 0;
            if (headers.containsKey("content-length")) {
                length = Integer.parseInt(headers.get("content-length"));
            }
            if (length > MAX_BODY) {
                respond(s, 413, error("Body too large"));
                return;
            }
            String body = new String(readBytes(in, length), StandardCharsets.UTF_8);

            boolean local = s.getInetAddress().isLoopbackAddress();
            if (!local && !authorized(headers, query)) {
                respond(s, 401, error("Token missing or wrong"));
                return;
            }
            route(s, method, path, body, local);
        } catch (Exception e) {
            try {
                respond(s, 400, error(e.getClass().getSimpleName() + ": " + e.getMessage()));
            } catch (IOException ignored) {
                // client gone
            }
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // nothing to do
            }
        }
    }

    private void route(Socket s, String method, String path, String body, boolean local)
            throws Exception {
        if (path.equals("/api/led")) {
            if (method.equals("GET")) {
                respond(s, 200, ledJson());
            } else if (method.equals("POST")) {
                JSONObject cmd = body.trim().isEmpty() ? new JSONObject() : new JSONObject(body);
                LedState next = led.state().merge(cmd);
                boolean ok = led.apply(next);
                respond(s, ok ? 200 : 500, ledJson());
            } else {
                respond(s, 405, error("Method not allowed"));
            }
        } else if (path.equals("/api/screen")) {
            if (method.equals("GET")) {
                respond(s, 200, screenJson());
            } else if (method.equals("POST")) {
                JSONObject cmd = new JSONObject(body.trim().isEmpty() ? "{}" : body);
                boolean ok = true;
                if (cmd.has("wake_on_touch")) {
                    screen.setWakeOnTouch(cmd.getBoolean("wake_on_touch"));
                }
                if (cmd.has("brightness")) {
                    ok = screen.setBrightness(cmd.getInt("brightness"));
                }
                if (cmd.optBoolean("touch", false)) {
                    screen.touch();
                } else if (cmd.has("on")) {
                    ok = screen.set(cmd.getBoolean("on"));
                }
                respond(s, ok ? 200 : 500, screenJson());
            } else {
                respond(s, 405, error("Method not allowed"));
            }
        } else if (path.equals("/api/beacon")) {
            if (method.equals("GET")) {
                respond(s, 200, beaconJson());
            } else if (method.equals("POST")) {
                JSONObject cmd = new JSONObject(body.trim().isEmpty() ? "{}" : body);
                boolean ok = setBeacon(cmd, "on", "uuid", "major", "minor");
                respond(s, ok ? 200 : 500, beaconJson());
            } else {
                respond(s, 405, error("Method not allowed"));
            }
        } else if (path.equals("/api/card") && method.equals("GET")) {
            respond(s, 200, Mqtt.cardJson(rfid.last()));
        } else if (path.equals("/api/status") && method.equals("GET")) {
            respond(s, 200, statusJson());
        } else if (path.equals("/api/config")) {
            if (!local) {
                respond(s, 403, error("Settings only from this device"));
            } else if (method.equals("GET")) {
                respond(s, 200, configJson());
            } else if (method.equals("POST")) {
                applyConfig(new JSONObject(body));
                respond(s, 200, configJson());
            } else {
                respond(s, 405, error("Method not allowed"));
            }
        } else {
            respond(s, 404, error("Not found: " + path));
        }
    }

    private boolean authorized(Map<String, String> headers, Map<String, String> query) {
        String token = store.get("api.token");
        if (token.isEmpty()) {
            return false;
        }
        String auth = headers.get("authorization");
        if (auth != null && auth.equals("Bearer " + token)) {
            return true;
        }
        return token.equals(query.get("token"));
    }

    private JSONObject ledJson() throws JSONException {
        JSONObject o = led.state().toJson();
        String err = led.lastError();
        o.put("error", err == null ? JSONObject.NULL : err);
        return o;
    }

    private JSONObject statusJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("version", Main.VERSION);
        o.put("serial", serial);
        o.put("http_port", port());
        String err = led.lastError();
        o.put("led_error", err == null ? JSONObject.NULL : err);
        o.put("mqtt", mqtt.statusJson());
        o.put("card_reader", readerJson());
        o.put("screen", screenJson());
        o.put("beacon", beaconJson());
        return o;
    }

    private JSONObject screenJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("on", screen.isOn());
        o.put("wake_on_touch", screen.wakeOnTouch());
        int b = screen.brightness();
        o.put("brightness", b < 0 ? JSONObject.NULL : b);
        String err = screen.lastError();
        o.put("error", err == null ? JSONObject.NULL : err);
        return o;
    }

    private JSONObject beaconJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("on", beacon.isOn());
        o.put("uuid", Beacon.uuidWithDashes(beacon.uuid()));
        o.put("major", beacon.major());
        o.put("minor", beacon.minor());
        String err = beacon.lastError();
        o.put("error", err == null ? JSONObject.NULL : err);
        return o;
    }

    /** Changes the beacon from the given JSON keys; keys that are missing stay as they are. */
    private boolean setBeacon(JSONObject c, String onKey, String uuidKey, String majorKey, String minorKey)
            throws JSONException {
        if (!c.has(onKey) && !c.has(uuidKey) && !c.has(majorKey) && !c.has(minorKey)) {
            return true;
        }
        return beacon.set(c.has(onKey) ? c.getBoolean(onKey) : null,
                c.has(uuidKey) ? c.getString(uuidKey) : null,
                c.has(majorKey) ? c.getInt(majorKey) : null,
                c.has(minorKey) ? c.getInt(minorKey) : null);
    }

    private JSONObject readerJson() throws JSONException {
        JSONObject r = new JSONObject();
        int f = rfid.formats();
        r.put("card_types", f < 0 ? JSONObject.NULL : f);
        String err = rfid.lastError();
        r.put("error", err == null ? JSONObject.NULL : err);
        r.put("last_card", Mqtt.cardJson(rfid.last()));
        return r;
    }

    private JSONObject configJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("http_port", port());
        o.put("api_token", store.get("api.token"));
        o.put("mqtt_enabled", store.getBool("mqtt.enabled"));
        o.put("mqtt_host", store.get("mqtt.host"));
        o.put("mqtt_port", store.getInt("mqtt.port", 1883));
        o.put("mqtt_user", store.get("mqtt.user"));
        o.put("mqtt_password", store.get("mqtt.password"));
        o.put("mqtt_discovery_prefix", store.get("mqtt.discovery_prefix"));
        o.put("mqtt_base_topic", mqtt.baseTopic());
        o.put("mqtt", mqtt.statusJson());
        o.put("card_reader", readerJson());
        o.put("screen", screenJson());
        o.put("beacon", beaconJson());
        o.put("version", Main.VERSION);
        o.put("serial", serial);
        return o;
    }

    private void applyConfig(JSONObject c) throws Exception {
        String before = mqttSettings();
        if (c.has("mqtt_enabled")) {
            store.set("mqtt.enabled", Boolean.toString(c.getBoolean("mqtt_enabled")));
        }
        if (c.has("mqtt_host")) {
            store.set("mqtt.host", c.getString("mqtt_host").trim());
        }
        if (c.has("mqtt_port")) {
            store.set("mqtt.port", Integer.toString(c.getInt("mqtt_port")));
        }
        if (c.has("mqtt_user")) {
            store.set("mqtt.user", c.getString("mqtt_user").trim());
        }
        if (c.has("mqtt_password")) {
            store.set("mqtt.password", c.getString("mqtt_password"));
        }
        if (c.has("mqtt_discovery_prefix")) {
            store.set("mqtt.discovery_prefix", c.getString("mqtt_discovery_prefix").trim());
        }
        if (c.optBoolean("new_token", false)) {
            store.set("api.token", Store.newToken());
        }
        store.saveConfig();
        Log.i("Settings changed");
        if (!mqttSettings().equals(before)) {
            mqtt.restart();
        }
        if (!setBeacon(c, "beacon_on", "beacon_uuid", "beacon_major", "beacon_minor")) {
            throw new IOException("Beacon not set: " + beacon.lastError());
        }
        if (c.has("card_types")) {
            int wanted = c.getInt("card_types") & 0x0F;
            if (wanted != rfid.formats() && rfid.setFormats(wanted) == null) {
                throw new IOException("Card reader did not answer");
            }
        }
    }

    private String mqttSettings() {
        return store.get("mqtt.enabled") + "|" + store.get("mqtt.host") + "|" + store.get("mqtt.port") + "|"
                + store.get("mqtt.user") + "|" + store.get("mqtt.password") + "|"
                + store.get("mqtt.discovery_prefix");
    }

    private static JSONObject error(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("error", msg);
        } catch (JSONException ignored) {
            // cannot happen for a string
        }
        return o;
    }

    private static void respond(Socket s, int code, JSONObject json) throws IOException {
        byte[] body = (json.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.0 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: application/json\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            default: return "Internal Server Error";
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                b.write(c);
            }
            if (b.size() > 8192) {
                throw new IOException("Header line too long");
            }
        }
        if (c == -1 && b.size() == 0) {
            return null;
        }
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readBytes(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) {
                throw new IOException("Body incomplete");
            }
            off += r;
        }
        return buf;
    }

    private static void parseQuery(String q, Map<String, String> out) throws IOException {
        for (String pair : q.split("&")) {
            int e = pair.indexOf('=');
            if (e > 0) {
                out.put(URLDecoder.decode(pair.substring(0, e), "UTF-8"),
                        URLDecoder.decode(pair.substring(e + 1), "UTF-8"));
            }
        }
    }
}
