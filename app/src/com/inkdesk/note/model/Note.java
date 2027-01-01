package com.inkdesk.note.model;

import com.inkdesk.note.T;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Notebook metadata (note.json). The uuid is the permanent identity; title and folder can change freely. */
public final class Note {
    public static final int PAGE_W = 1860, PAGE_H = 2340;

    public static final class Page {
        public String id = UUID.randomUUID().toString();
        public String template = "blank";
        public int w = PAGE_W, h = PAGE_H;
        /** Background file (PDF or picture) or null. */
        public String asset;
        public int pdfPage;

        public boolean isPdf() { return asset != null && asset.endsWith(".pdf"); }

        public Page copyAs(String newId) {
            Page p = new Page();
            p.id = newId;
            p.template = template;
            p.w = w;
            p.h = h;
            p.asset = asset;
            p.pdfPage = pdfPage;
            return p;
        }
    }

    public static final class Layer {
        public String name;
        public boolean visible = true;
        public Layer(String name) { this.name = name; }
    }

    public String uuid = UUID.randomUUID().toString();
    public String title = "", folder = "";
    public long created, modified;
    /** The last change of what is in the note. modified also moves when only the name or the folder changes. */
    public long content;
    /** When the note was moved to the local trash; 0 = active. */
    public long trashed;
    public int lastPage;
    public final List<Page> pages = new ArrayList<>();
    public final List<Layer> layers = new ArrayList<>();
    /** Replaced as a whole when it changes, because several threads read it. */
    public volatile List<com.inkdesk.note.rec.Recording> recordings = new ArrayList<>();
    /** {name, until}: every name this note ever had. */
    public final JSONArray previousNames;

    public Note() { this(new JSONArray()); }
    private Note(JSONArray names) { previousNames = names; }

    public com.inkdesk.note.rec.Recording recording(String id) {
        for (com.inkdesk.note.rec.Recording r : recordings) if (r.id.equals(id)) return r;
        return null;
    }

    /** The content changed now. */
    public void touch() { content = modified = Math.max(System.currentTimeMillis(), modified + 1); }

    /** "a/b" without empty parts; "" is no folder. */
    public static String cleanFolder(String s) {
        StringBuilder b = new StringBuilder();
        for (String p : s.split("/")) if (!p.trim().isEmpty()) b.append(b.length() > 0 ? "/" : "").append(p.trim());
        return b.toString();
    }

