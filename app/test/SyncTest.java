import com.inkdesk.note.model.Files;
import com.inkdesk.note.sync.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/**
 * Runs the acceptance scenarios of docs/requirements/02 section 7 against in-process imitations of the Dropbox and
 * Google Drive HTTP APIs. This is a simulation: it proves the engine's logic, not behaviour against the real services.
 */
public class SyncTest {
    static int checks;
    static final String N = SyncEngine.NOTES;
    static void check(boolean ok, String what) { checks++; if (!ok) throw new AssertionError("FAILED: " + what); }

    static class F { String id, rev, name, parent, mime = ""; byte[] data = new byte[0]; boolean trashed; }

    static abstract class Fake {
        HttpServer srv; int n = 100; Map<String, F> byId = new LinkedHashMap<>();
        Map<String, ByteArrayOutputStream> sessions = new HashMap<>();
        volatile boolean offline; volatile int failNext; volatile int requests, chunks; List<String> routes = Collections.synchronizedList(new ArrayList<>());
        Fake() throws IOException {
            srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            srv.createContext("/", x -> {
                requests++; String rp = x.getRequestURI().getPath(); routes.add(rp); if (rp.contains("append") || rp.contains("session/")) chunks++;
                try {
                    byte[] in = Files.readAll(x.getRequestBody());
                    if (offline) { x.close(); return; }
                    if (failNext > 0 && x.getRequestURI().getPath().contains("upload")) { failNext--; reply(x, 503, "busy"); return; }
                    handle(x, in);
                } catch (Exception e) { e.printStackTrace(); reply(x, 500, String.valueOf(e)); }
            });
            srv.start();
        }
        String url() { return "http://127.0.0.1:" + srv.getAddress().getPort(); }
        abstract void handle(HttpExchange x, byte[] in) throws Exception;
        abstract Cloud client();
        abstract String pathOf(F f);
        String rev() { return String.format("%012x", ++n); }
        static void reply(HttpExchange x, int code, Object body) throws IOException {
            byte[] b = body instanceof byte[] ? (byte[]) body : body.toString().getBytes("UTF-8");
            x.sendResponseHeaders(code, b.length == 0 ? -1 : b.length); if (b.length > 0) x.getResponseBody().write(b); x.close();
        }
        int pdfs() { int n = 0; for (F f : byId.values()) if (!f.trashed && pathOf(f).endsWith(".pdf")) n++; return n; }
        /** Originals, by the path the user knows. */
        List<String> normal() { List<String> r = new ArrayList<>(); for (F f : byId.values()) { String p = pathOf(f); if (!f.trashed && f.mime.isEmpty() && p.startsWith(N + "/")) r.add(p.substring(N.length())); } Collections.sort(r); return r; }
        /** Everything the user sees outside the .inkdesk folder. */
        List<String> visible() { List<String> r = new ArrayList<>(); for (F f : byId.values()) { String p = pathOf(f); if (!f.trashed && !p.startsWith("/.") && f.mime.isEmpty()) r.add(p); } Collections.sort(r); return r; }
        F at(String path) { for (F f : byId.values()) if (!f.trashed && pathOf(f).equalsIgnoreCase(path)) return f; return null; }
        int under(String prefix) { int k = 0; for (F f : byId.values()) if (f.mime.isEmpty() && pathOf(f).startsWith(prefix)) k++; return k; }
    }

