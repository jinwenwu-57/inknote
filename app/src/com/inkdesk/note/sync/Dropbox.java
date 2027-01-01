package com.inkdesk.note.sync;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;

/** Dropbox HTTP API v2 (app-folder access). */
public final class Dropbox implements Cloud {
    public String api = "https://api.dropboxapi.com", content = "https://content.dropboxapi.com";
    /** Files above this size go through a resumable session. */
    public int chunk = 4 * 1024 * 1024;

    private final String appKey, refreshToken;
    private String token;
    private long tokenUntil;

    public Dropbox(String appKey, String refreshToken) {
        this.appKey = appKey;
        this.refreshToken = refreshToken;
    }

    // ---- login: OAuth 2 code flow with PKCE, no app secret, code copied by the user ----

    public static String newVerifier() {
        byte[] b = new byte[48];
        new java.security.SecureRandom().nextBytes(b);
        return base64Url(b);
    }

    private static String base64Url(byte[] b) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String loginUrl(String appKey, String verifier) {
        String challenge = base64Url(Files.sha256().digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        return "https://www.dropbox.com/oauth2/authorize?client_id=" + Http.enc(appKey)
                + "&response_type=code&token_access_type=offline&code_challenge_method=S256&code_challenge=" + challenge;
    }

    public static String exchange(String api, String appKey, String verifier, String code) throws IOException {
        Http.Reply r = Http.form(api + "/oauth2/token", "grant_type", "authorization_code", "code", code.trim(),
                "client_id", appKey, "code_verifier", verifier);
        String t = r.code == 200 ? r.json().optString("refresh_token") : "";
        if (t.isEmpty()) throw new IOException(T.s("Dropbox 没有接受这个授权码（HTTP {0}），请重新获取一次", r.code));
        return t;
    }

    private synchronized String auth(boolean renew) throws IOException {
        if (renew || token == null || System.currentTimeMillis() > tokenUntil) {
            Http.Reply r = Http.form(api + "/oauth2/token", "grant_type", "refresh_token", "refresh_token", refreshToken, "client_id", appKey);
            if (r.code == 400 || r.code == 401) throw new AuthNeeded(T.s("Dropbox 登录已失效，请重新登录"));
            if (r.code != 200) throw new Http.Status(r.code, T.s("Dropbox 登录服务暂时不可用（HTTP {0}）", r.code));
            token = r.json().optString("access_token");
            tokenUntil = System.currentTimeMillis() + (r.json().optLong("expires_in", 14400) - 300) * 1000;
        }
        return "Bearer " + token;
    }

    // ---- requests ----

    private JSONObject rpc(String route, JSONObject arg) throws IOException {
        byte[] b = arg.toString().getBytes(StandardCharsets.UTF_8);
        for (int i = 0; ; i++) {
            Http.Reply r = Http.send("POST", api + "/2/files/" + route, b, 0, b.length,
                    "Authorization", auth(i > 0), "Content-Type", "application/json");
            if (r.code == 401 && i == 0) continue;
            return check(r);
        }
    }

    private JSONObject push(String route, JSONObject arg, byte[] data, int len) throws IOException {
        for (int i = 0; ; i++) {
            Http.Reply r = Http.send("POST", content + "/2/files/" + route, data, 0, len, "Authorization", auth(i > 0),
                    "Content-Type", "application/octet-stream", "Dropbox-API-Arg", ascii(arg));
            if (r.code == 401 && i == 0) continue;
            return r.code == 200 && (r.body.length == 0 || r.text().trim().equals("null")) ? new JSONObject() : check(r);
        }
    }

    private static JSONObject check(Http.Reply r) throws IOException {
        if (r.code == 200) return r.json();
        if (r.code == 401) throw new AuthNeeded(T.s("Dropbox 登录已失效，请重新登录"));
        String s = r.text();
        if (r.code == 409) {
            String sum = r.json().optString("error_summary");
            if (sum.contains("conflict")) throw new Conflict(sum);
            throw new Http.Status(409, sum);
        }
        throw new Http.Status(r.code, T.s("Dropbox 返回错误 HTTP {0}：{1}", r.code, s.substring(0, Math.min(200, s.length()))));
    }

    /** HTTP headers must be ASCII, so everything else is \\u-escaped. */
    static String ascii(JSONObject o) {
        StringBuilder b = new StringBuilder();
        for (char c : o.toString().toCharArray()) {
            if (c < 0x7f) b.append(c);
            else b.append(String.format("\\u%04x", (int) c));
        }
        return b.toString();
    }

    private static Remote remote(JSONObject o) {
        return new Remote(o.optString("id"), o.optString("rev"), o.optString("path_display"));
    }

    private static JSONObject obj(Object... kv) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- Cloud ----

    @Override public String name() { return "Dropbox"; }

    @Override public Remote create(String path, File f, JSONObject resume) throws IOException {
        return upload(path, obj(".tag", "add"), f, resume);
    }

    @Override public Remote update(String id, String rev, File f, JSONObject resume) throws IOException {
        return upload(id, obj(".tag", "update", "update", rev), f, resume);
    }

    private Remote upload(String path, JSONObject mode, File f, JSONObject resume) throws IOException {
        // strict_conflict: a changed revision is a conflict even when the bytes happen to be equal.
        JSONObject commit = obj("path", path, "mode", mode, "autorename", false, "mute", true, "strict_conflict", true);
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long size = in.length();
            if (size <= chunk) {
                byte[] all = new byte[(int) size];
                in.readFully(all);
                return remote(push("upload", commit, all, all.length));
            }
            String key = size + ":" + sha(f);
            String session = key.equals(resume.optString("key")) ? resume.optString("session") : "";
            long at = session.isEmpty() ? 0 : resume.optLong("offset");
            byte[] buf = new byte[chunk];
            if (session.isEmpty()) {
                in.readFully(buf);
                session = push("upload_session/start", obj("close", false), buf, chunk).optString("session_id");
                at = chunk;
                remember(resume, key, session, at);
            }
            while (size - at > chunk) {
                in.seek(at);
                in.readFully(buf);
                try {
                    push("upload_session/append_v2", obj("cursor", obj("session_id", session, "offset", at), "close", false), buf, chunk);
                } catch (Http.Status e) {
                    resume.remove("key");
                    throw e;
                }
                at += chunk;
                remember(resume, key, session, at);
            }
            in.seek(at);
            int last = (int) (size - at);
            in.readFully(buf, 0, last);
            // A failed finish must not poison the next attempt: a new session is cheap compared to a stuck note.
            resume.remove("key");
            return remote(push("upload_session/finish", obj("cursor", obj("session_id", session, "offset", at), "commit", commit), buf, last));
        }
    }

