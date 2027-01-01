package com.inkdesk.note.sync;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Small HTTP helper. Never logs headers or bodies, because they carry tokens. */
public final class Http {
    public static final class Reply {
        public int code;
        public byte[] body;
        public HttpURLConnection con;

        public String text() { return new String(body, StandardCharsets.UTF_8); }

        public JSONObject json() throws IOException {
            try {
                return new JSONObject(text());
            } catch (JSONException e) {
                throw new IOException(T.s("服务器返回了无法识别的内容（HTTP {0}）", code));
            }
        }
    }

    /** The server answered, but with an error. */
    public static final class Status extends IOException {
        public final int code;
        public Status(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private Http() {}

    /** headers: name, value, name, value... */
    public static Reply send(String method, String url, byte[] body, int from, int len, String... headers) throws IOException {
        HttpURLConnection c = open(method, url, headers);
        if (body != null) {
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(len);
            try (OutputStream o = c.getOutputStream()) { o.write(body, from, len); }
        }
        Reply r = new Reply();
        r.con = c;
        r.code = c.getResponseCode();
        InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
        r.body = in == null ? new byte[0] : Files.readAll(in);
        return r;
    }

    public static HttpURLConnection open(String method, String url, String... headers) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20_000);
        c.setReadTimeout(120_000);
        c.setInstanceFollowRedirects(false);
        try {
            c.setRequestMethod(method);
        } catch (ProtocolException e) {
            c.setRequestMethod("POST");
            c.setRequestProperty("X-HTTP-Method-Override", method);
        }
        for (int i = 0; i < headers.length; i += 2) c.setRequestProperty(headers[i], headers[i + 1]);
        return c;
    }

    public static Reply form(String url, String... kv) throws IOException {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            if (i > 0) s.append('&');
            s.append(enc(kv[i])).append('=').append(enc(kv[i + 1]));
        }
        byte[] b = s.toString().getBytes(StandardCharsets.UTF_8);
        return send("POST", url, b, 0, b.length, "Content-Type", "application/x-www-form-urlencoded");
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