    static class FakeDropbox extends Fake {
        FakeDropbox() throws IOException {}
        String pathOf(F f) { return f.name; }
        Cloud client() { Dropbox d = new Dropbox("key", "refresh"); d.api = d.content = url(); d.chunk = 4096; return d; }
        JSONObject meta(F f) { return new JSONObject().put(".tag", f.mime.isEmpty() ? "file" : "folder").put("id", f.id).put("rev", f.rev).put("path_display", f.name); }
        F find(String p) { return p.startsWith("id:") ? byId.get(p) : at(p); }
        void err(HttpExchange x, String s) throws IOException { reply(x, 409, new JSONObject().put("error_summary", s)); }
        F add(String path, byte[] d) { F f = new F(); f.id = "id:" + (++n); f.rev = rev(); f.name = path; f.data = d; byId.put(f.id, f); return f; }
        void commit(HttpExchange x, JSONObject c, byte[] d) throws IOException {
            check(c.getBoolean("strict_conflict") && !c.getBoolean("autorename"), "safe commit flags");
            String p = c.getString("path"); JSONObject mode = c.getJSONObject("mode"); F f = find(p);
            if (mode.getString(".tag").equals("add")) { if (f != null) { err(x, "path/conflict/file/."); return; } f = add(p, d); }
            else { if (f == null) { err(x, "path/not_found/."); return; } if (!f.rev.equals(mode.getString("update"))) { err(x, "path/conflict/file/."); return; } f.data = d; f.rev = rev(); }
            reply(x, 200, meta(f));
        }
        void handle(HttpExchange x, byte[] in) throws Exception {
            String r = x.getRequestURI().getPath();
            if (r.equals("/oauth2/token")) { reply(x, 200, new JSONObject().put("access_token", "tok").put("expires_in", 14400)); return; }
            check("Bearer tok".equals(x.getRequestHeaders().getFirst("Authorization")), "auth header");
            String h = x.getRequestHeaders().getFirst("Dropbox-API-Arg");
            if (h != null) for (char ch : h.toCharArray()) check(ch < 0x7f, "ascii header");
            JSONObject a = new JSONObject(h != null ? h : new String(in, "UTF-8"));
            switch (r.replace("/2/files/", "")) {
                case "upload": commit(x, a, in); break;
                case "upload_session/start": { String s = "s" + (++n); sessions.put(s, new ByteArrayOutputStream()); sessions.get(s).write(in); reply(x, 200, new JSONObject().put("session_id", s)); break; }
                case "upload_session/append_v2": case "upload_session/finish": {
                    JSONObject c = a.getJSONObject("cursor"); ByteArrayOutputStream s = sessions.get(c.getString("session_id"));
                    if (s == null || s.size() != c.getLong("offset")) { err(x, "incorrect_offset/."); break; }
                    s.write(in); if (r.endsWith("finish")) commit(x, a.getJSONObject("commit"), s.toByteArray()); else reply(x, 200, "null"); break; }
                case "get_metadata": { F f = find(a.getString("path")); if (f == null) err(x, "path/not_found/."); else reply(x, 200, meta(f)); break; }
                case "download": reply(x, 200, find(a.getString("path")).data); break;
                case "create_folder_v2": { if (at(a.getString("path")) != null) { err(x, "path/conflict/folder/."); break; } add(a.getString("path"), new byte[0]).mime = "folder"; reply(x, 200, "{}"); break; }
                case "move_v2": case "copy_v2": { F f = find(a.getString("from_path")); if (at(a.getString("to_path")) != null) { err(x, "to/conflict/file/."); break; }
                    if (f == null) { err(x, "from_lookup/not_found/."); break; }
                    if (r.endsWith("move_v2")) {
                        // Like the real service: everything in a moved folder goes along, and every moved file gets a new revision.
                        String from = f.name, to = a.getString("to_path");
                        for (F c : byId.values()) if (c == f || c.name.startsWith(from + "/")) { c.name = to + c.name.substring(from.length()); c.rev = rev(); }
                    } else f = add(a.getString("to_path"), f.data); reply(x, 200, new JSONObject().put("metadata", meta(f))); break; }
                default: throw new IllegalStateException("unexpected route " + r);
            }
        }
    }