    public JSONObject toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("format", 1).put("uuid", uuid).put("title", title).put("folder", folder)
                    .put("created", created).put("modified", modified).put("trashed", trashed).put("lastPage", lastPage)
                    .put("previousNames", previousNames);
            if (content != modified) o.put("content", content);
            JSONArray ps = new JSONArray(), ls = new JSONArray();
            for (Page p : pages) {
                JSONObject j = new JSONObject().put("id", p.id).put("template", p.template).put("w", p.w).put("h", p.h);
                if (p.asset != null) j.put("asset", p.asset).put("pdfPage", p.pdfPage);
                ps.put(j);
            }
            for (Layer l : layers) ls.put(new JSONObject().put("name", l.name).put("visible", l.visible));
            if (!recordings.isEmpty()) {
                JSONArray rs = new JSONArray();
                for (com.inkdesk.note.rec.Recording r : recordings) rs.put(r.toJson());
                o.put("recordings", rs);
            }
            return o.put("pages", ps).put("layers", ls);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads a note folder. When note.json is damaged it falls back to the previous copy, and at worst to the page files
     * themselves, so handwriting is never hidden because of a bad metadata file. Nothing is deleted.
     */
    public static Note read(File dir) throws IOException, JSONException {
        File meta = new File(dir, "note.json");
        JSONObject o = null;
        try {
            if (meta.exists()) o = new JSONObject(Files.readText(meta));
        } catch (JSONException e) {
            // handled below
        }
        if (o != null && o.optInt("format", 1) > 1) return fromJson(o); // throws: a newer version's note is not damaged
        try {
            if (o != null) {
                Note n = fromJson(o);
                // The time stamp is written a little after the ink; a crash in between must not hide the change from the backup.
                for (Page p : n.pages) {
                    long t = new File(dir, "pages/" + p.id + ".ink").lastModified();
                    if (t > n.modified + 5000) n.content = n.modified = t;
                }
                return n;
            }
        } catch (Exception e) {
            // handled below
        }
        if (meta.exists()) Files.copy(meta, new File(dir, "note.json.damaged-" + System.currentTimeMillis()));
        Note n = null;
        File old = new File(dir, "note.json.bak");
        try {
            if (old.exists()) n = fromJson(new JSONObject(Files.readText(old)));
        } catch (Exception e) {
            // handled below
        }
        if (n == null) {
            n = new Note();
            n.uuid = UUID.fromString(dir.getName()).toString();
            n.title = T.s("恢复的笔记");
            n.created = System.currentTimeMillis();
            n.layers.add(new Layer(T.s("图层 1")));
        }
        java.util.Set<String> known = new java.util.HashSet<>();
        for (Page p : n.pages) known.add(p.id + ".ink");
        File[] ink = new File(dir, "pages").listFiles((d, name) -> name.matches("[0-9a-f-]{36}\\.ink") && !known.contains(name));
        if (ink != null) {
            java.util.Arrays.sort(ink, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
            for (File f : ink) {
                Page p = new Page();
                p.id = f.getName().substring(0, 36);
                n.pages.add(p);
                try {
                    for (Element e : PageLog.parse(Files.readAll(new java.io.FileInputStream(f))).elements)
                        while (n.layers.size() <= e.layer && n.layers.size() < 6) n.layers.add(new Layer(T.s("图层 {0}", (n.layers.size() + 1))));
                } catch (IOException e) {
                    // The page stays listed; opening it reports the problem.
                }
            }
        }
        n.touch();
        Files.writeAtomic(meta, n.toJson().toString().getBytes("UTF-8"));
        return n;
    }

    public static Note fromJson(JSONObject o) throws JSONException {
        if (o.optInt("format", 1) > 1) throw new JSONException("note written by a newer app version");
        JSONArray names = o.optJSONArray("previousNames");
        Note n = new Note(names == null ? new JSONArray() : names);
        n.uuid = UUID.fromString(o.getString("uuid")).toString();
        n.title = o.optString("title");
        n.folder = cleanFolder(o.optString("folder"));
        n.created = o.optLong("created");
        n.modified = o.optLong("modified");
        n.content = o.optLong("content", n.modified);
        n.trashed = o.optLong("trashed");
        n.lastPage = o.optInt("lastPage");
        JSONArray ps = o.getJSONArray("pages");
        for (int i = 0; i < ps.length(); i++) {
            JSONObject j = ps.getJSONObject(i);
            Page p = new Page();
            // Ids become file names, so an imported file must not be able to smuggle in a path.
            p.id = UUID.fromString(j.getString("id")).toString();
            p.template = j.optString("template", "blank");
            p.w = j.optInt("w", PAGE_W);
            p.h = j.optInt("h", PAGE_H);
            p.asset = j.has("asset") ? checkedAsset(j.getString("asset")) : null;
            p.pdfPage = j.optInt("pdfPage");
            n.pages.add(p);
        }
        JSONArray ls = o.optJSONArray("layers");
        for (int i = 0; ls != null && i < ls.length(); i++) {
            Layer l = new Layer(ls.getJSONObject(i).optString("name", T.s("图层")));
            l.visible = ls.getJSONObject(i).optBoolean("visible", true);
            n.layers.add(l);
        }
        if (n.layers.isEmpty()) n.layers.add(new Layer(T.s("图层 1")));
        JSONArray rs = o.optJSONArray("recordings");
        for (int i = 0; rs != null && i < rs.length(); i++) n.recordings.add(com.inkdesk.note.rec.Recording.fromJson(rs.getJSONObject(i)));
        return n;
    }

    public static String checkedAsset(String a) throws JSONException {
        if (!a.matches("[0-9a-f]{64}\\.[a-z0-9]{3,4}")) throw new JSONException("bad asset name");
        return a;
    }
}
