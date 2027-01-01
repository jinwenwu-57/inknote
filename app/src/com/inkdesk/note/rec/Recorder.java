package com.inkdesk.note.rec;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.inkdesk.note.T;
import com.inkdesk.note.Trail;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Records sound for a note. While recording, everything goes to files/rec and reaches the disk every few seconds, so even
 * a crash of the whole tablet costs only the last moments: the next start of the app turns the rest into a recording.
 */
public final class Recorder {
    private static final long LONGEST = 6 * 3600_000L, LEAST_SPACE = 300_000_000L;

    private static volatile Recorder now;
    /** Called on the main thread when a recording starts, ends or has been stored. */
    public static final List<Runnable> watchers = new CopyOnWriteArrayList<>();
    /** Why the last recording ended by itself, until somebody has shown it. */
    public static volatile String problem;

    private final Context app;
    public final String note;
    private final File sound, marks;
    private final StringBuilder newMarks = new StringBuilder();
    private volatile long began;
    private volatile boolean stop;
    private volatile int peak;
    private Thread thread;

    private Recorder(Context c, String note) {
        app = c.getApplicationContext();
        this.note = note;
        String name = note + "_" + UUID.randomUUID() + "_" + System.currentTimeMillis();
        sound = new File(dir(app), name + ".aac");
        marks = new File(dir(app), name + ".marks");
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "rec");
        d.mkdirs();
        return d;
    }

    /** The recording that is running, or null. */
    public static Recorder current() { return now; }

    public long elapsed() { return began == 0 ? 0 : SystemClock.elapsedRealtime() - began; }

    /** True when the microphone has delivered nothing but zeros so far. */
    public boolean silent() { return peak == 0 && elapsed() > 4000; }

    static synchronized Recorder start(Context c, String note) {
        if (now != null) return now;
        problem = null;
        Recorder r = now = new Recorder(c, note);
        r.thread = new Thread(r::run, "recorder");
        r.thread.start();
        tell();
        return r;
    }

    static void stop() {
        Recorder r = now;
        if (r != null) r.stop = true;
    }

    private static void tell() { new Handler(Looper.getMainLooper()).post(() -> { for (Runnable r : watchers) r.run(); }); }

    /** Notes what is on the page right now. Cheap enough for every stroke. */
    public static void mark(String note, String page, long element) {
        Recorder r = now;
        if (r == null || !r.note.equals(note)) return;
        synchronized (r.newMarks) { r.newMarks.append(r.elapsed()).append(' ').append(page).append(' ').append(element).append('\n'); }
    }

    private void saveMarks() throws IOException {
        String s;
        synchronized (newMarks) {
            s = newMarks.toString();
            newMarks.setLength(0);
        }
        if (s.isEmpty()) return;
        try (FileOutputStream o = new FileOutputStream(marks, true)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    private void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        Trail.add("recording starts");
        try {
            capture();
        } catch (IOException | RuntimeException e) {
            Log.e("Mohen", "recorder", e);
            problem = T.s("录音中断了：{0}。之前录到的部分已保存。", (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
        Trail.add("recording ends after " + elapsed() / 1000 + " s, loudest " + peak * 100 / 32768 + "%");
        File done = sound;
        synchronized (Recorder.class) { now = null; }
        tell();
        try {
            store(app, done);
        } catch (IOException | RuntimeException e) {
            Log.e("Mohen", "store recording", e);
            problem = T.s("录音还没有放进笔记（{0}），下次打开应用会再试。", e.getMessage());
        }
        tell();
        synchronized (Recorder.class) { if (now == null) app.stopService(new Intent(app, RecordService.class)); }
    }

    private void capture() throws IOException {
        int min = AudioRecord.getMinBufferSize(Sound.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord mic = null;
        MediaCodec enc = null;
        try (FileOutputStream file = new FileOutputStream(sound)) {
            // Four seconds of reserve: a slow flash write must not cost any sound.
            mic = new AudioRecord(MediaRecorder.AudioSource.MIC, Sound.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, Sound.RATE * 2 * 4));
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException(T.s("麦克风不可用"));
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Sound.RATE, 1);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, 32_000);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096);
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException(T.s("麦克风正被别的应用使用"));
            byte[] pcm = new byte[2048], head = new byte[7], out = new byte[8192];
            java.io.ByteArrayOutputStream pending = new java.io.ByteArrayOutputStream(1 << 15);
            MediaCodec.BufferInfo i = new MediaCodec.BufferInfo();
            long samples = 0, synced = SystemClock.elapsedRealtime();
            boolean end = false;
            while (true) {
                if (!end) {
                    int n = mic.read(pcm, 0, pcm.length);
                    if (n < 0) throw new IOException(T.s("麦克风读取失败 {0}", n));
                    if (began == 0) began = SystemClock.elapsedRealtime() - n * 1000L / (Sound.RATE * 2);
                    int top = peak;
                    for (int k = 0; k + 1 < n; k += 2) top = Math.max(top, Math.abs((pcm[k] & 0xFF | pcm[k + 1] << 8)));
                    peak = top;
                    end = stop || elapsed() > LONGEST;
                    int b = enc.dequeueInputBuffer(1_000_000);
                    if (b < 0) throw new IOException(T.s("录音编码没有响应"));
                    enc.getInputBuffer(b).put(pcm, 0, n);
                    enc.queueInputBuffer(b, 0, n, samples * 1_000_000L / Sound.RATE, end ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    samples += n / 2;
                }
                for (int b; (b = enc.dequeueOutputBuffer(i, end ? 200_000 : 0)) != MediaCodec.INFO_TRY_AGAIN_LATER; ) {
                    if (b < 0) continue;
                    if ((i.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && i.size > 0) {
                        ByteBuffer d = enc.getOutputBuffer(b);
                        d.position(i.offset);
                        d.get(out, 0, i.size);
                        Sound.adts(head, i.size);
                        pending.write(head, 0, 7);
                        pending.write(out, 0, i.size);
                    }
                    enc.releaseOutputBuffer(b, false);
                    if ((i.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        pending.writeTo(file);
                        file.getFD().sync();
                        saveMarks();
                        return;
                    }
                }
                if (end) throw new IOException(T.s("录音编码没有收尾"));
                long t = SystemClock.elapsedRealtime();
                if (t - synced > 5000) {
                    synced = t;
                    pending.writeTo(file);
                    pending.reset();
                    file.getFD().sync();
                    saveMarks();
                    if (sound.getUsableSpace() < LEAST_SPACE) {
                        problem = T.s("存储空间快满了，录音已停止并保存。");
                        stop = true;
                    }
                }
            }
        } catch (IllegalStateException e) {
            throw new IOException(e.toString(), e);
        } finally {
            if (mic != null) mic.release();
            if (enc != null) enc.release();
        }
    }

    // ---- into the note ----

    /** Recordings a crash left behind. */
    public static void recover(Context c) {
        File[] left = dir(c).listFiles((d, n) -> n.endsWith(".aac"));
        if (left == null) return;
        for (File f : left) {
            Recorder r = now;
            if (r != null && r.sound.equals(f)) continue;
            try {
                store(c, f);
                Trail.add("recovered a recording");
            } catch (IOException | RuntimeException e) {
                Log.e("Mohen", "recover " + f.getName(), e);
            }
        }
    }

    private static final Object STORE = new Object();

    private static void store(Context c, File aac) throws IOException {
        synchronized (STORE) { if (aac.exists()) storeNow(c, aac); }
    }

    private static void storeNow(Context c, File aac) throws IOException {
        String[] id = aac.getName().replace(".aac", "").split("_");
        File m4a = new File(aac.getPath().replace(".aac", ".m4a")), marks = new File(aac.getPath().replace(".aac", ".marks"));
        Library lib = Library.get(c);
        try {
            long ms = Sound.toM4a(aac, m4a);
            if (ms > 500) {
                Note n = lib.find(id[0]);
                long start = Long.parseLong(id[2]);
                // The note was deleted for good meanwhile: the sound gets a note of its own.
                if (n == null) n = lib.create(T.s("录音 {0}", new SimpleDateFormat(T.s("M月d日 HH.mm"), T.locale()).format(new Date(start))), "", "blank");
                Recording r = new Recording();
                r.id = id[1];
                r.start = start;
                r.ms = ms;
                Recording.Data d = new Recording.Data();
                if (marks.exists()) for (String s : Files.readText(marks).split("\n")) {
                    String[] x = s.split(" ");
                    if (x.length == 3) d.marks.add(new Recording.Mark(Long.parseLong(x[0]), x[1], Long.parseLong(x[2])));
                }
                add(lib, n, r, m4a, "m4a", d);
                lib.flush();
                if (Speech.auto(c)) Speech.request(c, n, r);
            }
            aac.delete();
            marks.delete();
        } finally {
            m4a.delete();
        }
    }

    /** Puts a sound file into the note as a recording. */
    static void add(Library lib, Note n, Recording r, File sound, String ext, Recording.Data d) throws IOException {
        for (Recording x : n.recordings) if (x.id.equals(r.id)) return;
        r.name = T.s("录音 {0}", new SimpleDateFormat(T.s("M月d日 HH:mm"), T.locale()).format(new Date(r.start)));
        // Two that began in the same minute need different names.
        String name = r.name;
        for (int i = 2; named(n, r.name); i++) r.name = T.s("{0}（{1}）", name, i);
        r.audio = lib.addAsset(n, sound, ext);
        if (!d.marks.isEmpty()) r.data = lib.addAsset(n, d.bytes(), "json");
        List<Recording> l = new ArrayList<>(n.recordings);
        l.add(r);
        n.recordings = l;
        lib.save(n);
    }

    private static boolean named(Note n, String name) {
        for (Recording x : n.recordings) if (x.name.equals(name)) return true;
        return false;
    }

    /** A sound file from elsewhere, for example a recording made with a phone. */
    public static Recording bring(Library lib, Note n, File f, String name, String ext) throws IOException {
        Recording r = new Recording();
        r.start = System.currentTimeMillis();
        r.ms = Sound.length(f);
        add(lib, n, r, f, ext, new Recording.Data());
        if (!name.isEmpty()) r.name = name;
        lib.save(n);
        return r;
    }

    public static Recording.Data data(Library lib, Note n, Recording r) {
        if (r.data != null) try {
            return Recording.Data.parse(Files.readText(lib.asset(n, r.data)));
        } catch (IOException | org.json.JSONException | RuntimeException e) {
            Log.w("Mohen", "recording data: " + e);
        }
        return new Recording.Data();
    }

    static void setData(Library lib, Note n, Recording r, Recording.Data d) throws IOException {
        String old = r.data;
        r.data = lib.addAsset(n, d.bytes(), "json");
        lib.save(n);
        forget(lib, n, old);
    }

    public static void delete(Library lib, Note n, Recording r) {
        List<Recording> l = new ArrayList<>(n.recordings);
        l.remove(r);
        n.recordings = l;
        lib.save(n);
        forget(lib, n, r.audio);
        forget(lib, n, r.data);
    }

    /** Removes a file no recording uses any more, after the new note.json is on the disk. */
    private static void forget(Library lib, Note n, String asset) {
        if (asset != null) lib.write(() -> {
            for (Recording x : n.recordings) if (asset.equals(x.audio) || asset.equals(x.data)) return;
            lib.asset(n, asset).delete();
        });
    }
}
