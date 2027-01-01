package com.inkdesk.note.search;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.icu.text.Transliterator;
import android.os.Process;
import android.util.Log;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.model.PageLog;
import com.inkdesk.note.model.TextEl;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Full-text index of PDF text, text boxes and handwriting. It can always be rebuilt from the notes. */
public final class Index {
    public static final int PDF = 0, TEXT = 1, INK = 2, SOUND = 3;

    public static final class Hit {
        public Note note;
        /** -1 = the title matches. */
        public int page = -1;
        public int kind;
        public String raw = "";
        /** Position of the match, for handwriting and text boxes. */
        public float[] box;
        /** The recording it was said in, or null. */
        public String recording;
    }

    private static Index instance;
    private final Context app;
    private final SQLiteDatabase db;
    private final Library lib;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> new Thread(() -> {
        Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST);
        r.run();
    }, "index"));
    private Future<?> next;
    /** While a note is open, recognition waits: the pen needs the processor. */
    public volatile boolean writing;
    /** Pages still to do, and why handwriting is not being read, for the UI. */
    public volatile int todo;
    public volatile String inkProblem;
    /** Goes up whenever indexed text changes, so an open search page knows to look again. */
    public volatile int changes;
    private long build;

    public static synchronized Index get(Context c) {
        if (instance == null) instance = new Index(c.getApplicationContext());
        return instance;
    }

    private Index(Context c) {
        app = c;
        lib = Library.get(c);
        try {
            build = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            build = 0;
        }
        Transliterator t = Transliterator.getInstance("Traditional-Simplified");
        SearchText.simplify = t::transliterate;
        db = new SQLiteOpenHelper(c, "search.db", null, 1) {
            @Override public void onCreate(SQLiteDatabase d) {
                d.execSQL("CREATE TABLE src(note TEXT, page TEXT, kind INTEGER, sig TEXT, PRIMARY KEY(note, page, kind)) WITHOUT ROWID");
                d.execSQL("CREATE TABLE txt(note TEXT, page TEXT, kind INTEGER, l REAL, t REAL, r REAL, b REAL, raw TEXT, body TEXT)");
                d.execSQL("CREATE INDEX txt_page ON txt(note, page, kind)");
            }
            @Override public void onUpgrade(SQLiteDatabase d, int a, int b) {}
        }.getWritableDatabase();
    }

    // ---- keeping up to date ----

    /** Looks for changed pages soon. Calls close together become one. */
    public synchronized void refresh(long delayMs) {
        if (next != null) next.cancel(false);
        next = worker.schedule(this::sweep, delayMs, TimeUnit.MILLISECONDS);
    }

    private void sweep() {
        try {
            Set<String> alive = new HashSet<>();
            boolean ink = false;
            List<Note> all = lib.all(false);
            all.addAll(lib.all(true));
            for (Note n : all) {
                alive.add(n.uuid);
                ink |= note(n);
            }
            List<String> gone = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT DISTINCT note FROM src", null)) {
                while (c.moveToNext()) if (!alive.contains(c.getString(0))) gone.add(c.getString(0));
            }
            for (String s : gone) drop(s, null);
            if (ink) handwriting(all);
        } catch (RuntimeException e) {
            Log.e("Mohen", "index", e);
        } finally {
            todo = 0;
            PdfText.close();
            Handwriting.close();
        }
    }

    private void drop(String note, String page) {
        String where = page == null ? "note=?" : "note=? AND page=?";
        String[] args = page == null ? new String[]{note} : new String[]{note, page};
        db.delete("txt", where, args);
        db.delete("src", where, args);
    }

    private Map<String, String> known(String note) {
        Map<String, String> r = new HashMap<>();
        try (Cursor c = db.rawQuery("SELECT page, kind, sig FROM src WHERE note=?", new String[]{note})) {
            while (c.moveToNext()) r.put(c.getString(0) + c.getInt(1), c.getString(2));
        }
        return r;
    }

    private String sig(Note n, Note.Page p) {
        File f = lib.pageFile(n, p);
        return f.length() + ":" + f.lastModified();
    }

    /** Handwriting is read again after every app update, because recognition may have got better. Old results stay until then. */
    private String inkSig(Note n, Note.Page p) { return build + ":" + sig(n, p); }

    /** PDF text and text boxes, which are cheap. Returns true when some handwriting still has to be read. */
    private boolean note(Note n) {
        Map<String, String> known = known(n.uuid);
        Set<String> pages = new HashSet<>();
        boolean ink = false;
        for (Note.Page p : new ArrayList<>(n.pages)) {
            pages.add(p.id);
            if (p.isPdf()) {
                String sig = p.asset + p.pdfPage;
                if (!sig.equals(known.get(p.id + PDF))) {
                    List<Object[]> rows = new ArrayList<>();
                    try {
                        String s = PdfText.page(lib.asset(n, p.asset), p.pdfPage);
                        if (!s.trim().isEmpty()) rows.add(new Object[]{null, s, s});
                    } catch (IOException e) {
                        Log.w("Mohen", "index " + e);
                    }
                    put(n, p, PDF, sig, rows);
                }
            }
            String sig = sig(n, p);
            if (!sig.equals(known.get(p.id + TEXT))) {
                List<Object[]> rows = new ArrayList<>();
                for (Element e : elements(n, p)) {
                    if (e instanceof TextEl) rows.add(new Object[]{new float[]{e.l, e.t, e.r, e.b}, ((TextEl) e).text, ((TextEl) e).text});
                }
                put(n, p, TEXT, sig, rows);
            }
            ink |= !inkSig(n, p).equals(known.get(p.id + INK));
        }
        for (com.inkdesk.note.rec.Recording r : n.recordings) {
            pages.add(r.id);
            String sig = String.valueOf(r.data);
            if (sig.equals(known.get(r.id + SOUND))) continue;
            List<Object[]> rows = new ArrayList<>();
            String s = com.inkdesk.note.rec.Recorder.data(lib, n, r).text(false);
            if (!s.isEmpty()) rows.add(new Object[]{null, s, s});
            put(n, r.id, SOUND, sig, rows);
        }
        for (String k : known.keySet()) if (!pages.contains(k.substring(0, k.length() - 1))) drop(n.uuid, k.substring(0, k.length() - 1));
        return ink;
    }

    private void handwriting(List<Note> all) {
        List<Object[]> jobs = new ArrayList<>();
        for (Note n : all) {
            Map<String, String> known = known(n.uuid);
            for (Note.Page p : new ArrayList<>(n.pages)) {
                String sig = inkSig(n, p);
                if (sig.equals(known.get(p.id + INK))) continue;
                if (lib.pageFile(n, p).length() <= 8) put(n, p, INK, sig, new ArrayList<>());
                else jobs.add(new Object[]{n, p});
            }
        }
        if (jobs.isEmpty()) return;
        try {
            if (!writing && !Handwriting.ready()) {
                inkProblem = T.s("正在下载手写识别包…");
                Handwriting.download();
            }
            inkProblem = null;
            todo = jobs.size();
            for (Object[] j : jobs) {
                if (writing) return; // continued when the note is closed
                Note n = (Note) j[0];
                Note.Page p = (Note.Page) j[1];
                String sig = inkSig(n, p);
                List<Object[]> rows = new ArrayList<>();
                for (Handwriting.Line x : Handwriting.read(elements(n, p))) rows.add(new Object[]{new float[]{x.l, x.t, x.r, x.b}, x.best, x.all});
                put(n, p, INK, sig, rows);
                todo--;
            }
        } catch (IOException e) {
            Log.w("Mohen", "handwriting: " + e);
            inkProblem = T.s("手写识别暂时不可用：{0}", e.getMessage());
        }
    }

    private List<Element> elements(Note n, Note.Page p) {
        try {
            // Through the io thread, so a page is never read while it is being written.
            return lib.io.submit(() -> PageLog.load(lib.pageFile(n, p)).elements).get();
        } catch (Exception e) {
            Log.w("Mohen", "index " + e);
            return new ArrayList<>();
        }
    }

    private void put(Note n, Note.Page p, int kind, String sig, List<Object[]> rows) { put(n, p.id, kind, sig, rows); }

    private void put(Note n, String page, int kind, String sig, List<Object[]> rows) {
        String[] key = {n.uuid, page, String.valueOf(kind)};
        db.beginTransaction();
        try {
            db.delete("txt", "note=? AND page=? AND kind=?", key);
            for (Object[] r : rows) {
                ContentValues v = new ContentValues();
                v.put("note", n.uuid);
                v.put("page", page);
                v.put("kind", kind);
                float[] b = (float[]) r[0];
                if (b != null) {
                    v.put("l", b[0]); v.put("t", b[1]); v.put("r", b[2]); v.put("b", b[3]);
                }
                v.put("raw", (String) r[1]);
                v.put("body", SearchText.of((String) r[2]).text);
                db.insertOrThrow("txt", null, v);
            }
            ContentValues v = new ContentValues();
            v.put("note", n.uuid);
            v.put("page", page);
            v.put("kind", kind);
            v.put("sig", sig);
            db.insertWithOnConflict("src", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        changes++;
    }

    /** Pages whose text is indexed, for the settings page: {pdf or text, handwriting}. */
    public int[] counts() {
        int[] r = new int[2];
        try (Cursor c = db.rawQuery("SELECT kind=2, COUNT(DISTINCT note || page) FROM txt GROUP BY kind=2", null)) {
            while (c.moveToNext()) r[c.getInt(0)] = c.getInt(1);
        }
        return r;
    }

    // ---- searching ----

    /** Pages that contain every word of the query, in one note or in all of them. Titles come first. */
    public List<Hit> search(String query, Note only, int limit) {
        List<Hit> r = new ArrayList<>();
        List<String> words = SearchText.words(query);
        if (words.isEmpty()) return r;
        List<Note> notes = new ArrayList<>();
        if (only != null) notes.add(only);
        else {
            notes.addAll(lib.all(false));
            notes.sort((a, b) -> Long.compare(b.modified, a.modified));
            for (Note n : notes) {
                String t = SearchText.of(n.title + " " + n.folder).text;
                boolean all = true;
                for (String w : words) all &= t.contains(w);
                if (!all) continue;
                Hit h = new Hit();
                h.note = n;
                h.raw = n.title;
                r.add(h);
            }
        }
        // Pages that have each word, whatever part of the page it is in.
        Map<String, Hit> pages = null;
        for (String w : words) {
            Map<String, Hit> found = new HashMap<>();
            String sql = "SELECT note, page, kind, raw, l, t, r, b FROM txt WHERE " + (only == null ? "" : "note=? AND ") + "instr(body, ?) > 0";
            try (Cursor c = db.rawQuery(sql, only == null ? new String[]{w} : new String[]{only.uuid, w})) {
                while (c.moveToNext()) {
                    String k = c.getString(0) + "/" + c.getString(1);
                    if (pages != null && !pages.containsKey(k) || found.containsKey(k)) continue;
                    Hit h = new Hit();
                    h.kind = c.getInt(2);
                    h.raw = c.getString(3);
                    if (!c.isNull(4)) h.box = new float[]{c.getFloat(4), c.getFloat(5), c.getFloat(6), c.getFloat(7)};
                    found.put(k, pages == null ? h : pages.get(k));
                }
            }
            pages = found;
        }
        for (Note n : notes) {
            List<Note.Page> ps = new ArrayList<>(n.pages);
            for (int i = 0; i < ps.size() && r.size() < limit; i++) {
                Hit h = pages.get(n.uuid + "/" + ps.get(i).id);
                if (h == null) continue;
                h.note = n;
                h.page = i;
                r.add(h);
            }
            for (com.inkdesk.note.rec.Recording x : n.recordings) {
                Hit h = pages.get(n.uuid + "/" + x.id);
                if (h == null || r.size() >= limit) continue;
                h.note = n;
                h.page = 0;
                h.recording = x.id;
                r.add(h);
            }
        }
        return r;
    }
}
