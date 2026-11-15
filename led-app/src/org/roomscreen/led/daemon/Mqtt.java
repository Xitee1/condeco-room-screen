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
 * light with the JSON schema and the card reader as a sensor, both with MQTT discovery.
 *
 *   <prefix>/light/roomscreen_<serial>/led/config    discovery of the LED (retained)
 *   <prefix>/sensor/roomscreen_<serial>/card/config  discovery of the card sensor (retained)
 *   roomscreen/<serial>/status                       online / offline (retained, last will)
 *   roomscreen/<serial>/led/state                    {"state":"ON","brightness":..,"color_mode":"rgb","color":{..}}
 *   roomscreen/<serial>/led/set                      commands from Home Assistant
 *   roomscreen/<serial>/card/state                   last card {"id":"A1B2C3D4","time":"2026-11-13T22:50:09+01:00"} (retained)
 *   <prefix>/switch/roomscreen_<serial>/card_<type>/config   discovery of one switch per card type (retained)
 *   roomscreen/<serial>/card_types/state             {"iso14443a":"ON","iso15693":"OFF","iclass":"OFF","hid":"OFF"} (retained)
 *   roomscreen/<serial>/card_types/<type>/set        ON / OFF from Home Assistant
 *   <prefix>/switch/roomscreen_<serial>/screen/config  discovery of the display switch (retained)
 *   roomscreen/<serial>/screen/state                 ON / OFF (retained)
 *   roomscreen/<serial>/screen/set                   ON / OFF from Home Assistant
 *   <prefix>/switch/roomscreen_<serial>/screen_wake_on_touch/config  discovery of the "wake screen on touch" switch (retained)
 *   roomscreen/<serial>/screen_wake_on_touch/state   ON / OFF (retained)
 *   roomscreen/<serial>/screen_wake_on_touch/set     ON / OFF from Home Assistant
 *   <prefix>/number/roomscreen_<serial>/screen_brightness/config  discovery of the brightness slider (retained)
 *   roomscreen/<serial>/screen_brightness/state      1 to 100 (retained)
 *   roomscreen/<serial>/screen_brightness/set        1 to 100 from Home Assistant
 *   <prefix>/switch/roomscreen_<serial>/beacon/config         discovery of the beacon switch (retained)
 *   <prefix>/text/roomscreen_<serial>/beacon_uuid/config      discovery of the beacon UUID (retained)
 *   <prefix>/number/roomscreen_<serial>/beacon_major/config   discovery of beacon major (retained)
 *   <prefix>/number/roomscreen_<serial>/beacon_minor/config   discovery of beacon minor (retained)
 *   roomscreen/<serial>/beacon/state                 {"on":"ON","uuid":"…","major":1,"minor":1} (retained)
 *   roomscreen/<serial>/beacon/<on|uuid|major|minor>/set   from Home Assistant
 *   <prefix>/sensor/roomscreen_<serial>/<ip|network|wifi_rssi|foreground_app|last_boot>/config
 *                                                    discovery of the diagnostic sensors (retained)
 *   roomscreen/<serial>/device/state                 {"ip":"192.168.1.20","network":"Ethernet","wifi_rssi":null,
 *                                                    "foreground_app":"de.ozerov.fully","last_boot":"…"} (retained)
 *
 * The device block carries firmware and app version ("8.3.14, LED app 0.11"), the serial
 * number and the MAC addresses (as connections), so Home Assistant can link the device.
 */
final class Mqtt implements Led.Listener, Rfid.Listener, Screen.Listener, Beacon.Listener, Device.Listener {
    private static final int KEEP_ALIVE = 60;

    private final Led led;
    private final Rfid rfid;
    private final Screen screen;
    private final Beacon beacon;
    private final Device device;
    private final Store store;
    private final String serial;
    private final Object writeLock = new Object();

    /** Card types: key in topics, bit of reader command M, name in Home Assistant. */
    private static final String[] TYPE_KEYS = {"iso14443a", "iso15693", "iclass", "hid"};
    private static final int[] TYPE_BITS = {Rfid.FORMAT_ISO14443A, Rfid.FORMAT_ISO15693, Rfid.FORMAT_ICLASS, Rfid.FORMAT_HID};
    private static final String[] TYPE_NAMES = {
            "Card type ISO 14443A (Mifare)", "Card type ISO 15693", "Card type HID iClass", "Card type HID Prox",
    };

