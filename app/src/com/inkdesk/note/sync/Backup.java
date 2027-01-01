package com.inkdesk.note.sync;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.io.Exporter;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** When and where to back up: a mirror in Documents (survives uninstalling the app) and the connected clouds. */
public final class Backup {
    static final int JOB_LOCAL = 1, JOB_CLOUD = 2;
    private static final String TAG = "Mohen";
    private static final Object LOCK_LOCAL = new Object(), LOCK_CLOUD = new Object();
    private static final long EVERY = 5 * 60_000;
    private static final android.os.Handler CLOCK = new android.os.Handler(android.os.Looper.getMainLooper());
    private static volatile boolean cloudRunning, cloudAgain, ticking;

    private Backup() {}

    // ---- scheduling ----

    /** Notes the user has switched to automatic cloud backup. All others go to the cloud only when the user says so. */
    private static java.util.Set<String> autos(Context c) { return Prefs.get(c).getStringSet("cloudAuto", java.util.Collections.emptySet()); }

    /** The same for whole folders: this covers their subfolders and whatever is put into them later. */
    private static java.util.Set<String> autoFolders(Context c) { return Prefs.get(c).getStringSet("cloudFolders", java.util.Collections.emptySet()); }

    /** The folder that makes the notes in this one automatic, or null. */
    public static String autoFolder(Context c, String folder) {
        for (String f : autoFolders(c)) if (Library.inside(folder, f)) return f;
        return null;
    }

    public static boolean auto(Context c, Note n) { return autos(c).contains(n.uuid) || autoFolder(c, n.folder) != null; }

    public static void setAutoFolder(Context c, String folder, boolean on) {
        java.util.Set<String> s = new java.util.HashSet<>(autoFolders(c));
        // Subfolders are covered, and switching a folder off means all of it.
        s.removeIf(f -> Library.inside(f, folder));
        if (on) s.add(folder);
        Prefs.get(c).edit().putStringSet("cloudFolders", s).apply();
        if (on) soon(c);
    }

    /** After Library.moveFolder: settings follow, and so does the same folder in every cloud. */
    public static void folderMoved(Context c, String from, String to) {
        java.util.Set<String> s = new java.util.HashSet<>();
        for (String f : autoFolders(c)) s.add(Library.inside(f, from) ? to + f.substring(from.length()) : f);
        Prefs.get(c).edit().putStringSet("cloudFolders", s).apply();
        synchronized (MOVES) {
            for (Cloud x : clouds(c)) {
                org.json.JSONArray q = moves(c, x);
                saveMoves(c, x, q.put(new org.json.JSONArray().put(from).put(to)));
            }
        }
        soon(c);
    }

    private static final Object MOVES = new Object();

    /** Folder renames that this cloud has not seen yet: [[from, to], ...]. */
    private static org.json.JSONArray moves(Context c, Cloud x) {
        try {
            return new org.json.JSONArray(Prefs.get(c).getString("moves " + x.name(), "[]"));
        } catch (JSONException e) {
            return new org.json.JSONArray();
        }
    }

    private static void saveMoves(Context c, Cloud x, org.json.JSONArray q) { Prefs.get(c).edit().putString("moves " + x.name(), q.toString()).apply(); }

    private static void moveFolders(Context c, Cloud x, SyncEngine e) throws IOException {
        while (true) {
            org.json.JSONArray m;
            synchronized (MOVES) { m = moves(c, x).optJSONArray(0); }
            if (m == null) return;
            e.moveFolder(m.optString(0), m.optString(1));
            synchronized (MOVES) {
                org.json.JSONArray q = moves(c, x);
                q.remove(0);
                saveMoves(c, x, q);
            }
        }
    }

    /** Whether a note or folder that is in a cloud has another name or place there. Bringing that in line uploads nothing. */
    private static boolean misplaced(Context c) {
        for (Cloud x : clouds(c)) {
            if (moves(c, x).length() > 0) return true;
            java.util.Map<String, SyncEngine.Saved> have = saved(c, x);
            for (Note n : Library.get(c).all(false)) {
                SyncEngine.Saved s = have.get(n.uuid);
                if (s != null && s.misplaced(n.title, n.folder)) return true;
            }
        }
        return false;
    }

    /** After a rename or move: the cloud follows within seconds, or as soon as there is a network. */
    public static void soon(Context c) {
        cloud(c, 3_000);
        // Android starts jobs when it suits it; the job is for the case that the app is gone by then.
        CLOCK.postDelayed(() -> cloud(c.getApplicationContext(), 0), 3_000);
    }