    private static void remember(JSONObject r, String key, String session, long at) {
        try {
            r.put("key", key).put("session", session).put("offset", at);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha(File f) throws IOException {
        java.security.MessageDigest md = Files.sha256();
        try (InputStream in = new java.security.DigestInputStream(new java.io.FileInputStream(f), md)) {
            byte[] b = new byte[65536];
            while (in.read(b) > 0) { /* digest only */ }
        }
        return Files.hex(md.digest());
    }

    @Override public Remote move(String id, String to) throws IOException {
        parent(to);
        return remote(rpc("move_v2", obj("from_path", id, "to_path", to, "autorename", false)).optJSONObject("metadata"));
    }

    @Override public boolean moveKeepsRev() { return false; }

    @Override public boolean moveFolder(String from, String to) throws IOException {
        try {
            move(from, to);
            return true;
        } catch (Conflict e) {
            return false;
        } catch (Http.Status e) {
            if (e.code == 409 && e.getMessage().contains("not_found")) return false;
            throw e;
        }
    }

    @Override public Remote copy(String id, String to) throws IOException {
        parent(to);
        return remote(rpc("copy_v2", obj("from_path", id, "to_path", to, "autorename", false)).optJSONObject("metadata"));
    }

    private void parent(String path) throws IOException {
        int i = path.lastIndexOf('/');
        if (i <= 0) return;
        try {
            rpc("create_folder_v2", obj("path", path.substring(0, i), "autorename", false));
        } catch (Conflict exists) {
            // fine
        }
    }

    @Override public Remote stat(String id) throws IOException { return statPath(id); }

    @Override public Remote statPath(String path) throws IOException {
        try {
            JSONObject o = rpc("get_metadata", obj("path", path));
            return "file".equals(o.optString(".tag")) ? remote(o) : null;
        } catch (Http.Status e) {
            if (e.code == 409 && e.getMessage().contains("not_found")) return null;
            throw e;
        }
    }

    @Override public void download(String id, File to) throws IOException {
        HttpURLConnection c = Http.open("POST", content + "/2/files/download", "Authorization", auth(false),
                "Dropbox-API-Arg", ascii(obj("path", id)), "Content-Type", "application/octet-stream");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(0);
        c.getOutputStream().close();
        if (c.getResponseCode() == 409) throw new Http.Status(409, T.s("云端的文件已经不在了"));
        if (c.getResponseCode() != 200) throw new Http.Status(c.getResponseCode(), T.s("下载失败（HTTP {0}）", c.getResponseCode()));
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) { Files.pump(in, out); }
    }
}
