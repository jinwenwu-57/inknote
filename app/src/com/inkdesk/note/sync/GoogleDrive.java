package com.inkdesk.note.sync;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;

import org.json.JSONArray;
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
import java.util.HashMap;
import java.util.Map;

/**
 * Google Drive v3 with the drive.file scope: the app only sees files it created itself. Everything lives in a
 * folder called "e-tablet". Drive has no compare-and-swap upload, so the revision is checked right before writing.
 */
public final class GoogleDrive implements Cloud {
    public static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    private static final String FIELDS = "id,name,headRevisionId,trashed,parents,mimeType";
    private static final String FOLDER = "application/vnd.google-apps.folder";

    public String api = "https://www.googleapis.com", oauth = "https://oauth2.googleapis.com";
    public int chunk = 4 * 1024 * 1024;

    private final String clientId, clientSecret, refreshToken;
    private String token;
    private long tokenUntil;
    private final Map<String, String> folders = new HashMap<>();

    public GoogleDrive(String clientId, String clientSecret, String refreshToken) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.refreshToken = refreshToken;
    }

    // ---- login: device flow, the user types a short code on any other device ----

    /** Returns {device_code, user_code, verification_url, expires_in, interval}. */
    public static JSONObject startLogin(String oauth, String clientId) throws IOException {
        Http.Reply r = Http.form(oauth + "/device/code", "client_id", clientId, "scope", SCOPE);
        if (r.code != 200) throw new IOException(T.s("Google 没有接受这个 Client ID（HTTP {0}），类型要选“电视和受限输入设备”", r.code));
        return r.json();
    }

    /** Returns the refresh token, or null while the user has not finished yet. */
    public static String pollLogin(String oauth, String clientId, String secret, String deviceCode) throws IOException {
        Http.Reply r = Http.form(oauth + "/token", "client_id", clientId, "client_secret", secret, "device_code", deviceCode,
                "grant_type", "urn:ietf:params:oauth:grant-type:device_code");
        if (r.code == 200) {
            String t = r.json().optString("refresh_token");
            if (t.isEmpty()) throw new IOException(T.s("Google 没有返回长期登录凭证"));
            return t;
        }
        String e = r.json().optString("error");
        if (e.equals("authorization_pending") || e.equals("slow_down")) return null;
        throw new IOException(e.equals("access_denied") ? T.s("你在 Google 页面上拒绝了授权") : T.s("Google 登录失败：{0}", e));
    }

    private synchronized String auth(boolean renew) throws IOException {
        if (renew || token == null || System.currentTimeMillis() > tokenUntil) {
            Http.Reply r = Http.form(oauth + "/token", "client_id", clientId, "client_secret", clientSecret,
                    "grant_type", "refresh_token", "refresh_token", refreshToken);
            if (r.code == 400 || r.code == 401) throw new AuthNeeded(T.s("Google 登录已失效，请重新登录"));
            if (r.code != 200) throw new Http.Status(r.code, T.s("Google 登录服务暂时不可用（HTTP {0}）", r.code));
            token = r.json().optString("access_token");
            tokenUntil = System.currentTimeMillis() + (r.json().optLong("expires_in", 3600) - 120) * 1000;
        }
        return "Bearer " + token;
    }

    private Http.Reply call(String method, String url, JSONObject body) throws IOException {
        byte[] b = body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8);
        for (int i = 0; ; i++) {
            Http.Reply r = b == null ? Http.send(method, url, null, 0, 0, "Authorization", auth(i > 0))
                    : Http.send(method, url, b, 0, b.length, "Authorization", auth(i > 0), "Content-Type", "application/json; charset=UTF-8");
            if (r.code == 401 && i == 0) continue;
            if (r.code == 401) throw new AuthNeeded(T.s("Google 登录已失效，请重新登录"));
            if (r.code >= 400 && r.code != 404) {
                String s = r.text();
                throw new Http.Status(r.code, T.s("Google Drive 返回错误 HTTP {0}：{1}", r.code, s.substring(0, Math.min(200, s.length()))));
            }
            return r;
        }
    }

    private JSONObject ok(Http.Reply r) throws IOException {
        if (r.code == 404) throw new Http.Status(404, T.s("Google Drive 上找不到文件"));
        return r.json();
    }

    // ---- folders ----

    private static String[] split(String path) {
        int i = path.lastIndexOf('/');
        return new String[]{path.substring(0, i), path.substring(i + 1)};
    }

    private String folder(String path, boolean create) throws IOException {
        String known = folders.get(path);
        if (known != null) return known;
        boolean top = path.isEmpty();
        String parent = top ? "root" : folder(split(path)[0], create);
        if (parent == null) return null;
        String name = top ? "e-tablet" : split(path)[1];
        JSONObject f = find(name, parent, true);
        String id = f == null ? null : f.optString("id");
        if (id == null && create) {
            try {
                JSONObject meta = new JSONObject().put("name", name).put("mimeType", FOLDER).put("parents", new JSONArray().put(parent));
                id = ok(call("POST", api + "/drive/v3/files?fields=" + FIELDS, meta)).optString("id");
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }
        if (id != null) folders.put(path, id);
        return id;
    }

    private JSONObject find(String name, String parent, boolean folder) throws IOException {
        String q = "name='" + name.replace("\\", "\\\\").replace("'", "\\'") + "' and '" + parent + "' in parents and trashed=false"
                + " and mimeType" + (folder ? "=" : "!=") + "'" + FOLDER + "'";
        JSONArray a = ok(call("GET", api + "/drive/v3/files?orderBy=createdTime&pageSize=5&q=" + Http.enc(q)
                + "&fields=" + Http.enc("files(" + FIELDS + ")"), null)).optJSONArray("files");
        return a == null || a.length() == 0 ? null : a.optJSONObject(0);
    }

    private static Remote remote(JSONObject o, String path) {
        return new Remote(o.optString("id"), o.optString("headRevisionId"), path);
    }

    // ---- Cloud ----

    @Override public String name() { return "Google Drive"; }

    @Override public Remote create(String path, File f, JSONObject resume) throws IOException {
        // Drive allows several files with one name, so "path taken" has to be checked by hand.
        if (statPath(path) != null) throw new Conflict(T.s("名称已被占用"));
        String[] p = split(path);
        try {
            JSONObject meta = new JSONObject().put("name", p[1]).put("parents", new JSONArray().put(folder(p[0], true)));
            return remote(upload("POST", api + "/upload/drive/v3/files?uploadType=resumable&fields=" + FIELDS, meta, f, resume), path);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override public Remote update(String id, String rev, File f, JSONObject resume) throws IOException {
        Remote now = stat(id);
        if (now == null || !now.rev.equals(rev)) throw new Conflict(T.s("云端版本已变化"));
        return remote(upload("PATCH", api + "/upload/drive/v3/files/" + id + "?uploadType=resumable&fields=" + FIELDS, new JSONObject(), f, resume), null);
    }

    private JSONObject upload(String method, String url, JSONObject meta, File f, JSONObject resume) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long size = in.length(), at = 0;
            String key = method + size + ":" + Dropbox.sha(f);
            String session = key.equals(resume.optString("key")) ? resume.optString("session") : "";
            if (!session.isEmpty()) {
                Http.Reply r = Http.send("PUT", session, new byte[0], 0, 0, "Content-Range", "bytes */" + size);
                if (r.code == 200 || r.code == 201) {
                    resume.remove("key");
                    return r.json();
                }
                if (r.code == 308) at = received(r);
                else session = "";
            }
            if (session.isEmpty()) {
                Http.Reply r = call(method, url, meta);
                session = r.con.getHeaderField("Location");
                if (session == null) throw new Http.Status(r.code, T.s("Google Drive 没有接受上传"));
                try {
                    resume.put("key", key).put("session", session);
                } catch (JSONException e) {
                    throw new IllegalStateException(e);
                }
            }
            byte[] buf = new byte[chunk];
            while (true) {
                int n = (int) Math.min(chunk, size - at);
                in.seek(at);
                in.readFully(buf, 0, n);
                Http.Reply r = Http.send("PUT", session, buf, 0, n, "Content-Range", "bytes " + at + "-" + (at + n - 1) + "/" + size);
                if (r.code == 200 || r.code == 201) {
                    resume.remove("key");
                    return r.json();
                }
                if (r.code != 308) {
                    if (r.code < 500) resume.remove("key");
                    throw new Http.Status(r.code, T.s("Google Drive 上传失败（HTTP {0}）", r.code));
                }
                long next = received(r);
                if (next <= at) throw new Http.Status(308, T.s("Google Drive 上传没有进展"));
                at = next;
            }
        }
    }

    private static long received(Http.Reply r) {
        String range = r.con.getHeaderField("Range");
        return range == null ? 0 : Long.parseLong(range.substring(range.lastIndexOf('-') + 1)) + 1;
    }

    @Override public Remote move(String id, String to) throws IOException {
        Remote there = statPath(to);
        if (there != null && !there.id.equals(id)) throw new Conflict(T.s("名称已被占用"));
        return relocate(id, to);
    }

    @Override public boolean moveKeepsRev() { return true; }

    @Override public boolean moveFolder(String from, String to) throws IOException {
        String id = folder(from, false), there = id == null ? null : folder(to, false);
        if (id == null || there != null && !there.equals(id)) return false;
        relocate(id, to);
        folders.clear();
        return true;
    }

    private Remote relocate(String id, String to) throws IOException {
        String[] p = split(to);
        JSONObject now = ok(call("GET", api + "/drive/v3/files/" + id + "?fields=" + FIELDS, null));
        String target = folder(p[0], true), old = now.optJSONArray("parents") == null ? "" : now.optJSONArray("parents").optString(0);
        String url = api + "/drive/v3/files/" + id + "?fields=" + FIELDS;
        if (!target.equals(old)) url += "&addParents=" + target + (old.isEmpty() ? "" : "&removeParents=" + old);
        try {
            return remote(ok(call("PATCH", url, new JSONObject().put("name", p[1]))), to);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override public Remote copy(String id, String to) throws IOException {
        if (statPath(to) != null) throw new Conflict(T.s("名称已被占用"));
        String[] p = split(to);
        try {
            JSONObject meta = new JSONObject().put("name", p[1]).put("parents", new JSONArray().put(folder(p[0], true)));
            return remote(ok(call("POST", api + "/drive/v3/files/" + id + "/copy?fields=" + FIELDS, meta)), to);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override public Remote stat(String id) throws IOException {
        Http.Reply r = call("GET", api + "/drive/v3/files/" + id + "?fields=" + FIELDS, null);
        if (r.code == 404 || r.json().optBoolean("trashed")) return null;
        return remote(r.json(), null);
    }

    @Override public Remote statPath(String path) throws IOException {
        String[] p = split(path);
        String parent = folder(p[0], false);
        JSONObject o = parent == null ? null : find(p[1], parent, false);
        return o == null ? null : remote(o, path);
    }

    @Override public void download(String id, File to) throws IOException {
        HttpURLConnection c = Http.open("GET", api + "/drive/v3/files/" + id + "?alt=media", "Authorization", auth(false));
        if (c.getResponseCode() == 404) throw new Http.Status(404, T.s("云端的文件已经不在了"));
        if (c.getResponseCode() != 200) throw new Http.Status(c.getResponseCode(), T.s("下载失败（HTTP {0}）", c.getResponseCode()));
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) { Files.pump(in, out); }
    }
}
