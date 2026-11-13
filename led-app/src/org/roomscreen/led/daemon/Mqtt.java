package org.roomscreen.led.daemon;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.roomscreen.led.LedState;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Minimal MQTT 3.1.1 client (QoS 0) that exposes the LED to Home Assistant as a
 * light with the JSON schema and MQTT discovery.
 *
 *   <prefix>/light/roomscreen_<serial>/led/config   discovery (retained)
 *   roomscreen/<serial>/status                      online / offline (retained, last will)
 *   roomscreen/<serial>/led/state                   {"state":"ON","brightness":..,"color_mode":"rgb","color":{..}}
 *   roomscreen/<serial>/led/set                     commands from Home Assistant
 */
final class Mqtt implements Led.Listener {
    private static final int KEEP_ALIVE = 60;

    private final Led led;
    private final Store store;
    private final String serial;
    private final Object writeLock = new Object();

    private volatile Thread thread;
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean connected;
    private volatile String lastError;

    Mqtt(Led led, Store store, String serial) {
        this.led = led;
        this.store = store;
        this.serial = serial;
    }

    String baseTopic() {
        return "roomscreen/" + serial;
    }

    private String commandTopic() {
        return baseTopic() + "/led/set";
    }

    private String stateTopic() {
        return baseTopic() + "/led/state";
    }

    private String availabilityTopic() {
        return baseTopic() + "/status";
    }

    private String discoveryPrefix() {
        String p = store.get("mqtt.discovery_prefix");
        return p.isEmpty() ? "homeassistant" : p;
    }

