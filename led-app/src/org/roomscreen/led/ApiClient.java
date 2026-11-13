package org.roomscreen.led;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Talks to the LED daemon on this device (no token needed from 127.0.0.1). */
final class ApiClient {
    static final int PORT = 8765;

    private ApiClient() {
    }

    static JSONObject get(String path) throws IOException, JSONException {
        return request("GET", path, null);
    }

    static JSONObject post(String path, JSONObject body) throws IOException, JSONException {
        return request("POST", path, body);
    }

    private static JSONObject request(String method, String path, JSONObject body)
            throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + "/api/" + path).openConnection();
        c.setConnectTimeout(2000);
        c.setReadTimeout(4000);
        c.setRequestMethod(method);
        if (body != null) {
            byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = c.getOutputStream()) {
                o.write(b);
            }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        if (in != null) {
            try (InputStream i = in) {
                byte[] chunk = new byte[1024];
                int n;
                while ((n = i.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                }
            }
        }
        c.disconnect();
        JSONObject o = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
        if (code >= 400) {
            throw new IOException(o.optString("error", "HTTP " + code));
        }
        return o;
    }
}