    public static void setAuto(Context c, Note n, boolean on) {
        java.util.Set<String> s = new java.util.HashSet<>(autos(c));
        if (on) s.add(n.uuid); else s.remove(n.uuid);
        Prefs.get(c).edit().putStringSet("cloudAuto", s).apply();
        if (on) soon(c);
        else if (!misplaced(c) && waiting(c).isEmpty() && !cloudRunning) c.getSystemService(JobScheduler.class).cancel(JOB_CLOUD);
    }

    public static int autoCount(Context c) {
        int k = 0;
        for (Note n : Library.get(c).all(false)) if (auto(c, n)) k++;
        return k;
    }

    /** Automatic notes with changes that are not in every connected cloud yet. */
    private static java.util.Set<String> waiting(Context c) {
        java.util.Set<String> r = new java.util.HashSet<>();
        if (autos(c).isEmpty() && autoFolders(c).isEmpty()) return r;
        for (Cloud x : clouds(c)) {
            java.util.Map<String, SyncEngine.Saved> have = saved(c, x);
            for (Note n : Library.get(c).all(false)) if (auto(c, n) && old(have.get(n.uuid), n)) r.add(n.uuid);
        }
        return r;
    }

    private static boolean old(SyncEngine.Saved s, Note n) { return s == null || s.modified < n.content; }