    JSONObject statusJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("enabled", store.getBool("mqtt.enabled"));
        o.put("connected", connected);
        o.put("error", lastError == null ? JSONObject.NULL : lastError);
        return o;
    }

    synchronized void start() {
        if (!store.getBool("mqtt.enabled") || store.get("mqtt.host").isEmpty()) {
            Log.i("MQTT disabled");
            return;
        }
        final Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "mqtt");
        thread = t;
        t.start();
    }

    synchronized void stop() {
        Thread t = thread;
        thread = null;
        closeSocket();
        if (t != null) {
            t.interrupt();
        }
        connected = false;
        lastError = null;
    }

    void restart() {
        stop();
        start();
    }

    private void loop() {
        int delay = 5;
        while (thread == Thread.currentThread()) {
            try {
                session();
                delay = 5;
            } catch (Exception e) {
                if (thread != Thread.currentThread()) {
                    break;
                }
                lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                Log.w("MQTT disconnected: " + lastError);
            }
            connected = false;
            closeSocket();
            try {
                Thread.sleep(delay * 1000L);
            } catch (InterruptedException e) {
                break;
            }
            delay = Math.min(delay * 2, 60);
        }
    }

    private void session() throws IOException, JSONException {
        String host = store.get("mqtt.host");
        int port = store.getInt("mqtt.port", 1883);
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 10000);
        s.setSoTimeout(KEEP_ALIVE * 2 * 1000);
        socket = s;
        out = new BufferedOutputStream(s.getOutputStream());
        DataInputStream in = new DataInputStream(s.getInputStream());

        send(connectPacket());
        int type = in.readUnsignedByte();
        byte[] ack = readRemaining(in);
        if (type != 0x20 || ack.length < 2) {
            throw new IOException("No CONNACK");
        }
        if (ack[1] != 0) {
            throw new IOException("Connection refused, return code " + ack[1]
                    + (ack[1] == 4 || ack[1] == 5 ? " (user or password wrong)" : ""));
        }
        connected = true;
        lastError = null;
        Log.i("MQTT connected to " + host + ":" + port);

        send(subscribePacket(1, commandTopic()));
        send(subscribePacket(2, discoveryPrefix() + "/status"));
        announce();

        final Socket current = s;
        Thread pinger = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (socket == current && connected) {
                        Thread.sleep(KEEP_ALIVE * 1000L / 2);
                        send(new byte[]{(byte) 0xC0, 0});
                    }
                } catch (Exception ignored) {
                    // session ends, loop() reconnects
                }
            }
        }, "mqtt-ping");
        pinger.setDaemon(true);
        pinger.start();

        while (true) {
            int header = in.readUnsignedByte();
            byte[] body = readRemaining(in);
            if ((header >> 4) == 3) {
                handlePublish(header, body);
            }
        }
    }

    private void handlePublish(int header, byte[] body) {
        int qos = (header >> 1) & 3;
        int topicLen = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
        String topic = new String(body, 2, topicLen, StandardCharsets.UTF_8);
        int pos = 2 + topicLen;
        if (qos > 0) {
            int id = ((body[pos] & 0xFF) << 8) | (body[pos + 1] & 0xFF);
            pos += 2;
            try {
                send(new byte[]{0x40, 2, (byte) (id >> 8), (byte) id});
            } catch (IOException ignored) {
                // reconnect handles it
            }
        }
        String payload = new String(body, pos, body.length - pos, StandardCharsets.UTF_8);
        try {
            if (topic.equals(commandTopic())) {
                led.apply(fromHomeAssistant(led.state(), new JSONObject(payload)));
            } else if (topic.equals(discoveryPrefix() + "/status") && payload.equals("online")) {
                announce();
            }
        } catch (Exception e) {
            Log.w("MQTT command ignored: " + e.getMessage() + " (" + payload + ")");
        }
    }

    static LedState fromHomeAssistant(LedState s, JSONObject c) throws JSONException {
        if (c.has("color")) {
            JSONObject col = c.getJSONObject("color");
            s = s.withRgb(col.optInt("r", s.red()), col.optInt("g", s.green()), col.optInt("b", s.blue()));
        }
        if (c.has("brightness")) {
            s = s.withBrightness(c.getInt("brightness"));
        }
        if (c.has("state")) {
            s = s.withOn("ON".equalsIgnoreCase(c.getString("state")));
        }
        return s;
    }

    @Override
    public void onLedChanged(LedState state) {
        if (!connected) {
            return;
        }
        try {
            publish(stateTopic(), stateJson(state).toString(), true);
        } catch (Exception e) {
            Log.w("MQTT state not sent: " + e.getMessage());
        }
    }

    private void announce() throws IOException, JSONException {
        String id = "roomscreen_" + serial;
        JSONObject device = new JSONObject();
        device.put("identifiers", new JSONArray().put(id));
        device.put("name", "Room Screen " + serial);
        device.put("manufacturer", "Condeco");
        device.put("model", "Condeco V2 room screen");
        device.put("sw_version", Main.VERSION);

        JSONObject cfg = new JSONObject();
        cfg.put("name", "Status LED");
        cfg.put("unique_id", id + "_led");
        cfg.put("object_id", id + "_led");
        cfg.put("schema", "json");
        cfg.put("command_topic", commandTopic());
        cfg.put("state_topic", stateTopic());
        cfg.put("availability_topic", availabilityTopic());
        cfg.put("brightness", true);
        cfg.put("supported_color_modes", new JSONArray().put("rgb"));
        cfg.put("device", device);

        publish(discoveryPrefix() + "/light/" + id + "/led/config", cfg.toString(), true);
        publish(availabilityTopic(), "online", true);
        publish(stateTopic(), stateJson(led.state()).toString(), true);
    }

    private static JSONObject stateJson(LedState s) throws JSONException {
        JSONObject color = new JSONObject();
        color.put("r", s.red());
        color.put("g", s.green());
        color.put("b", s.blue());
        JSONObject o = new JSONObject();
        o.put("state", s.on ? "ON" : "OFF");
        o.put("brightness", s.brightness);
        o.put("color_mode", "rgb");
        o.put("color", color);
        return o;
    }

    // ---- packets ----------------------------------------------------------

    private byte[] connectPacket() throws IOException {
        String user = store.get("mqtt.user");
        String password = store.get("mqtt.password");
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        writeString(v, "MQTT");
        v.write(4);
        int flags = 0x02 | 0x04 | 0x20;          // clean session, will, will retain
        if (!user.isEmpty()) {
            flags |= 0x80;
            if (!password.isEmpty()) {
                flags |= 0x40;
            }
        }
        v.write(flags);
        v.write(KEEP_ALIVE >> 8);
        v.write(KEEP_ALIVE & 0xFF);
        writeString(v, "roomscreen-" + serial);
        writeString(v, availabilityTopic());
        writeString(v, "offline");
        if (!user.isEmpty()) {
            writeString(v, user);
            if (!password.isEmpty()) {
                writeString(v, password);
            }
        }
        return packet(0x10, v.toByteArray());
    }

    private static byte[] subscribePacket(int id, String topic) throws IOException {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        v.write(id >> 8);
        v.write(id & 0xFF);
        writeString(v, topic);
        v.write(0);
        return packet(0x82, v.toByteArray());
    }

    private void publish(String topic, String payload, boolean retain) throws IOException {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        writeString(v, topic);
        v.write(payload.getBytes(StandardCharsets.UTF_8));
        send(packet(0x30 | (retain ? 1 : 0), v.toByteArray()));
    }

    private void send(byte[] packet) throws IOException {
        synchronized (writeLock) {
            OutputStream o = out;
            if (o == null) {
                throw new IOException("Not connected");
            }
            o.write(packet);
            o.flush();
        }
    }

    private static byte[] packet(int header, byte[] body) {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(header);
        int len = body.length;
        do {
            int b = len % 128;
            len /= 128;
            p.write(len > 0 ? b | 0x80 : b);
        } while (len > 0);
        p.write(body, 0, body.length);
        return p.toByteArray();
    }

    private static void writeString(ByteArrayOutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.write(b.length >> 8);
        o.write(b.length & 0xFF);
        o.write(b);
    }

    private static byte[] readRemaining(DataInputStream in) throws IOException {
        int len = 0;
        int mul = 1;
        int b;
        do {
            b = in.readUnsignedByte();
            len += (b & 0x7F) * mul;
            mul *= 128;
        } while ((b & 0x80) != 0);
        byte[] buf = new byte[len];
        in.readFully(buf);
        return buf;
    }

    private void closeSocket() {
        Socket s = socket;
        socket = null;
        out = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // already closed
            }
        }
    }
}
