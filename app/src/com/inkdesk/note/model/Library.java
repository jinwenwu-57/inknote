package com.inkdesk.note.model;

import com.inkdesk.note.T;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * All notebooks, stored as notes/<uuid>/{note.json, pages/<id>.ink, assets/<sha256>.<ext>}.
 * Every file write goes through the single io thread, so a snapshot taken on that thread is always consistent.
 */
public final class Library {
    private static final String TAG = "Mohen";
    private static Library instance;

    public final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "note-io"));
    private final Map<String, Note> notes = new LinkedHashMap<>();
    private final File root, folderFile;
    /** Folders that exist even when no note is in them. */
    private final Set<String> kept = new TreeSet<>();
    /** Set when a write failed, so the UI can warn instead of pretending everything is saved. */
    public volatile String saveError;
    public volatile Runnable onChanged;

    public static synchronized Library get(Context c) {
        if (instance == null) instance = new Library(new File(c.getApplicationContext().getFilesDir(), "notes"));
        return instance;
    }

    private Library(File root) {
        this.root = root;
        folderFile = new File(root.getParentFile(), "folders.txt");
        try {
            if (folderFile.exists()) for (String s : Files.readText(folderFile).split("\n")) if (!s.isEmpty()) kept.add(s);
        } catch (IOException e) {
            Log.e(TAG, "folder list", e); // folders with notes in them are still known
        }
        root.mkdirs();
        File[] dirs = root.listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            if (d.getName().startsWith("tmp-")) {
                Files.deleteTree(d);
                continue;
            }
            File meta = new File(d, "note.json");
            // An import that was interrupted. Anything written with a pen comes after note.json.
            if (!meta.exists() && empty(new File(d, "pages"))) {
                Files.deleteTree(d);
                continue;
            }
            try {
                Note n = Note.read(d);
                if (n.pages.isEmpty()) n.pages.add(new Note.Page());
                notes.put(n.uuid, n);
            } catch (IOException | JSONException | RuntimeException e) {
                Log.e(TAG, "cannot read note " + d.getName() + " (files are kept)", e);
            }
        }
    }

    private static boolean empty(File dir) {
        String[] l = dir.list();
        return l == null || l.length == 0;
    }

    // ---- queries ----

    public synchronized Note find(String uuid) { return notes.get(uuid); }

    public synchronized List<Note> all(boolean trashed) {
        List<Note> r = new ArrayList<>();
        for (Note n : notes.values()) if ((n.trashed != 0) == trashed) r.add(n);
        return r;
    }

    /** Every folder with its parents: "a", "a/b". */
    public synchronized Set<String> folders() {
        Set<String> all = new HashSet<>(kept), r = new TreeSet<>();
        for (Note n : notes.values()) if (n.trashed == 0 && !n.folder.isEmpty()) all.add(n.folder);
        for (String f : all) for (int i = f.length(); i > 0; i = f.lastIndexOf('/', i - 1)) r.add(f.substring(0, i));
        return r;
    }

    public static boolean inside(String folder, String parent) { return folder.equals(parent) || folder.startsWith(parent + "/"); }

    /** The notes in a folder and its subfolders. */
    public synchronized List<Note> in(String folder) {
        List<Note> r = new ArrayList<>();
        for (Note n : notes.values()) if (n.trashed == 0 && inside(n.folder, folder)) r.add(n);
        return r;
    }

    /** Makes a folder stay when the last note leaves it. */
    public void keepFolder(String f) {
        synchronized (this) { if (f.isEmpty() || !kept.add(f)) return; }
        saveFolders();
    }

    /** Takes folders without notes off the shelf. */
    public void dropFolder(String f) {
        synchronized (this) { kept.removeIf(k -> inside(k, f)); }
        saveFolders();
    }

    private void saveFolders() {
        String s;
        synchronized (this) { s = String.join("\n", kept); }
        write("folders", () -> Files.writeAtomic(folderFile, s.getBytes("UTF-8")));
    }

    /** Renames or moves a folder with everything in it. */
    public void moveFolder(String from, String to) {
        List<Note> in = in(from);
        synchronized (this) {
            List<String> old = new ArrayList<>();
            for (String k : kept) if (inside(k, from)) old.add(k);
            kept.removeAll(old);
            for (String k : old) kept.add(to + k.substring(from.length()));
            kept.add(to);
        }
        saveFolders();
        for (Note n : in) set(n, n.title, to + n.folder.substring(from.length()));
        changed();
    }

    public File dir(Note n) { return new File(root, n.uuid); }
    public File pageFile(Note n, Note.Page p) { return new File(dir(n), "pages/" + p.id + ".ink"); }
    public File asset(Note n, String name) { return new File(dir(n), "assets/" + name); }

    // ---- changes ----

    /** A new note with one page of the template, on the shelf at once. */
    public Note create(String title, String folder, String template) {
        Note n = draft(title, folder);
        Note.Page p = new Note.Page();
        p.template = template;
        n.pages.add(p);
        add(n);
        return n;
    }

    /** Puts a finished draft on the shelf. */
    public void add(Note n) {
        synchronized (this) { notes.put(n.uuid, n); }
        save(n);
    }

    /** A note nobody sees yet: it has no pages and no note.json, so an import that dies leaves nothing behind. */
    public Note draft(String title, String folder) {
        Note n = new Note();
        n.title = title;
        n.folder = Note.cleanFolder(folder);
        n.created = System.currentTimeMillis();
        n.layers.add(new Note.Layer(T.s("图层 1")));
        new File(dir(n), "pages").mkdirs();
        new File(dir(n), "assets").mkdirs();
        return n;
    }

    /** Content or metadata changed: persist note.json and tell the sync scheduler. */
    public void save(Note n) {
        n.touch();
        saveQuietly(n);
        changed();
    }

    private void changed() {
        Runnable r = onChanged;
        if (r != null) r.run();
    }

    /** Another name or folder for the same note: its identity and its content stay. */
    public void place(Note n, String title, String folder) {
        String f = Note.cleanFolder(folder);
        if (title.equals(n.title) && f.equals(n.folder)) return;
        keepFolder(n.folder);
        set(n, title, f);
        changed();
    }

    private void set(Note n, String title, String folder) {
        if (!title.equals(n.title)) try {
            n.previousNames.put(new JSONObject().put("name", n.title).put("until", System.currentTimeMillis()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        n.title = title;
        n.folder = folder;
        n.modified = Math.max(System.currentTimeMillis(), n.modified + 1);
        saveQuietly(n);
    }

    /** For things that are not note content, such as the last page viewed. */
    public void saveQuietly(Note n) {
        String json = n.toJson().toString();
        write("note " + n.uuid, () -> {
            if (!dir(n).isDirectory()) return; // purged meanwhile
            File f = new File(dir(n), "note.json");
            // Once per run, keep the copy this run started from.
            if (copied.add(n.uuid) && f.exists()) Files.writeAtomic(new File(dir(n), "note.json.bak"), Files.readAll(new FileInputStream(f)));
            Files.writeAtomic(f, json.getBytes("UTF-8"));
        });
    }

    private final Set<String> copied = new HashSet<>();

    public interface IoJob { void run() throws IOException; }

    /** Page files; io thread only. */
    public final PageWriter pages = new PageWriter();
    /** Whole-file jobs that failed, by what they write: only the newest one matters. */
    private final Map<String, IoJob> failed = new LinkedHashMap<>();
    private boolean retrying;

    public void write(IoJob job) { write(null, job); }

    /** Runs a job on the io thread. Whatever could not be saved is tried again until it is, and only then the warning ends. */
    private void write(String key, IoJob job) {
        io.execute(() -> {
            if (key != null) failed.remove(key);
            attempt(key, job);
            settleErrors();
        });
    }

    private void attempt(String key, IoJob job) {
        try {
            job.run();
        } catch (IOException | RuntimeException e) {
            if (key != null) failed.put(key, job);
            saveError = String.valueOf(e.getMessage());
            Log.e(TAG, "SAVE FAILED", e);
        }
    }

    private void settleErrors() {
        if (failed.isEmpty() && pages.isEmpty()) {
            saveError = null;
            return;
        }
        if (retrying) return;
        retrying = true;
        later.schedule(() -> io.execute(() -> {
            retrying = false;
            attempt(null, pages::retryAll);
            Map<String, IoJob> again = new LinkedHashMap<>(failed);
            failed.clear();
            for (Map.Entry<String, IoJob> e : again.entrySet()) attempt(e.getKey(), e.getValue());
            settleErrors();
        }), 3, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Edits of a page that are not in its file yet because writing failed. */
    List<Edit> unsaved(Note n, Note.Page p) throws IOException {
        try {
            return io.submit(() -> pages.waiting(pageFile(n, p))).get();
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IOException(e);
        }
    }

    public void append(Note n, Note.Page p, Edit e) {
        write(() -> pages.append(pageFile(n, p), e));
        // The ink is safe with that. note.json only gets a new time stamp, so it is written at most every 2 s.
        n.touch();
        synchronized (stale) {
            if (!stale.add(n)) return;
        }
        later.schedule(() -> {
            synchronized (stale) { stale.remove(n); }
            save(n);
        }, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    private final Set<Note> stale = new HashSet<>();
    private final java.util.concurrent.ScheduledExecutorService later = Executors.newSingleThreadScheduledExecutor();

    public void rename(Note n, String title) { place(n, title, n.folder); }

    public void trash(Note n, boolean yes) {
        if (yes) keepFolder(n.folder);
        n.trashed = yes ? System.currentTimeMillis() : 0;
        save(n);
    }

    /** Permanently removes the local copy. Cloud copies are never touched. */
    public void purge(Note n) {
        synchronized (this) { notes.remove(n.uuid); }
        io.execute(() -> {
            for (Note.Page p : n.pages) pages.forget(pageFile(n, p));
            failed.remove("note " + n.uuid);
            Files.deleteTree(dir(n));
        });
    }

    /** Copies bytes into the note, named by content, and returns the asset name. */
    public String addAsset(Note n, byte[] data, String ext) throws IOException {
        String name = Files.sha256(data) + "." + ext;
        File f = asset(n, name);
        if (!f.exists()) Files.writeAtomic(f, data);
        return name;
    }

    /** The same for a file of any size; the file is copied. */
    public String addAsset(Note n, File data, String ext) throws IOException {
        java.security.MessageDigest md = Files.sha256();
        File tmp = new File(dir(n), "assets/incoming-" + UUID.randomUUID());
        try {
            try (InputStream in = new FileInputStream(data); FileOutputStream file = new FileOutputStream(tmp)) {
                OutputStream out = new java.security.DigestOutputStream(file, md);
                Files.pump(in, out);
                out.flush();
                file.getFD().sync();
            }
            String name = Files.hex(md.digest()) + "." + ext;
            File f = asset(n, name);
            if (!f.exists() && !tmp.renameTo(f)) throw new IOException(T.s("无法保存 {0}", name));
            return name;
        } finally {
            tmp.delete();
        }
    }

    /** Makes sure elements pasted from another note find their pictures and recordings here. */
    public void copyAssets(File fromDir, Note to, List<Element> els) throws IOException {
        for (Element e : els) {
            if (e instanceof SoundEl) copyRecording(fromDir, to, ((SoundEl) e).rec);
            if (!(e instanceof ImageEl)) continue;
            File dst = asset(to, ((ImageEl) e).asset), src = new File(fromDir, "assets/" + dst.getName());
            if (!dst.exists() && src.exists()) Files.copy(src, dst);
        }
    }

    private void copyRecording(File fromDir, Note to, String id) throws IOException {
        Note from = find(fromDir.getName());
        if (from == null || from == to || to.recording(id) != null) return;
        com.inkdesk.note.rec.Recording r = from.recording(id);
        if (r == null) return;
        for (String a : new String[]{r.audio, r.data}) {
            if (a != null && !asset(to, a).exists()) Files.copy(asset(from, a), asset(to, a));
        }
        List<com.inkdesk.note.rec.Recording> l = new ArrayList<>(to.recordings);
        l.add(r.copy());
        to.recordings = l;
        save(to);
    }

    /** Waits until everything queued so far is on disk. */
    public void flush() {
        try {
            io.submit(() -> {}).get();
        } catch (Exception e) {
            Log.e(TAG, "flush", e);
        }
    }

    // ---- .mohen container (.inknote before the app was renamed): zip of manifest.json, note.json, pages, assets ----

    private Set<String> usedAssets(Note n, Map<String, byte[]> pages) throws IOException {
        Set<String> used = new HashSet<>();
        for (Note.Page p : n.pages) if (p.asset != null) used.add(p.asset);
        // A lost sound file must not stop the backup of everything else.
        for (com.inkdesk.note.rec.Recording r : n.recordings)
            for (String a : new String[]{r.audio, r.data}) if (a != null && asset(n, a).exists()) used.add(a);
        for (byte[] d : pages.values())
            for (Element e : PageLog.parse(d).elements) if (e instanceof ImageEl) used.add(((ImageEl) e).asset);
        return used;
    }

    /**
     * Writes a consistent snapshot and returns its content hash. The hash covers what the note contains and is
     * independent of zip details, so an unchanged note is never uploaded twice.
     */
    public String export(Note n, OutputStream target) throws IOException {
        try {
            return io.submit(() -> exportNow(n, target)).get();
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException(e.getCause());
        } catch (InterruptedException e) {
            throw new IOException(e);
        }
    }

    /** Writes the container to a file and reads it back, so that a damaged one never replaces a good one. */
    public String export(Note n, File to) throws IOException {
        for (int tries = 0; ; tries++) {
            String hash;
            try (FileOutputStream out = new FileOutputStream(to)) { hash = export(n, out); }
            Files.sync(to);
            try {
                Files.verify(to);
                return hash;
            } catch (IOException e) {
                com.inkdesk.note.Trail.add("container of " + n.uuid.substring(0, 8) + " is damaged: " + e.getMessage());
                if (tries == 1) throw new IOException(T.s("备份文件校验没有通过：{0}", n.title), e);
            }
        }
    }

    private String exportNow(Note n, OutputStream target) throws IOException {
        JSONObject meta = n.toJson();
        meta.remove("lastPage");
        Map<String, byte[]> pages = new TreeMap<>();
        for (Note.Page p : n.pages) pages.put("pages/" + p.id + ".ink", PageLog.snapshot(PageLog.load(pageFile(n, p)).elements));
        Map<String, String> hashes = new TreeMap<>();
        for (Map.Entry<String, byte[]> e : pages.entrySet()) hashes.put(e.getKey(), Files.sha256(e.getValue()));
        for (String a : usedAssets(n, pages)) hashes.put("assets/" + a, a.substring(0, 64));
        StringBuilder all = new StringBuilder(n.title).append('\n').append(n.folder).append('\n');
        all.append(meta.optJSONArray("pages")).append(meta.optJSONArray("layers"));
        if (meta.has("recordings")) all.append(meta.optJSONArray("recordings"));
        for (Map.Entry<String, String> e : hashes.entrySet()) all.append('\n').append(e.getKey()).append(' ').append(e.getValue());
        String hash = Files.sha256(all.toString().getBytes("UTF-8"));
        if (target == null) return hash;

        try (ZipOutputStream zip = new ZipOutputStream(target)) {
            JSONObject man = new JSONObject().put("container", "inknote").put("version", 1).put("uuid", n.uuid)
                    .put("title", n.title).put("contentHash", hash).put("modified", n.modified).put("entries", new JSONObject(hashes));
            put(zip, "manifest.json", man.toString(1).getBytes("UTF-8"));
            put(zip, "note.json", meta.toString(1).getBytes("UTF-8"));
            for (Map.Entry<String, byte[]> e : pages.entrySet()) put(zip, e.getKey(), e.getValue());
            for (String k : hashes.keySet()) {
                if (!k.startsWith("assets/")) continue;
                // No setLevel here: the tablet's zlib writes damaged data when the level changes between entries.
                zip.putNextEntry(new ZipEntry(k));
                try (InputStream in = new FileInputStream(new File(dir(n), k))) { Files.pump(in, zip); }
                zip.closeEntry();
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
        return hash;
    }

    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    /**
     * Imports a container. Everything is verified in a temp folder first. An existing note with the same uuid is
     * never overwritten: with asCopy (or when it exists) the import becomes a separate note with a new uuid.
     */
    public Note importContainer(InputStream source, boolean asCopy) throws IOException {
        File tmp = new File(root, "tmp-" + UUID.randomUUID());
        try {
            new File(tmp, "pages").mkdirs();
            new File(tmp, "assets").mkdirs();
            JSONObject man = null, meta = null;
            Map<String, String> got = new TreeMap<>();
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(source))) {
                for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                    String name = e.getName();
                    if (name.equals("manifest.json")) man = new JSONObject(new String(entry(zip), "UTF-8"));
                    else if (name.equals("note.json")) meta = new JSONObject(new String(entry(zip), "UTF-8"));
                    else if (name.matches("pages/[0-9a-f-]{36}\\.ink|assets/[0-9a-f]{64}\\.[a-z0-9]{3,4}")) {
                        java.security.MessageDigest md = Files.sha256();
                        try (OutputStream out = new java.security.DigestOutputStream(new FileOutputStream(new File(tmp, name)), md)) {
                            Files.pump(zip, out);
                        }
                        got.put(name, Files.hex(md.digest()));
                    } else throw new IOException(T.s("容器里有不认识的文件：{0}", name));
                }
            }
            if (man == null || meta == null) throw new IOException(T.s("不是有效的 .mohen 文件"));
            JSONObject want = man.getJSONObject("entries");
            for (java.util.Iterator<String> it = want.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!want.getString(k).equals(got.get(k))) throw new IOException(T.s("文件已损坏：{0}", k));
            }
            Note n = Note.fromJson(meta);
            n.trashed = 0;
            synchronized (this) {
                if (asCopy || notes.containsKey(n.uuid) || dir(n).exists()) {
                    n.uuid = UUID.randomUUID().toString();
                    n.title += T.s("（副本）");
                }
            }
            Files.writeAtomic(new File(tmp, "note.json"), n.toJson().toString().getBytes("UTF-8"));
            if (!tmp.renameTo(dir(n))) throw new IOException(T.s("无法写入笔记目录"));
            synchronized (this) { notes.put(n.uuid, n); }
            return n;
        } catch (JSONException | IllegalArgumentException e) {
            throw new IOException(T.s("容器内容无效：{0}", e.getMessage()), e);
        } finally {
            if (tmp.exists()) Files.deleteTree(tmp);
        }
    }

    private static byte[] entry(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        Files.pump(in, out);
        return out.toByteArray();
    }

    public Note duplicate(Note n) throws IOException {
        // Through a file: with recordings a note can be larger than the memory allows.
        File tmp = new File(root, "tmp-" + UUID.randomUUID());
        Note c;
        try {
            try (OutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(tmp))) { export(n, out); }
            c = importContainer(new FileInputStream(tmp), true);
        } finally {
            tmp.delete();
        }
        c.created = System.currentTimeMillis();
        save(c);
        return c;
    }
}