    static class FakeDrive extends Fake {
        Map<String, Object[]> up = new HashMap<>();
        FakeDrive() throws IOException {}
        String pathOf(F f) { if (f.parent == null || f.parent.equals("root")) return ""; F p = byId.get(f.parent); return pathOf(p) + "/" + f.name; }
        Cloud client() { GoogleDrive d = new GoogleDrive("cid", "sec", "refresh"); d.api = d.oauth = url(); d.chunk = 4096; return d; }
        JSONObject meta(F f) { return new JSONObject().put("id", f.id).put("name", f.name).put("headRevisionId", f.rev).put("trashed", f.trashed).put("parents", new JSONArray().put(f.parent)).put("mimeType", f.mime.isEmpty() ? "x/y" : f.mime); }
        F add(JSONObject m) { F f = new F(); f.id = "g" + (++n); f.rev = rev(); f.name = m.getString("name"); f.parent = m.getJSONArray("parents").getString(0); f.mime = m.optString("mimeType"); byId.put(f.id, f); return f; }
        void handle(HttpExchange x, byte[] in) throws Exception {
            String p = x.getRequestURI().getPath(), m = x.getRequestMethod();
            if (x.getRequestHeaders().containsKey("X-HTTP-Method-Override")) m = x.getRequestHeaders().getFirst("X-HTTP-Method-Override");
            Map<String, String> q = new HashMap<>();
            if (x.getRequestURI().getRawQuery() != null) for (String s : x.getRequestURI().getRawQuery().split("&")) { int i = s.indexOf('='); q.put(s.substring(0, i), URLDecoder.decode(s.substring(i + 1), "UTF-8")); }
            if (p.equals("/token")) { reply(x, 200, new JSONObject().put("access_token", "tok").put("expires_in", 3600)); return; }
            if (p.startsWith("/session/")) {
                Object[] s = up.get(p); ByteArrayOutputStream o = (ByteArrayOutputStream) s[0]; o.write(in);
                String range = x.getRequestHeaders().getFirst("Content-Range"); long total = Long.parseLong(range.substring(range.indexOf('/') + 1));
                if (o.size() < total) { if (o.size() > 0) x.getResponseHeaders().add("Range", "bytes=0-" + (o.size() - 1)); reply(x, 308, ""); return; }
                F f = s[1] instanceof F ? (F) s[1] : add((JSONObject) s[1]); f.data = o.toByteArray(); f.rev = rev(); reply(x, 200, meta(f)); return;
            }
            check("Bearer tok".equals(x.getRequestHeaders().getFirst("Authorization")), "auth header");
            String[] seg = p.split("/");
            if (p.startsWith("/upload/")) {
                String u = "/session/" + (++n); up.put(u, new Object[]{new ByteArrayOutputStream(), m.equals("PATCH") ? byId.get(seg[5]) : new JSONObject(new String(in, "UTF-8"))});
                x.getResponseHeaders().add("Location", url() + u); reply(x, 200, ""); return;
            }
            if (p.equals("/drive/v3/files") && m.equals("GET")) {
                JSONArray a = new JSONArray(); String s = q.get("q");
                java.util.regex.Matcher g = java.util.regex.Pattern.compile("name='(.*)' and '(.*)' in parents and trashed=false and mimeType(!?=)'(.*)'").matcher(s); check(g.matches(), "query " + s);
                for (F f : byId.values()) if (!f.trashed && f.name.equals(g.group(1).replace("\\'", "'")) && f.parent.equals(g.group(2)) && f.mime.equals(g.group(4)) == g.group(3).equals("=")) a.put(meta(f));
                reply(x, 200, new JSONObject().put("files", a)); return;
            }
            if (p.equals("/drive/v3/files")) { reply(x, 200, meta(add(new JSONObject(new String(in, "UTF-8"))))); return; }
            F f = byId.get(seg[4]);
            if (f == null) { reply(x, 404, "{}"); return; }
            if (seg.length == 6) { F c = add(new JSONObject(new String(in, "UTF-8"))); c.data = f.data; reply(x, 200, meta(c)); return; }
            if (m.equals("PATCH")) { f.name = new JSONObject(new String(in, "UTF-8")).getString("name"); if (q.containsKey("addParents")) { check(f.parent.equals(q.get("removeParents")), "old parent"); f.parent = q.get("addParents"); } reply(x, 200, meta(f)); return; }
            check(m.equals("GET"), "no delete ever: " + m);
            reply(x, 200, "media".equals(q.get("alt")) ? f.data : meta(f).toString());
        }
    }

