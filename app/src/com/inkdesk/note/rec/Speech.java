package com.inkdesk.note.rec;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The app's side of speech recognition. The work itself runs in another process (SttService): its large model never
 * weighs on the editor, and if it dies, nothing else does. The two talk through small files in files/stt:
 * id.job = what to do, id.out = one JSON line per piece recognised, status = what is going on right now.
 */
public final class Speech {
    private Speech() {}

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "stt");
        d.mkdirs();
        return d;
    }

    public static boolean ready(Context c) { return SpeechModel.ready(SpeechModel.dir(c.getFilesDir())); }

    /** Recognise new recordings without being asked: only if the user has switched that on and has the speech pack. */
    public static boolean auto(Context c) { return Prefs.on(c, "autoStt", false) && ready(c); }

    public static boolean waiting(Context c, Recording r) { return new File(dir(c), r.id + ".job").exists(); }

    public static void request(Context c, Note n, Recording r) throws IOException {
        Prefs.get(c).edit().remove("stt " + r.id).apply();
        try {
            // Everything needed to finish the work even if the note is renamed or moved meanwhile.
            String job = new JSONObject().put("note", n.uuid).put("audio", Library.get(c).asset(n, r.audio).getPath()).put("ms", r.ms)
                    .put("writing", com.inkdesk.note.search.Index.get(c).writing).toString();
            new File(dir(c), r.id + ".out").delete();
            Files.writeAtomic(new File(dir(c), r.id + ".job"), job.getBytes(StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        wake(c);
    }

    /** Fetches the speech pack; recordings that wait for it are done right after. */
    public static void download(Context c) throws IOException {
        Files.writeAtomic(new File(dir(c), "want-model"), new byte[]{1});
        Prefs.get(c).edit().remove("stt model").apply();
        wake(c);
    }

    public static void removeModel(Context c) {
        cancel(c);
        Files.deleteTree(SpeechModel.dir(c.getFilesDir()));
    }

    /** Stops the work on one recording. The service notices by itself. */
    public static void drop(Context c, Recording r) {
        new File(dir(c), r.id + ".job").delete();
        new File(dir(c), r.id + ".out").delete();
    }

    public static void cancel(Context c) {
        File[] l = dir(c).listFiles();
        if (l != null) for (File f : l) f.delete();
        c.stopService(new Intent(c, SttService.class));
    }

    private static void wake(Context c) { c.startForegroundService(new Intent(c, SttService.class)); }

    /** Work a restart of the tablet or a crash interrupted. */
    public static void resume(Context c) {
        if (!busy(c)) return;
        try {
            wake(c);
        } catch (RuntimeException e) {
            Log.w("Mohen", "speech resume: " + e); // not allowed right now; the next start of the app tries again
        }
    }

    public static boolean busy(Context c) {
        String[] l = dir(c).list((d, n) -> n.endsWith(".job") || n.equals("want-model"));
        return l != null && l.length > 0;
    }

    /** What is going on for this recording, or null. */
    public static String status(Context c, Recording r) {
        String s = "";
        try {
            File f = new File(dir(c), "status");
            if (f.exists()) s = Files.readText(f);
        } catch (IOException e) {
            // being replaced right now
        }
        String[] x = s.split("\t");
        boolean loading = x.length == 2 && x[0].equals("model");
        if (r == null) return loading ? T.s("正在下载 {0}%", x[1]) : new File(dir(c), "want-model").exists() ? T.s("正在准备下载…") : null;
        if (!waiting(c, r)) return null;
        if (loading) return T.s("正在下载语音包 {0}%，之后自动转文字", x[1]);
        if (x.length == 2 && x[0].equals(r.id) && x[1].equals("0")) return T.s("正在载入识别模型，大约 40 秒…");
        if (x.length == 2 && x[0].equals(r.id)) return T.s("正在转文字 {0}%", x[1]);
        return T.s("排队等待转文字…");
    }

    public static String error(Context c, Recording r) { return Prefs.get(c).getString("stt " + (r == null ? "model" : r.id), null); }

    /** Lines recognised so far, for reading along while the rest is still being worked on. */
    public static Recording.Data partial(Context c, Recording r) {
        Recording.Data d = new Recording.Data();
        read(new File(dir(c), r.id + ".out"), d);
        return d;
    }

    /** Returns {position in ms, 1 = finished, starts since the last progress, error}. */
    static Object[] read(File out, Recording.Data d) {
        long at = 0;
        int done = 0, starts = 0;
        String error = null;
        if (out.exists()) try {
            for (String s : Files.readText(out).split("\n")) {
                JSONObject o;
                try {
                    o = new JSONObject(s);
                } catch (JSONException e) {
                    continue; // the line a crash cut off
                }
                if (o.has("x")) d.lines.add(new Recording.Line(o.optLong("t"), o.optLong("e"), o.optString("x")));
                if (o.has("p")) {
                    at = o.optLong("p");
                    starts = 0;
                }
                if (o.has("start")) starts++;
                if (o.has("done")) done = 1;
                if (o.has("error")) error = o.optString("error");
            }
        } catch (IOException e) {
            Log.w("Mohen", "stt: " + e);
        }
        return new Object[]{at, done, starts, error};
    }

    /** Moves finished transcripts into their notes. Any thread but the main one. */
    public static synchronized void collect(Context c) {
        File[] jobs = dir(c).listFiles((d, n) -> n.endsWith(".job"));
        File failed = new File(dir(c), "model-error");
        if (failed.exists()) {
            try {
                Prefs.get(c).edit().putString("stt model", Files.readText(failed)).apply();
            } catch (IOException e) {
                Log.w("Mohen", "stt: " + e);
            }
            failed.delete();
        }
        if (jobs == null) return;
        Library lib = Library.get(c);
        for (File job : jobs) {
            String id = job.getName().replace(".job", "");
            File out = new File(dir(c), id + ".out");
            Recording.Data got = new Recording.Data();
            Object[] s = read(out, got);
            if ((int) s[1] == 0 && s[3] == null) continue;
            try {
                Note n = lib.find(new JSONObject(Files.readText(job)).getString("note"));
                if (n != null) for (Recording r : n.recordings) {
                    if (!r.id.equals(id)) continue;
                    if (s[3] != null) {
                        Prefs.get(c).edit().putString("stt " + id, (String) s[3]).apply();
                        continue;
                    }
                    Recording.Data d = Recorder.data(lib, n, r);
                    d.lines.clear();
                    d.lines.addAll(got.lines);
                    d.transcribed = true;
                    Recorder.setData(lib, n, r, d);
                    lib.flush();
                }
                job.delete();
                out.delete();
            } catch (IOException | JSONException | RuntimeException e) {
                Log.e("Mohen", "collect transcript", e);
            }
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { for (Runnable r : Recorder.watchers) r.run(); });
    }

    /** SttService says that something is finished. */
    public static class Done extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            PendingResult p = goAsync();
            new Thread(() -> {
                try {
                    collect(c.getApplicationContext());
                } finally {
                    p.finish();
                }
            }, "collect").start();
        }
    }

    /** What to ask Claude together with a transcript. The user pastes and sends it. */
    public static String prompt(String title, Recording.Data d, String outline) {
        return T.s("下面是《{0}》的录音文字稿，由语音识别自动生成，可能有错字和错误的专有名词。请用中文：\n1. 按主题整理成有层次的提纲，保留关键论点、证据、定义和例子，并注上时间；\n2. 列出作业、截止日期和考试提示；\n3. 指出明显的识别错误，以及没有讲清楚、值得课后查证的地方。\n只依据文字稿，不要补充里面没有的内容。\n\n{1}【文字稿】\n{2}", title, (outline.isEmpty() ? "" : T.s("【自动初步提纲】\n{0}\n\n", outline)), d.text(true));
    }

}
