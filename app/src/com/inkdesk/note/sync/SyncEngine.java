package com.inkdesk.note.sync;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * One-way backup keyed by note uuid.
 * One note = one cloud file with one permanent file id: content changes update that file, renames and moves move it.
 * Moving needs no upload, so it also happens for notes whose content goes to the cloud only when the user says so.
 * Local deletion only marks the mapping. An unexpected remote change is copied aside before anything is written.
 * What the user sees in the cloud are the PDF copies; the editable originals, needed for a restore, live under NOTES.
 * The mapping is stored locally and as INDEX in the cloud.
 */
public final class SyncEngine {
    public static final String INDEX = "/.inkdesk/index.json", HISTORY = "/.inkdesk/history", CONFLICTS = "/.inkdesk/conflicts", NOTES = "/.inkdesk/notes";

    /** A note as the engine sees it. */
    public static class Item {
        public String uuid, title, folder;
        public long created, modified;
        public boolean deleted;
        public JSONArray previousNames = new JSONArray();
    }

    public interface Source {
        List<Item> items();
        /** Writes a consistent .mohen snapshot and returns its content hash. */
        String snapshot(Item i, File to) throws IOException;
        /** Renders the optional PDF copy; false when PDF copies are switched off. */
        boolean pdf(Item i, File to) throws IOException;
    }

    private final Cloud cloud;
    private final File stateFile, tmpDir;
    private final JSONObject state;
    private final JSONObject notes;
    /** At most one history copy per note in this period. */
    public long historyEveryMs = 24 * 3600_000L;
    public int uploaded, moved, conflicts;
    /** Look whether the files are still in the cloud, even for notes without changes: somebody may have deleted them there. */
    public boolean verify;
    private boolean indexDirty;

    public SyncEngine(Cloud cloud, File stateFile, File tmpDir) throws IOException {
        this.cloud = cloud;
        this.stateFile = stateFile;
        this.tmpDir = tmpDir;
        tmpDir.mkdirs();
        try {
            state = stateFile.exists() ? new JSONObject(Files.readText(stateFile)) : new JSONObject();
            if (!state.has("notes")) state.put("notes", new JSONObject());
            notes = state.getJSONObject("notes");
        } catch (JSONException e) {
            throw new IOException(T.s("同步记录损坏：{0}", stateFile), e);
        }
    }

    private void persist() throws IOException { Files.writeAtomic(stateFile, state.toString().getBytes("UTF-8")); }

    /** Backs up everything that changed. */
    public void run(Source src) throws IOException { run(src, null); }