    static class Notes implements SyncEngine.Source {
        List<SyncEngine.Item> items = new ArrayList<>(); Map<String, String> body = new HashMap<>(); boolean pdf;
        SyncEngine.Item add(String title, String text) { SyncEngine.Item i = new SyncEngine.Item(); i.uuid = UUID.randomUUID().toString(); i.title = title; i.folder = ""; items.add(i); edit(i, text); return i; }
        void edit(SyncEngine.Item i, String t) { body.put(i.uuid, t); i.modified++; }
        void name(SyncEngine.Item i, String t) { i.previousNames.put(i.title); i.title = t; i.modified++; }
        public List<SyncEngine.Item> items() { return items; }
        public String snapshot(SyncEngine.Item i, File to) throws IOException {
            try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(to))) {
                ZipEntry e = new ZipEntry("manifest.json"); e.setTime(0); z.putNextEntry(e); z.write(new JSONObject().put("uuid", i.uuid).toString().getBytes("UTF-8"));
                e = new ZipEntry("body"); e.setTime(0); z.putNextEntry(e); z.write(body.get(i.uuid).getBytes("UTF-8"));
            }
            return Files.sha256((i.title + i.folder + body.get(i.uuid)).getBytes("UTF-8"));
        }
        public boolean pdf(SyncEngine.Item i, File to) throws IOException { if (pdf) Files.writeAtomic(to, ("pdf " + body.get(i.uuid)).getBytes("UTF-8")); return pdf; }
    }
    static String body(byte[] zip) throws IOException {
        ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip));
        for (ZipEntry e; (e = z.getNextEntry()) != null; ) if (e.getName().equals("body")) { ByteArrayOutputStream o = new ByteArrayOutputStream(); Files.pump(z, o); return o.toString("UTF-8"); }
        return null;
    }

    /** Only what the user chose is uploaded; nothing happens to the others, not even in the records. */
    static void chosen(Fake s, File dir) throws Exception {
        String c = s.client().name() + " chosen: ";
        dir.mkdirs();
        File st = new File(dir, "chosen.json"), tmp = new File(dir, "tmp-chosen");
        Notes n = new Notes();
        SyncEngine.Item x = n.add("X", "x1"), y = n.add("Y", "y1"), z = n.add("Z", "z1");
        new SyncEngine(s.client(), st, tmp).run(n, new HashSet<>(Arrays.asList(x.uuid, z.uuid)));
        check(s.normal().equals(Arrays.asList("/X.mohen", "/Z.mohen")), c + "two of three " + s.normal());
        Map<String, SyncEngine.Saved> have = SyncEngine.saved(st);
        check(have.size() == 2 && have.get(x.uuid).modified == x.modified && !have.containsKey(y.uuid), c + "records " + have);
        n.edit(x, "x2"); n.edit(z, "z2"); n.name(z, "Z new"); n.edit(y, "y2");
        String zid = s.at(N + "/Z.mohen").id, xid = s.at(N + "/X.mohen").id;
        new SyncEngine(s.client(), st, tmp).run(n, Collections.singleton(x.uuid));
        check(body(s.byId.get(xid).data).equals("x2") && body(s.byId.get(zid).data).equals("z1") && s.at(N + "/Z.mohen") != null && s.normal().size() == 2, c + "only the chosen one changes " + s.normal());
        check(SyncEngine.saved(st).get(z.uuid).modified < z.modified, c + "the other one counts as changed");
        int before = s.requests;
        new SyncEngine(s.client(), st, tmp).run(n, Collections.emptySet());
        new SyncEngine(s.client(), st, tmp).run(n, Collections.singleton(x.uuid));
        check(s.requests == before, c + "nothing chosen or nothing new, nothing sent");
        n.items.remove(z);
        new SyncEngine(s.client(), st, tmp).run(n, Collections.singleton(x.uuid));
        check(new JSONObject(Files.readText(st)).getJSONObject("notes").getJSONObject(z.uuid).getString("status").equals("present"), c + "the record of another note stays");
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().equals(Arrays.asList("/X.mohen", "/Y.mohen", "/Z.mohen")), c + "all: the rest follows " + s.normal());
        check(SyncEngine.saved(new File(dir, "none.json")).isEmpty(), c + "no records yet");
    }

    static int folders(Fake s, String path) { int k = 0; for (F f : s.byId.values()) if (!f.trashed && !f.mime.isEmpty() && s.pathOf(f).equals(path)) k++; return k; }
    static SyncEngine eng(Fake s, File st, File tmp) throws IOException { return new SyncEngine(s.client(), st, tmp); }
    static void remove(Fake s, String id) { if (s instanceof FakeDrive) s.byId.get(id).trashed = true; else s.byId.remove(id); }
    static String pdfId(File st, SyncEngine.Item i) throws Exception { return new JSONObject(Files.readText(st)).getJSONObject("notes").getJSONObject(i.uuid).getJSONObject("pdf").getString("fileId"); }

    /** Originals from before the app was renamed end in .inknote: they stay the same files, are updated, renamed and restored. */
    static void oldNames(Fake s, File dir) throws Exception {
        String c = s.client().name() + " old names: ";
        File st = new File(dir, "old.json"), tmp = new File(dir, "tmp-old");
        Notes n = new Notes(); n.pdf = true;
        SyncEngine.Item a = n.add("A", "a1"), b = n.add("B", "b1");
        a.folder = b.folder = "t";
        eng(s, st, tmp).run(n);
        String aid = s.at(N + "/t/A.mohen").id, bid = s.at(N + "/t/B.mohen").id;
        for (F f : s.byId.values()) f.name = f.name.replace(".mohen", ".inknote");
        java.nio.file.Files.write(st.toPath(), new String(java.nio.file.Files.readAllBytes(st.toPath()), "UTF-8").replace(".mohen", ".inknote").getBytes("UTF-8"));
        int files = s.normal().size() + s.visible().size();
        eng(s, st, tmp).run(n);
        check(s.normal().equals(Arrays.asList("/t/A.inknote", "/t/B.inknote")), c + "nothing uploaded again " + s.normal());
        n.edit(a, "a2"); SyncEngine e = eng(s, st, tmp); e.run(n);
        check(e.conflicts == 0 && body(s.byId.get(aid).data).equals("a2") && s.normal().size() + s.visible().size() == files, c + "same file updated " + s.normal());
        n.name(b, "B new"); e = eng(s, st, tmp); e.relocate(n);
        check(s.pathOf(s.byId.get(bid)).equals(N + "/t/B new.mohen") && s.normal().size() == 2 && e.conflicts == 0, c + "renamed with its id " + s.normal());
        check(eng(s, new File(dir, "old2.json"), tmp).backups().size() == 2, c + "both can be restored");
    }

    /** Names, folders and whole folders follow by themselves; the content only goes up when the user says so. */
    static void moves(Fake s, File dir) throws Exception {
        String c = s.client().name() + " moves: ";
        File st = new File(dir, "moves.json"), tmp = new File(dir, "tmp-moves");
        Notes n = new Notes(); n.pdf = true;
        SyncEngine.Item a = n.add("A", "a1"), b = n.add("B", "b1"), d = n.add("D", "d1"), never = n.add("never", "n1");
        a.folder = b.folder = "t"; d.folder = "t/sub"; never.folder = "t";
        Set<String> three = new HashSet<>(Arrays.asList(a.uuid, b.uuid, d.uuid));
        eng(s, st, tmp).run(n, three);
        check(s.visible().equals(Arrays.asList("/t/A.pdf", "/t/B.pdf", "/t/sub/D.pdf")), c + "a folder is a subfolder " + s.visible());
        String aid = s.at(N + "/t/A.mohen").id, bid = s.at(N + "/t/B.mohen").id, apdf = s.at("/t/A.pdf").id, dpdf = s.at("/t/sub/D.pdf").id;
        check(!SyncEngine.saved(st).get(a.uuid).misplaced("A", "t") && SyncEngine.saved(st).get(a.uuid).path.equals("/t/A.pdf"), c + "in place");

        // Move and rename without uploading, although the content has changed as well.
        n.edit(a, "a2"); n.name(a, "A new"); a.folder = "other/deep";
        check(SyncEngine.saved(st).get(a.uuid).misplaced(a.title, a.folder), c + "misplaced is seen");
        byte[] was = s.byId.get(aid).data;
        SyncEngine e = eng(s, st, tmp); e.relocate(n);
        check(s.pathOf(s.byId.get(aid)).equals(N + "/other/deep/A new.mohen") && s.pathOf(s.byId.get(apdf)).equals("/other/deep/A new.pdf"), c + "both files moved, same ids " + s.visible());
        check(e.uploaded == 0 && s.byId.get(aid).data == was && s.at(N + "/t/never.mohen") == null && s.at("/t/never.pdf") == null, c + "no content sent, other notes stay private");
        check(!SyncEngine.saved(st).get(a.uuid).misplaced(a.title, a.folder) && SyncEngine.saved(st).get(a.uuid).modified < a.modified, c + "settled, content still counts as old");
        int before = s.requests; eng(s, st, tmp).relocate(n); check(s.requests == before, c + "nothing to move, nothing sent");
        for (SyncEngine.Backup x : eng(s, new File(dir, "moves2.json"), tmp).backups()) if (x.uuid.equals(a.uuid)) check("other/deep".equals(x.folder) && x.name.equals("A new"), c + "restore knows the new place");
        e = eng(s, st, tmp); e.run(n, Collections.singleton(a.uuid));
        check(body(s.byId.get(aid).data).equals("a2") && e.conflicts == 0 && s.pathOf(s.byId.get(aid)).equals(N + "/other/deep/A new.mohen"), c + "upload after the move, no false conflict");

        // Crash after the move, before it was written down.
        a.folder = "t"; a.modified++;
        s.client().move(aid, N + "/t/A new.mohen");
        eng(s, st, tmp).relocate(n);
        check(s.pathOf(s.byId.get(aid)).equals(N + "/t/A new.mohen") && s.pathOf(s.byId.get(apdf)).equals("/t/A new.pdf"), c + "repeated move finds the file in place " + s.normal());

        // A whole folder renamed: the folder itself changes its name, no empty one stays.
        for (SyncEngine.Item i : n.items) i.folder = i.folder.replaceFirst("^t", "课程");
        e = eng(s, st, tmp); e.moveFolder("t", "课程");
        check(s.visible().equals(Arrays.asList("/课程/A new.pdf", "/课程/B.pdf", "/课程/sub/D.pdf")), c + "folder renamed " + s.visible());
        check(folders(s, "/t") == 0 && folders(s, N + "/t") == 0 && folders(s, "/课程") == 1 && folders(s, N + "/课程") == 1, c + "one folder, not two");
        check(s.byId.get(bid).data != null && s.pathOf(s.byId.get(bid)).equals(N + "/课程/B.mohen") && s.pathOf(s.byId.get(dpdf)).equals("/课程/sub/D.pdf"), c + "same ids in it");
        before = s.requests; eng(s, st, tmp).relocate(n); check(s.requests == before, c + "nothing left to move after the folder");
        n.edit(b, "b2"); e = eng(s, st, tmp); e.run(n, Collections.singleton(b.uuid));
        check(e.conflicts == 0 && body(s.byId.get(bid).data).equals("b2") && s.normal().size() == 3, c + "edit after the folder rename " + e.conflicts);

        // The target exists: the notes move one by one.
        SyncEngine.Item z = n.add("Z", "z"); z.folder = "已有";
        eng(s, st, tmp).run(n, Collections.singleton(z.uuid));
        for (SyncEngine.Item i : n.items) i.folder = i.folder.replaceFirst("^课程", "已有");
        e = eng(s, st, tmp); e.moveFolder("课程", "已有"); e.relocate(n);
        check(s.visible().equals(Arrays.asList("/已有/A new.pdf", "/已有/B.pdf", "/已有/Z.pdf", "/已有/sub/D.pdf")) && s.pathOf(s.byId.get(bid)).equals(N + "/已有/B.mohen"), c + "merged " + s.visible());
        e.moveFolder("nowhere", "x"); e.moveFolder("", "x");
        check(s.visible().size() == 4, c + "unknown folders do nothing");

        // Offline: fails, and the next try does it.
        b.folder = ""; b.modified++; s.offline = true;
        try { eng(s, st, tmp).relocate(n); check(false, "offline must fail"); } catch (IOException expected) { checks++; }
        s.offline = false; eng(s, st, tmp).relocate(n);
        check(s.pathOf(s.byId.get(bid)).equals(N + "/B.mohen") && s.at("/B.pdf") != null, c + "moved out of the folder later");

        // A foreign version is still kept aside when the note was moved in between.
        s.byId.get(bid).data = "foreign".getBytes(); s.byId.get(bid).rev = s.rev();
        b.folder = "t2"; n.edit(b, "b3"); e = eng(s, st, tmp); e.relocate(n); e.run(n, Collections.singleton(b.uuid));
        check(e.conflicts == 1 && body(s.byId.get(bid).data).equals("b3") && s.under("/.inkdesk/conflicts") == 1, c + "foreign change survives a move");

        // Deleted in the cloud by hand: an unchanged note comes back when the user asks for a backup.
        remove(s, bid); remove(s, s.at("/t2/B.pdf").id); remove(s, s.at("/已有/Z.pdf").id);
        eng(s, st, tmp).run(n, new HashSet<>(Arrays.asList(b.uuid, z.uuid)));
        check(s.at(N + "/t2/B.mohen") == null && s.at("/已有/Z.pdf") == null, c + "not noticed without looking");
        e = eng(s, st, tmp); e.verify = true; e.run(n, new HashSet<>(Arrays.asList(b.uuid, z.uuid)));
        check(body(s.at(N + "/t2/B.mohen").data).equals("b3") && s.at("/t2/B.pdf") != null && s.at("/已有/Z.pdf") != null && e.uploaded == 3, c + "uploaded again " + e.uploaded);
        check(pdfId(st, b).equals(s.at("/t2/B.pdf").id), c + "new identity recorded");
        // Moved after it was deleted there: forgotten, so that it shows as not backed up.
        remove(s, s.at(N + "/t2/B.mohen").id); b.folder = "t3"; b.modified++;
        eng(s, st, tmp).relocate(n);
        check(!SyncEngine.saved(st).containsKey(b.uuid), c + "a lost file is not claimed to be there");
        // Deleted notes keep their cloud file where it is.
        z.folder = "elsewhere"; z.deleted = true; eng(s, st, tmp).relocate(n);
        check(s.at(N + "/已有/Z.mohen") != null, c + "trash does not move anything");
        s.srv.stop(0);
    }

    static void scenario(Fake s, File dir) throws Exception {
        String c = s.client().name() + ": ";
        File st = new File(dir, "state.json"), tmp = new File(dir, "tmp");
        Notes n = new Notes();
        SyncEngine.Item a = n.add("Lecture 1", "v0");
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().equals(Arrays.asList("/Lecture 1.mohen")), c + "created " + s.normal());
        String id = s.at(N + "/Lecture 1.mohen").id;

        for (int k = 1; k <= 10; k++) { n.edit(a, "v" + k); new SyncEngine(s.client(), st, tmp).run(n); }
        check(s.normal().size() == 1 && s.at(N + "/Lecture 1.mohen").id.equals(id), c + "ten edits, one file, same id");
        check(body(s.byId.get(id).data).equals("v10"), c + "latest content");

        for (String t : new String[]{"Lecture 1 Revised", "Game Theory", "博弈论 'A'", "Game: Theory?", "Game Theory Final"}) { n.name(a, t); new SyncEngine(s.client(), st, tmp).run(n); }
        check(s.normal().equals(Arrays.asList("/Game Theory Final.mohen")) && s.at(N + "/Game Theory Final.mohen").id.equals(id), c + "five renames, same id " + s.normal());

        a.folder = "课程/2026"; a.modified++;
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().equals(Arrays.asList("/课程/2026/Game Theory Final.mohen")) && s.at(N + s.normal().get(0)).id.equals(id), c + "folder move keeps id");

        int before = s.requests;
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.requests == before, c + "nothing changed, nothing sent");

        SyncEngine.Item b = n.add("Game Theory Final", "other"); b.folder = "课程/2026";
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().size() == 2 && body(s.byId.get(id).data).equals("v10"), c + "same name, two files " + s.normal());

        n.edit(b, "other 2"); b.deleted = true;
        new SyncEngine(s.client(), st, tmp).run(n);
        n.items.remove(b);
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().size() == 2, c + "local delete leaves cloud file");
        check(new JSONObject(Files.readText(st)).getJSONObject("notes").getJSONObject(b.uuid).getString("status").equals("deleted"), c + "marked deleted");

        s.offline = true;
        for (int k = 0; k < 3; k++) {
            n.edit(a, "offline " + k); n.name(a, "Offline " + k);
            try { new SyncEngine(s.client(), st, tmp).run(n); check(false, "offline must fail"); } catch (IOException expected) { checks++; }
        }
        s.offline = false;
        new SyncEngine(s.client(), st, tmp).run(n);
        check(s.byId.get(id).data.length > 0 && body(s.byId.get(id).data).equals("offline 2") && s.pathOf(s.byId.get(id)).endsWith("/Offline 2.mohen"), c + "offline edits merged");
        check(s.normal().size() == 2, c + "no duplicates after offline");

        // Foreign change in the cloud is preserved before our update.
        s.byId.get(id).data = "foreign".getBytes(); s.byId.get(id).rev = s.rev();
        n.edit(a, "mine"); SyncEngine e = new SyncEngine(s.client(), st, tmp); e.run(n);
        boolean kept = false; for (F f : s.byId.values()) kept |= new String(f.data).equals("foreign") && s.pathOf(f).startsWith("/.inkdesk/conflicts");
        check(kept && e.conflicts == 1 && body(s.byId.get(id).data).equals("mine"), c + "conflict copy kept");

        // History copy of the previous version.
        n.edit(a, "newer"); e = new SyncEngine(s.client(), st, tmp); e.historyEveryMs = -1; e.run(n);
        check(s.under("/.inkdesk/history/" + a.uuid) == 1, c + "history snapshot");

        // Reinstall: local mapping lost, identity comes back from the cloud index.
        st.delete(); n.edit(a, "after reinstall"); new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().size() == 2 && body(s.byId.get(id).data).equals("after reinstall"), c + "mapping rebuilt from cloud");
        JSONObject m = new JSONObject(Files.readText(st)).getJSONObject("notes");
        check(m.has(b.uuid) && m.getJSONObject(a.uuid).getString("fileId").equals(id), c + "all identities back");

        // Crash between upload and saving the mapping; and index lost as well.
        List<String> ix = new ArrayList<>(); for (F f : s.byId.values()) if (s.pathOf(f).startsWith("/.inkdesk/index")) ix.add(f.id); s.byId.keySet().removeAll(ix); st.delete();
        n.edit(a, "crash"); new SyncEngine(s.client(), st, tmp).run(n);
        check(s.normal().size() == 2 && body(s.byId.get(id).data).equals("crash"), c + "own file recognised by uuid");

        // Large file, connection breaks midway, resumes in the next run without resending everything.
        StringBuilder big = new StringBuilder(); Random r = new Random(1); for (int k = 0; k < 60000; k++) big.append((char) (33 + r.nextInt(90)));
        n.edit(a, big.toString()); s.failNext = 0;
        Cloud flaky = s.client(); s.routes.clear(); s.chunks = 0;
        Thread cut = new Thread(() -> { for (int w = 0; w < 5000 && s.chunks < 4; w++) try { Thread.sleep(1); } catch (InterruptedException x) { return; } s.offline = true; });
        cut.start();
        try { new SyncEngine(flaky, st, tmp).run(n); } catch (IOException expected) { checks++; }
        cut.join(); s.offline = false; s.routes.clear();
        new SyncEngine(s.client(), st, tmp).run(n);
        check(body(s.byId.get(id).data).equals(big.toString()), c + "large upload intact");
        long sent = s.routes.stream().filter(x -> x.contains("append") || x.contains("session/")).count();
        check(sent < 13, c + "resumed, chunks in second run: " + sent);

        // PDF copies, separate from originals.
        n.pdf = true; new SyncEngine(s.client(), st, tmp).run(n);
        check(s.pdfs() == 1 && s.normal().size() == 2, c + "pdf copy");
        n.edit(a, "x"); n.name(a, "Last"); new SyncEngine(s.client(), st, tmp).run(n);
        check(s.pdfs() == 1 && s.at("/课程/2026/Last.pdf") != null, c + "pdf follows rename");

        check(s.visible().equals(Arrays.asList("/课程/2026/Last.pdf")), c + "only the pdf is visible " + s.visible());

        // Backups made up to 1.4 had the originals next to the PDFs: they are moved, not uploaded again.
        s.client().move(id, "/课程/2026/Last.mohen");
        JSONObject old = new JSONObject(Files.readText(st)); old.getJSONObject("notes").getJSONObject(a.uuid).put("base", "/课程/2026/Last");
        Files.writeAtomic(st, old.toString().getBytes("UTF-8"));
        check(s.visible().size() == 2, c + "old layout");
        e = new SyncEngine(s.client(), st, tmp); e.run(n);
        check(s.visible().equals(Arrays.asList("/课程/2026/Last.pdf")) && s.pathOf(s.byId.get(id)).equals(N + "/课程/2026/Last.mohen") && e.uploaded == 0 && e.moved == 1, c + "old layout tidied");

        // Restore list. b is unknown by now: its mapping was destroyed on both sides above (its file is still there).
        List<SyncEngine.Backup> bs = new SyncEngine(s.client(), new File(dir, "fresh.json"), tmp).backups();
        check(bs.size() == 1, c + "restore list " + bs.size());
        File out = new File(dir, "restored"); for (SyncEngine.Backup x : bs) if (x.uuid.equals(a.uuid)) new SyncEngine(s.client(), st, tmp).fetch(x, out);
        check(body(Files.readAll(new FileInputStream(out))).equals("x"), c + "restored content");
        s.srv.stop(0);
    }

    /** args: data dir, optional "dropbox" or "drive" to run just one. */
    public static void main(String[] a) {
        try {
            String which = a.length > 1 ? a[1] : "both";
            File dir = new File(a[0], which);
            Files.deleteTree(dir);
            for (String w : which.equals("both") ? new String[]{"dropbox", "drive"} : new String[]{which}) {
                File d = new File(dir, w);
                d.mkdirs();
                scenario(w.equals("dropbox") ? new FakeDropbox() : new FakeDrive(), d);
                chosen(w.equals("dropbox") ? new FakeDropbox() : new FakeDrive(), d);
                moves(w.equals("dropbox") ? new FakeDropbox() : new FakeDrive(), d);
                oldNames(w.equals("dropbox") ? new FakeDropbox() : new FakeDrive(), d);
            }
            System.out.println("SyncTest (simulated " + which + "): " + checks + " checks passed");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