    /** After a change or on leaving a note. Every change pushes the local backup back, so that a writing session makes one copy. */
    public static void schedule(Context c, long delay) {
        c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(JOB_LOCAL, new ComponentName(c, BackupJob.class))
                .setMinimumLatency(delay).setOverrideDeadline(delay + 60_000).build());
        cloud(c, delay < 30_000 ? delay : EVERY);
    }

    /** While somebody writes the first change starts the five minutes and the next ones do not push them back. */
    private static void cloud(Context c, long delay) {
        if (waiting(c).isEmpty() && !misplaced(c)) return;
        if (cloudRunning) {
            // Rescheduling a running job would kill it in the middle of an upload.
            cloudAgain = true;
            return;
        }
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (delay == EVERY) {
            // Android starts waiting jobs when it suits it. While the app is open it keeps the time itself; the job is for afterwards.
            if (!ticking) {
                ticking = true;
                CLOCK.postDelayed(() -> {
                    ticking = false;
                    cloud(c.getApplicationContext(), 0);
                }, EVERY);
            }
            if (js.getPendingJob(JOB_CLOUD) != null) return;
        }
        js.schedule(new JobInfo.Builder(JOB_CLOUD, new ComponentName(c, BackupJob.class)).setMinimumLatency(delay)
                .setRequiredNetworkType(Prefs.on(c, "wifiOnly", false) ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).setPersisted(true).build());
    }

    /** Android drops waiting jobs when an app is force-stopped: without this, changes would wait for the next edit. */
    public static void catchUp(Context c) {
        if (!cloudRunning && c.getSystemService(JobScheduler.class).getPendingJob(JOB_CLOUD) == null) cloud(c, 3_000);
    }

    // ---- local mirror ----

    static boolean runLocal(Context c) {
        synchronized (LOCK_LOCAL) {
            Library lib = Library.get(c);
            File dir = Exporter.folder("备份", "Backups"), index = new File(c.getFilesDir(), "mirror.json");
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(T.s("无法创建 {0}", dir));
                JSONObject done = index.exists() ? new JSONObject(Files.readText(index)) : new JSONObject();
                for (Note n : lib.all(false)) {
                    JSONObject d = done.optJSONObject(n.uuid);
                    if (d != null && d.optLong("modified") == n.modified) continue;
                    long modified = n.modified;
                    String name = Files.safeName(n.title) + " [" + n.uuid.substring(0, 8) + "]";
                    File target = new File(dir, name + ".mohen");
                    File tmp = new File(dir, n.uuid + ".part");
                    // On the disk and checked before it replaces the previous backup: a crash must never take both.
                    lib.export(n, tmp);
                    keepOld(d == null ? target : new File(dir, d.optString("file", target.getName())), n);
                    // A file left by an earlier installation of the app belongs to that one and cannot be replaced: write beside it.
                    if (!tmp.renameTo(target) && !tmp.renameTo(target = new File(dir, name + " (2).mohen"))) throw new IOException(T.s("无法写入 {0}", target.getName()));
                    Files.syncDir(dir);
                    if (d != null && !d.optString("file").equals(target.getName())) new File(dir, d.optString("file")).delete();
                    done.put(n.uuid, new JSONObject().put("modified", modified).put("file", target.getName()));
                    Files.writeAtomic(index, done.toString().getBytes("UTF-8"));
                }
                Prefs.get(c).edit().putLong("mirrorOk", System.currentTimeMillis()).remove("mirrorError").apply();
                return true;
            } catch (IOException | JSONException | RuntimeException e) {
                Log.e(TAG, "local backup", e);
                Prefs.get(c).edit().putString("mirrorError", String.valueOf(e.getMessage())).apply();
                return false;
            }
        }
    }

    /** Moves the previous backup to the folder of old versions (at most one per hour), so a mistake never overwrites the only copy. */
    private static void keepOld(File old, Note n) {
        if (!old.isFile()) return;
        File dir = Exporter.folder(old.getParentFile(), "历史版本", "Old versions");
        String id = " [" + n.uuid.substring(0, 8) + "] ";
        File to = new File(dir, Files.safeName(n.title) + id
                + new java.text.SimpleDateFormat("yyyy-MM-dd HH", java.util.Locale.ROOT).format(new java.util.Date(old.lastModified())) + T.s("时.mohen"));
        // The first version of an hour stays: it is the one from before the latest changes.
        if (to.exists() || !dir.isDirectory() && !dir.mkdirs() || !old.renameTo(to)) return;
        File[] all = dir.listFiles((x, name) -> name.contains(id) && name.matches(".* \\d{4}-\\d\\d-\\d\\d \\d\\d[^\\d]*\\.(mohen|inknote)"));
        int keep = to.length() > 10_000_000 ? 4 : 30;
        if (all == null || all.length <= keep) return;
        java.util.Arrays.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        for (int i = keep; i < all.length; i++) all[i].delete();
    }

    // ---- clouds ----

    public static List<Cloud> clouds(Context c) {
        List<Cloud> r = new ArrayList<>();
        String t = Secrets.get(c, "dropbox"), g = Secrets.get(c, "google");
        if (t != null) r.add(new Dropbox(Prefs.get(c).getString("dropboxKey", ""), t));
        if (g != null) r.add(new GoogleDrive(Prefs.get(c).getString("googleId", ""), Secrets.get(c, "googleSecret"), g));
        return r;
    }

    public static SyncEngine engine(Context c, Cloud cloud) throws IOException {
        File dir = new File(c.getFilesDir(), "sync");
        dir.mkdirs();
        return new SyncEngine(cloud, new File(dir, cloud.name() + ".json"), new File(c.getCacheDir(), "sync-" + cloud.name()));
    }

    /** Forget the mapping after signing out: the next login may be a different account. The cloud index has a copy. */
    public static void forget(Context c, String cloudName) {
        new File(c.getFilesDir(), "sync/" + cloudName + ".json").delete();
        Prefs.get(c).edit().remove("ok " + cloudName).remove("error " + cloudName).remove("moves " + cloudName).apply();
    }

    /** The automatic notes that changed. */
    static boolean runAuto(Context c) {
        java.util.Set<String> w = waiting(c);
        return w.isEmpty() && !misplaced(c) || run(c, w, false);
    }

    /** For the user, in the background: done gets null or what went wrong, on the main thread. */
    public static void now(Context c, java.util.Set<String> only, java.util.function.Consumer<String> done) {
        new Thread(() -> {
            runCloud(c, only);
            String p = problem(c);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> done.accept(p));
        }, "cloud backup").start();
    }

    /** What went wrong in the last run, or null. */
    public static String problem(Context c) {
        StringBuilder s = new StringBuilder();
        for (Cloud x : clouds(c)) {
            String e = Prefs.get(c).getString("error " + x.name(), null);
            if (e != null) s.append(s.length() > 0 ? "\n" : "").append(x.name()).append(T.s("：")).append(e);
        }
        return s.length() == 0 ? null : s.toString();
    }

    private static File stateFile(Context c, Cloud x) { return new File(c.getFilesDir(), "sync/" + x.name() + ".json"); }

    private static final java.util.Map<String, Object[]> known = new java.util.HashMap<>();

    /** Which version of which note is in this cloud. Read again only when the record has changed. */
    private static java.util.Map<String, SyncEngine.Saved> saved(Context c, Cloud x) {
        File f = stateFile(c, x);
        String stamp = f.lastModified() + " " + f.length();
        synchronized (known) {
            Object[] k = known.get(x.name());
            if (k == null || !k[0].equals(stamp)) known.put(x.name(), k = new Object[]{stamp, SyncEngine.saved(f)});
            @SuppressWarnings("unchecked") java.util.Map<String, SyncEngine.Saved> m = (java.util.Map<String, SyncEngine.Saved>) k[1];
            return m;
        }
    }

    /** For the line under a note: 0 not in the cloud, 1 changed since, 2 up to date. */
    public static java.util.Map<String, Integer> states(Context c) {
        java.util.Map<String, Integer> r = new java.util.HashMap<>();
        for (Cloud x : clouds(c)) {
            java.util.Map<String, SyncEngine.Saved> have = saved(c, x);
            for (Note n : Library.get(c).all(false)) {
                SyncEngine.Saved m = have.get(n.uuid);
                int s = m == null ? 0 : old(m, n) ? 1 : 2;
                r.merge(n.uuid, s, Math::min);
            }
        }
        return r;
    }

    /** Where a note is in the clouds, one line each; empty when it is in none. */
    public static String places(Context c, Note n) {
        StringBuilder r = new StringBuilder();
        for (Cloud x : clouds(c)) {
            SyncEngine.Saved s = saved(c, x).get(n.uuid);
            if (s != null) r.append("\n").append(T.s("{0}：{1}", x.name(), "e-tablet" + s.path));
        }
        return r.toString();
    }

    /** The user wants the given notes uploaded, or all with null. Files that were deleted in the cloud are uploaded again. */
    public static boolean runCloud(Context c, java.util.Set<String> only) { return run(c, only, true); }

    private static boolean run(Context c, java.util.Set<String> only, boolean verify) {
        synchronized (LOCK_CLOUD) {
            cloudRunning = true;
            cloudAgain = false;
            boolean ok = true;
            try {
                for (Cloud cloud : clouds(c)) {
                    String error = null;
                    boolean retry = true;
                    try {
                        SyncEngine e = engine(c, cloud);
                        e.verify = verify;
                        moveFolders(c, cloud, e);
                        e.relocate(source(c));
                        e.run(source(c), only);
                    } catch (Cloud.AuthNeeded e) {
                        error = e.getMessage();
                        retry = false; // only the user can fix this
                    } catch (IOException | RuntimeException e) {
                        Log.e(TAG, cloud.name() + " sync: " + e);
                        error = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                    android.content.SharedPreferences.Editor p = Prefs.get(c).edit();
                    if (error == null) p.putLong("ok " + cloud.name(), System.currentTimeMillis()).remove("error " + cloud.name());
                    else p.putString("error " + cloud.name(), error);
                    p.apply();
                    ok &= error == null || !retry;
                }
            } finally {
                cloudRunning = false;
            }
            if (cloudAgain) {
                if (ok && misplaced(c)) soon(c); else cloud(c, EVERY);
            }
            return ok;
        }
    }

    private static SyncEngine.Source source(Context c) {
        Library lib = Library.get(c);
        return new SyncEngine.Source() {
            @Override public List<SyncEngine.Item> items() {
                List<SyncEngine.Item> r = new ArrayList<>();
                for (Note n : lib.all(false)) r.add(item(n));
                for (Note n : lib.all(true)) r.add(item(n));
                return r;
            }

            private SyncEngine.Item item(Note n) {
                SyncEngine.Item i = new SyncEngine.Item();
                i.uuid = n.uuid;
                i.title = n.title;
                i.folder = n.folder;
                i.created = n.created;
                i.modified = n.modified;
                i.deleted = n.trashed != 0;
                i.previousNames = n.previousNames;
                return i;
            }

            @Override public String snapshot(SyncEngine.Item i, File to) throws IOException {
                return lib.export(need(i), to);
            }

            @Override public boolean pdf(SyncEngine.Item i, File to) throws IOException {
                if (!Prefs.on(c, "cloudPdf", true)) return false;
                try (FileOutputStream out = new FileOutputStream(to)) { Exporter.pdf(c, lib, need(i), out); }
                return true;
            }

            private Note need(SyncEngine.Item i) throws IOException {
                Note n = lib.find(i.uuid);
                if (n == null) throw new IOException(T.s("笔记已不在本机"));
                return n;
            }
        };
    }

    /** One line for the library screen. {state, text}: state 0 none, 1 ok, 2 pending, 3 problem. */
    public static Object[] status(Context c) {
        List<Cloud> cs = clouds(c);
        if (cs.isEmpty()) return new Object[]{0, T.s("未连接云端，仅本机备份")};
        int[] k = new int[3];
        for (int x : states(c).values()) k[x]++;
        boolean error = false;
        StringBuilder s = new StringBuilder();
        for (Cloud x : cs) {
            boolean bad = Prefs.get(c).getString("error " + x.name(), null) != null;
            error |= bad;
            s.append(s.length() > 0 ? " · " : "").append(x.name()).append(bad ? T.s(" 上次备份出错") : "");
        }
        s.append(T.s("：{0} 本已备份", k[2]));
        if (k[1] > 0) s.append(T.s("，{0} 本有新改动", k[1]));
        if (k[0] > 0) s.append(T.s("，{0} 本未备份", k[0]));
        return new Object[]{error ? 3 : waiting(c).isEmpty() && !misplaced(c) ? 1 : 2, s.toString()};
    }
}