    /** The same for the notes in only; nothing is done about the others. One failing note does not stop the rest; the first error is rethrown. */
    public void run(Source src, Set<String> only) throws IOException {
        try {
            restoreIndex();
            IOException first = null;
            List<Item> items = new ArrayList<>(src.items());
            if (only != null) items.removeIf(i -> !only.contains(i.uuid));
            Set<String> seen = new HashSet<>();
            for (Item i : items) {
                seen.add(i.uuid);
                try {
                    note(src, i);
                } catch (Cloud.AuthNeeded e) {
                    throw e;
                } catch (IOException e) {
                    if (first == null) first = new IOException(T.s("《{0}》{1}", i.title, e.getMessage()), e);
                } finally {
                    persist();
                }
            }
            if (only == null) for (Iterator<String> it = notes.keys(); it.hasNext(); ) {
                String id = it.next();
                if (!seen.contains(id)) markDeleted(notes.getJSONObject(id));
            }
            saveIndex();
            persist();
            // PDF copies come last so they can never hold up an original.
            for (Item i : items) {
                JSONObject n = notes.optJSONObject(i.uuid);
                if (i.deleted || n == null) continue;
                try {
                    pdf(src, i, n);
                } catch (Cloud.AuthNeeded e) {
                    throw e;
                } catch (IOException e) {
                    if (first == null) first = new IOException(T.s("《{0}》的 PDF：{1}", i.title, e.getMessage()), e);
                } finally {
                    persist();
                }
            }
            saveIndex();
            persist();
            if (first != null) throw first;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** What is known about the copy of one note in the cloud. */
    public static final class Saved {
        /** The time stamp of the version that was uploaded. */
        public long modified;
        /** Where the PDF is, or the original when there is no PDF. */
        public String path;
        private String base, pdfBase;

        /** Whether the cloud still has the note under an old name or in an old folder. */
        public boolean misplaced(String title, String folder) {
            String want = desired(title, folder);
            return !(NOTES + want).equals(base) || pdfBase != null && !want.equals(pdfBase);
        }
    }

    /** For every note with a copy in the cloud. */
    public static java.util.Map<String, Saved> saved(File stateFile) {
        java.util.Map<String, Saved> r = new java.util.HashMap<>();
        try {
            JSONObject all = stateFile.exists() ? new JSONObject(Files.readText(stateFile)).optJSONObject("notes") : null;
            if (all != null) for (Iterator<String> it = all.keys(); it.hasNext(); ) {
                String id = it.next();
                JSONObject n = all.optJSONObject(id);
                if (n == null || !n.has("fileId")) continue;
                Saved s = new Saved();
                JSONObject pdf = n.optJSONObject("pdf");
                boolean has = pdf != null && pdf.has("fileId");
                s.modified = n.optLong("modified");
                s.base = n.optString("base");
                s.pdfBase = has ? pdf.optString("base") : null;
                s.path = (has ? pdf : n).optString("path");
                r.put(id, s);
            }
        } catch (IOException | JSONException e) {
            // Unknown counts as not backed up.
        }
        return r;
    }

    private void markDeleted(JSONObject n) throws JSONException {
        if ("deleted".equals(n.optString("status"))) return;
        n.put("status", "deleted").put("deletedAt", System.currentTimeMillis());
        indexDirty = true;
    }

    /** The folder in the cloud for a folder of the shelf: "" or "/a/b". */
    public static String place(String folder) {
        StringBuilder p = new StringBuilder();
        for (String s : folder.split("/")) if (!s.trim().isEmpty()) p.append('/').append(Files.safeName(s));
        return p.toString();
    }

    private static String desired(String title, String folder) { return place(folder) + "/" + Files.safeName(title); }
    private static String desired(Item i) { return desired(i.title, i.folder); }

    // ---- names and folders only ----

    /**
     * A folder of the shelf got another name or place: the same folder in the cloud follows, with everything in it. When
     * that is impossible, because the target exists, nothing happens here and relocate moves the notes one by one.
     */
    public void moveFolder(String from, String to) throws IOException {
        String a = place(from), b = place(to);
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) return;
        try {
            restoreIndex();
            for (String top : new String[]{NOTES, ""}) {
                List<JSONObject> in = new ArrayList<>(), same = new ArrayList<>();
                for (Iterator<String> it = notes.keys(); it.hasNext(); ) {
                    JSONObject n = notes.getJSONObject(it.next()), s = top.isEmpty() ? n.optJSONObject("pdf") : n;
                    if (s != null && s.optString("base").startsWith(top + a + "/")) in.add(s);
                }
                if (in.isEmpty()) continue;
                if (!cloud.moveKeepsRev()) for (JSONObject s : in) {
                    Cloud.Remote r = s.has("fileId") ? cloud.stat(s.getString("fileId")) : null;
                    if (r != null && r.rev.equals(s.optString("rev"))) same.add(s);
                }
                if (!cloud.moveFolder(top + a, top + b)) continue;
                for (JSONObject s : in) for (String k : new String[]{"base", "path"}) {
                    String p = s.optString(k);
                    if (p.startsWith(top + a + "/")) s.put(k, top + b + p.substring((top + a).length()));
                }
                for (JSONObject s : same) {
                    Cloud.Remote r = cloud.stat(s.getString("fileId"));
                    if (r != null) s.put("rev", r.rev);
                }
                moved++;
                indexDirty = true;
                persist();
            }
            saveIndex();
            persist();
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Puts the cloud files of renamed and moved notes where they belong. Nothing is uploaded, nothing new appears in the cloud. */
    public void relocate(Source src) throws IOException {
        try {
            restoreIndex();
            IOException first = null;
            for (Item i : src.items()) {
                JSONObject n = notes.optJSONObject(i.uuid), pdf = n == null ? null : n.optJSONObject("pdf");
                if (i.deleted || n == null || !n.has("fileId")) continue;
                String want = desired(i);
                boolean a = !(NOTES + want).equals(n.optString("base")), b = pdf != null && pdf.has("fileId") && !want.equals(pdf.optString("base"));
                if (!a && !b) continue;
                try {
                    if (a) place(n, NOTES + want, ".mohen");
                    if (b) place(pdf, want, ".pdf");
                    n.put("name", i.title).put("folder", i.folder).put("previousNames", i.previousNames);
                } catch (Cloud.AuthNeeded e) {
                    throw e;
                } catch (IOException e) {
                    if (first == null) first = new IOException(T.s("《{0}》{1}", i.title, e.getMessage()), e);
                } finally {
                    indexDirty = true;
                    persist();
                }
            }
            saveIndex();
            persist();
            if (first != null) throw first;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Moves one cloud file; when it is not there any more, only its identity is forgotten. */
    private void place(JSONObject s, String want, String ext) throws IOException, JSONException {
        String id = s.getString("fileId");
        Cloud.Remote now = cloud.stat(id);
        if (now == null) {
            lost(s);
            return;
        }
        // Already there: the last run died before it could write that down.
        Cloud.Remote there = cloud.statPath(want + ext);
        Cloud.Remote r = there != null && there.id.equals(id) ? there : free(want, ext, p -> cloud.move(id, p));
        s.put("path", r.path).put("base", want);
        // An unexpected revision stays visible, so that the next upload keeps the foreign version aside.
        if (!r.rev.isEmpty() && now.rev.equals(s.optString("rev"))) s.put("rev", r.rev);
        moved++;
        persist();
    }

    private void note(Source src, Item i) throws IOException, JSONException {
        JSONObject n = notes.optJSONObject(i.uuid);
        if (i.deleted) {
            if (n != null) markDeleted(n);
            return;
        }
        if (n == null) notes.put(i.uuid, n = new JSONObject());
        if (!"present".equals(n.optString("status"))) {
            n.put("status", "present");
            indexDirty = true;
        }
        n.put("created", i.created).put("previousNames", i.previousNames);
        String want = NOTES + desired(i);
        boolean renamed = !want.equals(n.optString("base"));
        if (!renamed && n.has("fileId") && n.optLong("modified") == i.modified && (!verify || there(n))) return;

        File f = new File(tmpDir, i.uuid + ".mohen");
        try {
            String hash = src.snapshot(i, f);
            put(n, want, ".mohen", hash, f, i.uuid);
            n.put("name", i.title).put("folder", i.folder).put("modified", i.modified).put("lastSync", System.currentTimeMillis());
            indexDirty = true;
        } finally {
            f.delete();
        }
    }

    private void pdf(Source src, Item i, JSONObject n) throws IOException, JSONException {
        JSONObject s = n.optJSONObject("pdf");
        String want = desired(i);
        if (s != null && want.equals(s.optString("base")) && n.optString("hash").equals(s.optString("hash")) && (!verify || there(s))) return;
        File f = new File(tmpDir, i.uuid + ".pdf");
        try {
            if (!src.pdf(i, f)) return;
            if (s == null) n.put("pdf", s = new JSONObject());
            put(s, want, ".pdf", n.optString("hash"), f, null);
            indexDirty = true;
        } finally {
            f.delete();
        }
    }

    /** False, with the identity forgotten, when the file is gone. */
    private boolean there(JSONObject s) throws IOException, JSONException {
        if (s.has("fileId") && cloud.stat(s.getString("fileId")) != null) return true;
        if (s.has("fileId")) lost(s);
        return false;
    }

    /** Brings one cloud file in line: moves it if the name changed, then updates it if the content changed. */
    private void put(JSONObject s, String want, String ext, String hash, File f, String uuid) throws IOException, JSONException {
        if (!s.has("resume")) s.put("resume", new JSONObject());
        JSONObject resume = s.getJSONObject("resume");
        if (s.has("fileId") && !want.equals(s.optString("base"))) place(s, want, ext);
        if (s.has("fileId") && hash.equals(s.optString("hash"))) return;

        if (s.has("fileId")) {
            Cloud.Remote now = cloud.stat(s.getString("fileId"));
            if (now == null) {
                lost(s);
            } else {
                String rev = s.optString("rev");
                if (!now.rev.equals(rev)) {
                    // Somebody else changed the cloud copy. Keep that version, then continue on top of it.
                    String base = s.optString("base");
                    keepAside(now.id, CONFLICTS + (base.startsWith(NOTES + "/") ? base.substring(NOTES.length()) : base), ext);
                    conflicts++;
                    rev = now.rev;
                } else if (uuid != null && System.currentTimeMillis() - s.optLong("lastArchive") > historyEveryMs) {
                    keepAside(now.id, HISTORY + "/" + uuid + "/版本", ext);
                    s.put("lastArchive", System.currentTimeMillis());
                }
                Cloud.Remote r = cloud.update(now.id, rev, f, resume);
                s.put("rev", r.rev).put("hash", hash);
                revision(s, r.rev);
                uploaded++;
                return;
            }
        }
        String id = uuid;
        Cloud.Remote r = free(want, ext, p -> {
            try {
                return cloud.create(p, f, resume);
            } catch (Cloud.Conflict e) {
                // Perhaps our own upload from a run that died before it could write the mapping, or from before a reinstall.
                Cloud.Remote there = id == null ? null : cloud.statPath(p);
                if (there == null || !id.equals(uuidOf(there))) throw e;
                return cloud.update(there.id, there.rev, f, resume);
            }
        });
        s.put("fileId", r.id).put("rev", r.rev).put("path", r.path).put("base", want).put("hash", hash)
                .put("lastArchive", System.currentTimeMillis());
        revision(s, r.rev);
        uploaded++;
    }

    /** The cloud file was removed by hand: remember its old identity and upload a new one. */
    private static void lost(JSONObject s) throws JSONException {
        if (!s.has("lostIds")) s.put("lostIds", new JSONArray());
        s.getJSONArray("lostIds").put(s.optString("fileId"));
        s.remove("fileId");
        s.remove("hash");
    }

    private static void revision(JSONObject s, String rev) throws JSONException {
        JSONArray old = s.optJSONArray("revisions"), a = new JSONArray();
        for (int k = old == null ? 0 : Math.max(0, old.length() - 199); old != null && k < old.length(); k++) a.put(old.get(k));
        s.put("revisions", a.put(new JSONObject().put("rev", rev).put("time", System.currentTimeMillis())));
    }

    private interface PathOp { Cloud.Remote at(String path) throws IOException, JSONException; }

    /** Runs op at base.ext, then "base (2).ext", ... until a path is free. */
    private static Cloud.Remote free(String base, String ext, PathOp op) throws IOException, JSONException {
        for (int k = 1; ; k++) {
            String p = base + (k == 1 ? "" : " (" + k + ")") + ext;
            try {
                Cloud.Remote r = op.at(p);
                if (r.path == null || r.path.isEmpty()) r.path = p;
                return r;
            } catch (Cloud.Conflict e) {
                if (k >= 200) throw e;
            }
        }
    }

    private void keepAside(String id, String base, String ext) throws IOException, JSONException {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        free(base + "-" + stamp, ext, p -> cloud.copy(id, p));
    }

    private String uuidOf(Cloud.Remote r) throws IOException {
        File t = new File(tmpDir, "peek-" + System.nanoTime());
        try {
            cloud.download(r.id, t);
            try (ZipInputStream z = new ZipInputStream(new FileInputStream(t))) {
                for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    if (!e.getName().equals("manifest.json")) continue;
                    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                    Files.pump(z, o);
                    return new JSONObject(o.toString("UTF-8")).optString("uuid");
                }
            } catch (JSONException e) {
                return null;
            }
            return null;
        } finally {
            t.delete();
        }
    }

    // ---- mapping copy in the cloud ----

    /** After a reinstall or reset the local mapping is gone; the cloud copy brings back every identity. */
    private void restoreIndex() throws IOException, JSONException {
        if (state.has("indexId")) return;
        Cloud.Remote r = cloud.statPath(INDEX);
        if (r != null) {
            mergeIndex(r);
            state.put("indexId", r.id).put("indexRev", r.rev);
            persist();
        }
    }

    private void mergeIndex(Cloud.Remote r) throws IOException, JSONException {
        File t = new File(tmpDir, "index-in.json");
        try {
            cloud.download(r.id, t);
            JSONObject theirs = new JSONObject(Files.readText(t)).getJSONObject("notes");
            for (Iterator<String> it = theirs.keys(); it.hasNext(); ) {
                String id = it.next();
                if (!notes.has(id)) notes.put(id, theirs.get(id));
            }
        } finally {
            t.delete();
        }
    }

    private void saveIndex() throws IOException, JSONException {
        if (!indexDirty) return;
        File t = new File(tmpDir, "index-out.json");
        try {
            for (int attempt = 0; ; attempt++) {
                Files.writeAtomic(t, new JSONObject().put("format", 1).put("updated", System.currentTimeMillis())
                        .put("notes", notes).toString(1).getBytes("UTF-8"));
                try {
                    Cloud.Remote r = state.has("indexId") ? cloud.update(state.getString("indexId"), state.optString("indexRev"), t, new JSONObject())
                            : cloud.create(INDEX, t, new JSONObject());
                    state.put("indexId", r.id).put("indexRev", r.rev);
                    indexDirty = false;
                    return;
                } catch (Cloud.Conflict e) {
                    if (attempt > 2) throw e;
                    Cloud.Remote r = cloud.statPath(INDEX);
                    state.remove("indexId");
                    if (r != null) {
                        mergeIndex(r);
                        state.put("indexId", r.id).put("indexRev", r.rev);
                    }
                }
            }
        } finally {
            t.delete();
        }
    }

    // ---- restore ----

    public static final class Backup {
        /** folder is null in records from before version 1.10. */
        public String uuid, name, folder, path, fileId;
        public long modified;
        public boolean deletedLocally;
    }

    public List<Backup> backups() throws IOException {
        try {
            restoreIndex();
            List<Backup> r = new ArrayList<>();
            for (Iterator<String> it = notes.keys(); it.hasNext(); ) {
                Backup b = new Backup();
                b.uuid = it.next();
                JSONObject n = notes.getJSONObject(b.uuid);
                if (!n.has("fileId")) continue;
                b.name = n.optString("name");
                b.folder = n.has("folder") ? n.getString("folder") : null;
                b.path = n.optString("path");
                b.fileId = n.getString("fileId");
                b.modified = n.optLong("modified");
                b.deletedLocally = "deleted".equals(n.optString("status"));
                r.add(b);
            }
            return r;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    public void fetch(Backup b, File to) throws IOException { cloud.download(b.fileId, to); }
}