    private volatile Thread thread;
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean connected;
    private volatile String lastError;
    private volatile String announcedMacs = "";

    Mqtt(Led led, Rfid rfid, Screen screen, Beacon beacon, Device device, Store store, String serial) {
        this.led = led;
        this.rfid = rfid;
        this.screen = screen;
        this.beacon = beacon;
        this.device = device;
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

    private String cardTopic() {
        return baseTopic() + "/card/state";
    }

    private String screenTopic() {
        return baseTopic() + "/screen/state";
    }

    private String screenCommandTopic() {
        return baseTopic() + "/screen/set";
    }

    private String wakeTopic() {
        return baseTopic() + "/screen_wake_on_touch/state";
    }

    private String wakeCommandTopic() {
        return baseTopic() + "/screen_wake_on_touch/set";
    }

    private String brightnessTopic() {
        return baseTopic() + "/screen_brightness/state";
    }

    private String brightnessCommandTopic() {
        return baseTopic() + "/screen_brightness/set";
    }

    private String beaconTopic() {
        return baseTopic() + "/beacon/state";
    }

    private String beaconCommandTopic(String key) {
        return baseTopic() + "/beacon/" + key + "/set";
    }

    private String deviceTopic() {
        return baseTopic() + "/device/state";
    }

    private String typesTopic() {
        return baseTopic() + "/card_types/state";
    }

    private String typeCommandTopic(String key) {
        return baseTopic() + "/card_types/" + key + "/set";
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
        send(subscribePacket(3, baseTopic() + "/card_types/+/set"));
        send(subscribePacket(4, screenCommandTopic()));
        send(subscribePacket(5, wakeCommandTopic()));
        send(subscribePacket(6, brightnessCommandTopic()));
        send(subscribePacket(7, baseTopic() + "/beacon/+/set"));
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
            } else if (topic.equals(brightnessCommandTopic())) {
                final int percent = (int) Math.round(Double.parseDouble(payload.trim()));
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        screen.setBrightness(percent);
                    }
                }, "mqtt-brightness");
                t.setDaemon(true);
                t.start();
            } else if (topic.startsWith(baseTopic() + "/beacon/") && topic.endsWith("/set")) {
                setBeacon(topic.substring((baseTopic() + "/beacon/").length(), topic.length() - "/set".length()),
                        payload.trim());
            } else if (topic.equals(wakeCommandTopic())) {
                screen.setWakeOnTouch("ON".equalsIgnoreCase(payload.trim()));
            } else if (topic.equals(screenCommandTopic())) {
                final boolean wanted = "ON".equalsIgnoreCase(payload.trim());
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        screen.set(wanted);
                    }
                }, "mqtt-screen");
                t.setDaemon(true);
                t.start();
            } else {
                for (int i = 0; i < TYPE_KEYS.length; i++) {
                    if (topic.equals(typeCommandTopic(TYPE_KEYS[i]))) {
                        switchType(TYPE_BITS[i], "ON".equalsIgnoreCase(payload.trim()));
                    }
                }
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

    @Override
    public void onCard(Rfid.Card card) {
        if (!connected) {
            return;
        }
        try {
            publish(cardTopic(), cardJson(card).toString(), true);
        } catch (Exception e) {
            Log.w("MQTT card not sent: " + e.getMessage());
        }
    }

    /** Changes one card type in the reader; runs apart from the MQTT read loop. */
    private void switchType(final int bit, final boolean on) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int current = rfid.formats();
                    if (current < 0) {
                        Integer f = rfid.queryFormats();
                        if (f == null) {
                            throw new IllegalStateException("card reader did not answer");
                        }
                        current = f;
                    }
                    int wanted = on ? current | bit : current & ~bit;
                    if (wanted == current) {
                        onCardTypes(current);
                    } else if (rfid.setFormats(wanted) == null) {
                        throw new IllegalStateException("card reader did not answer");
                    }
                } catch (Exception e) {
                    Log.w("Card type not changed: " + e.getMessage());
                    onCardTypes(rfid.formats());
                }
            }
        }, "mqtt-card-type");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void onScreenChanged(boolean on) {
        if (!connected) {
            return;
        }
        try {
            publish(screenTopic(), on ? "ON" : "OFF", true);
        } catch (Exception e) {
            Log.w("MQTT screen state not sent: " + e.getMessage());
        }
    }

    @Override
    public void onWakeOnTouchChanged(boolean enabled) {
        if (!connected) {
            return;
        }
        try {
            publish(wakeTopic(), enabled ? "ON" : "OFF", true);
        } catch (Exception e) {
            Log.w("MQTT wake screen on touch not sent: " + e.getMessage());
        }
    }

    @Override
    public void onBrightnessChanged(int percent) {
        if (!connected || percent < 0) {
            return;
        }
        try {
            publish(brightnessTopic(), Integer.toString(percent), true);
        } catch (Exception e) {
            Log.w("MQTT screen brightness not sent: " + e.getMessage());
        }
    }

    /** Changes one beacon value from Home Assistant; runs apart from the MQTT read loop. */
    private void setBeacon(final String key, final String value) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (key.equals("on")) {
                        beacon.set("ON".equalsIgnoreCase(value), null, null, null);
                    } else if (key.equals("uuid")) {
                        beacon.set(null, value, null, null);
                    } else if (key.equals("major")) {
                        beacon.set(null, null, (int) Math.round(Double.parseDouble(value)), null);
                    } else if (key.equals("minor")) {
                        beacon.set(null, null, null, (int) Math.round(Double.parseDouble(value)));
                    }
                } catch (Exception e) {
                    Log.w("Beacon not changed: " + e.getMessage());
                    onBeaconChanged(beacon);
                }
            }
        }, "mqtt-beacon");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void onBeaconChanged(Beacon b) {
        if (!connected) {
            return;
        }
        try {
            publish(beaconTopic(), beaconJson(b).toString(), true);
        } catch (Exception e) {
            Log.w("MQTT beacon state not sent: " + e.getMessage());
        }
    }

    private static JSONObject beaconJson(Beacon b) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("on", b.isOn() ? "ON" : "OFF");
        o.put("uuid", Beacon.uuidWithDashes(b.uuid()));
        o.put("major", b.major());
        o.put("minor", b.minor());
        return o;
    }

    @Override
    public void onDeviceChanged(Device d) {
        if (!connected) {
            return;
        }
        try {
            if (!macs(d).equals(announcedMacs)) {
                announce();        // MAC addresses became known: send the device block again
            } else {
                publish(deviceTopic(), d.state().toString(), true);
            }
        } catch (Exception e) {
            Log.w("MQTT device information not sent: " + e.getMessage());
        }
    }

    private static String macs(Device d) {
        return d.macEthernet() + " " + d.macWifi();
    }

    @Override
    public void onCardTypes(int types) {
        if (!connected || types < 0) {
            return;
        }
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < TYPE_KEYS.length; i++) {
                o.put(TYPE_KEYS[i], (types & TYPE_BITS[i]) != 0 ? "ON" : "OFF");
            }
            publish(typesTopic(), o.toString(), true);
        } catch (Exception e) {
            Log.w("MQTT card types not sent: " + e.getMessage());
        }
    }

    static JSONObject cardJson(Rfid.Card c) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", c == null ? JSONObject.NULL : c.id);
        o.put("time", c == null ? JSONObject.NULL : c.isoTime());
        return o;
    }

    private void announce() throws IOException, JSONException {
        String id = "roomscreen_" + serial;
        JSONObject device = new JSONObject();
        device.put("identifiers", new JSONArray().put(id));
        device.put("name", "Room Screen " + serial);
        device.put("manufacturer", "Condeco");
        device.put("model", "Condeco V2 room screen");
        String fw = this.device.firmware();
        device.put("sw_version", (fw.isEmpty() ? "" : fw + ", ") + "LED app " + Main.VERSION);
        device.put("serial_number", serial);
        JSONArray connections = new JSONArray();
        String macEth = this.device.macEthernet();
        String macWifi = this.device.macWifi();
        if (macEth != null) {
            connections.put(new JSONArray().put("mac").put(macEth));
        }
        if (macWifi != null) {
            connections.put(new JSONArray().put("mac").put(macWifi));
        }
        if (connections.length() > 0) {
            device.put("connections", connections);
        }
        announcedMacs = macs(this.device);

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

        JSONObject card = new JSONObject();
        card.put("name", "Last card");
        card.put("unique_id", id + "_card");
        card.put("object_id", id + "_card");
        card.put("icon", "mdi:card-account-details");
        card.put("state_topic", cardTopic());
        card.put("value_template", "{{ value_json.id }}");
        card.put("json_attributes_topic", cardTopic());
        card.put("availability_topic", availabilityTopic());
        card.put("device", device);
        publish(discoveryPrefix() + "/sensor/" + id + "/card/config", card.toString(), true);

        JSONObject scr = new JSONObject();
        scr.put("name", "Screen");
        scr.put("unique_id", id + "_screen");
        scr.put("object_id", id + "_screen");
        scr.put("icon", "mdi:monitor");
        scr.put("command_topic", screenCommandTopic());
        scr.put("state_topic", screenTopic());
        scr.put("availability_topic", availabilityTopic());
        scr.put("device", device);
        publish(discoveryPrefix() + "/switch/" + id + "/screen/config", scr.toString(), true);

        JSONObject wake = new JSONObject();
        wake.put("name", "Wake screen on touch");
        wake.put("unique_id", id + "_screen_wake_on_touch");
        wake.put("object_id", id + "_screen_wake_on_touch");
        wake.put("icon", "mdi:gesture-tap");
        wake.put("command_topic", wakeCommandTopic());
        wake.put("state_topic", wakeTopic());
        wake.put("availability_topic", availabilityTopic());
        wake.put("device", device);
        publish(discoveryPrefix() + "/switch/" + id + "/screen_wake_on_touch/config", wake.toString(), true);

        JSONObject bright = new JSONObject();
        bright.put("name", "Screen brightness");
        bright.put("unique_id", id + "_screen_brightness");
        bright.put("object_id", id + "_screen_brightness");
        bright.put("icon", "mdi:brightness-6");
        bright.put("command_topic", brightnessCommandTopic());
        bright.put("state_topic", brightnessTopic());
        bright.put("min", 1);
        bright.put("max", 100);
        bright.put("step", 1);
        bright.put("unit_of_measurement", "%");
        bright.put("mode", "slider");
        bright.put("availability_topic", availabilityTopic());
        bright.put("device", device);
        publish(discoveryPrefix() + "/number/" + id + "/screen_brightness/config", bright.toString(), true);

        JSONObject bea = new JSONObject();
        bea.put("name", "Bluetooth beacon");
        bea.put("unique_id", id + "_beacon");
        bea.put("object_id", id + "_beacon");
        bea.put("icon", "mdi:bluetooth-audio");
        bea.put("command_topic", beaconCommandTopic("on"));
        bea.put("state_topic", beaconTopic());
        bea.put("value_template", "{{ value_json.on }}");
        bea.put("availability_topic", availabilityTopic());
        bea.put("device", device);
        publish(discoveryPrefix() + "/switch/" + id + "/beacon/config", bea.toString(), true);

        JSONObject uuid = new JSONObject();
        uuid.put("name", "Beacon UUID");
        uuid.put("unique_id", id + "_beacon_uuid");
        uuid.put("object_id", id + "_beacon_uuid");
        uuid.put("icon", "mdi:identifier");
        uuid.put("entity_category", "config");
        uuid.put("command_topic", beaconCommandTopic("uuid"));
        uuid.put("state_topic", beaconTopic());
        uuid.put("value_template", "{{ value_json.uuid }}");
        uuid.put("min", 32);
        uuid.put("max", 36);
        uuid.put("pattern", "^[0-9A-Fa-f]{8}-?[0-9A-Fa-f]{4}-?[0-9A-Fa-f]{4}-?[0-9A-Fa-f]{4}-?[0-9A-Fa-f]{12}$");
        uuid.put("availability_topic", availabilityTopic());
        uuid.put("device", device);
        publish(discoveryPrefix() + "/text/" + id + "/beacon_uuid/config", uuid.toString(), true);

        String[] numKeys = {"major", "minor"};
        String[] numNames = {"Beacon major", "Beacon minor"};
        for (int i = 0; i < numKeys.length; i++) {
            JSONObject num = new JSONObject();
            num.put("name", numNames[i]);
            num.put("unique_id", id + "_beacon_" + numKeys[i]);
            num.put("object_id", id + "_beacon_" + numKeys[i]);
            num.put("icon", "mdi:numeric");
            num.put("entity_category", "config");
            num.put("command_topic", beaconCommandTopic(numKeys[i]));
            num.put("state_topic", beaconTopic());
            num.put("value_template", "{{ value_json." + numKeys[i] + " }}");
            num.put("min", 0);
            num.put("max", 65535);
            num.put("step", 1);
            num.put("mode", "box");
            num.put("availability_topic", availabilityTopic());
            num.put("device", device);
            publish(discoveryPrefix() + "/number/" + id + "/beacon_" + numKeys[i] + "/config", num.toString(), true);
        }

        for (int i = 0; i < TYPE_KEYS.length; i++) {
            JSONObject sw = new JSONObject();
            sw.put("name", TYPE_NAMES[i]);
            sw.put("unique_id", id + "_card_" + TYPE_KEYS[i]);
            sw.put("object_id", id + "_card_" + TYPE_KEYS[i]);
            sw.put("icon", "mdi:card-bulleted-settings");
            sw.put("entity_category", "config");
            sw.put("command_topic", typeCommandTopic(TYPE_KEYS[i]));
            sw.put("state_topic", typesTopic());
            sw.put("value_template", "{{ value_json." + TYPE_KEYS[i] + " }}");
            sw.put("availability_topic", availabilityTopic());
            sw.put("device", device);
            publish(discoveryPrefix() + "/switch/" + id + "/card_" + TYPE_KEYS[i] + "/config", sw.toString(), true);
        }

        String[] diagKeys = {"ip", "network", "wifi_rssi", "foreground_app", "last_boot"};
        String[] diagNames = {"IP address", "Network", "Wi-Fi signal", "Foreground app", "Last boot"};
        String[] diagIcons = {"mdi:ip-network", "mdi:lan", null, "mdi:application", null};
        for (int i = 0; i < diagKeys.length; i++) {
            JSONObject diag = new JSONObject();
            diag.put("name", diagNames[i]);
            diag.put("unique_id", id + "_" + diagKeys[i]);
            diag.put("object_id", id + "_" + diagKeys[i]);
            if (diagIcons[i] != null) {
                diag.put("icon", diagIcons[i]);
            }
            diag.put("entity_category", "diagnostic");
            diag.put("state_topic", deviceTopic());
            diag.put("value_template", "{{ value_json." + diagKeys[i] + " }}");
            if (diagKeys[i].equals("wifi_rssi")) {
                diag.put("device_class", "signal_strength");
                diag.put("unit_of_measurement", "dBm");
                diag.put("state_class", "measurement");
            } else if (diagKeys[i].equals("last_boot")) {
                diag.put("device_class", "timestamp");
            }
            diag.put("availability_topic", availabilityTopic());
            diag.put("device", device);
            publish(discoveryPrefix() + "/sensor/" + id + "/" + diagKeys[i] + "/config", diag.toString(), true);
        }

        publish(availabilityTopic(), "online", true);
        publish(stateTopic(), stateJson(led.state()).toString(), true);
        publish(deviceTopic(), this.device.state().toString(), true);
        if (rfid.last() != null) {
            publish(cardTopic(), cardJson(rfid.last()).toString(), true);
        }
        onCardTypes(rfid.formats());
        publish(screenTopic(), screen.isOn() ? "ON" : "OFF", true);
        publish(wakeTopic(), screen.wakeOnTouch() ? "ON" : "OFF", true);
        if (screen.brightness() >= 0) {
            publish(brightnessTopic(), Integer.toString(screen.brightness()), true);
        }
        publish(beaconTopic(), beaconJson(beacon).toString(), true);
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
