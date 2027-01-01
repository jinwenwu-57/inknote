package com.inkdesk.note.rec;

import android.app.ActivityManager;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Speech recognition in a process of its own. It works through files/stt and ends when nothing is left to do. */
public class SttService extends Service {
    /** Two of the eight cores while a note is open, so the pen stays smooth; four otherwise. */
    private static final int THREADS_WRITING = 2, THREADS_IDLE = 4;
    private static final int VAD_WINDOW = 512;
    private Thread worker;
    private volatile boolean stop;
    private volatile int asked;
    private PowerManager.WakeLock awake;
    private File dir;
    private String shown = "";
    /** Loading takes most of a minute, so it is done once for all recordings that wait. */
    private OfflineRecognizer loaded;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        startForeground(2, RecordService.note(this, T.s("墨痕正在转文字"), T.s("在平板上完成，不上传录音")).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        asked = id;
        dir = Speech.dir(this);
        if (worker == null) {
            awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Mohen:speech");
            awake.acquire(6 * 3600_000L);
            worker = new Thread(this::work, "speech");
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stop = true;
        if (awake != null && awake.isHeld()) awake.release();
        // The model's memory goes back to the system at once.
        Process.killProcess(Process.myPid());
    }

    private void work() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        while (!stop) {
            int seen = asked;
            boolean any = false;
            try {
                any = step();
            } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
                Log.e("Mohen", "speech", e);
            }
            if (any) continue;
            new File(dir, "status").delete();
            if (stopSelfResult(seen)) return;
            SystemClock.sleep(200);
        }
    }

    /** Does one thing. Returns false when there is nothing left. */
    private boolean step() throws IOException {
        File model = SpeechModel.dir(getFilesDir()), want = new File(dir, "want-model");
        File job = next();
        if (!SpeechModel.ready(model)) {
            if (!want.exists() && job == null) return false;
            try {
                SpeechModel.download(model, p -> {
                    status("model", p);
                    return !stop && dir.exists() && (want.exists() || next() != null);
                });
            } catch (SpeechModel.Stopped e) {
                return false;
            } catch (IOException e) {
                want.delete();
                Files.writeAtomic(new File(dir, "model-error"), String.valueOf(e.getMessage()).getBytes(StandardCharsets.UTF_8));
                if (job != null) fail(job, T.s("语音包{0}", e.getMessage()));
                tell();
                return false;
            }
        }
        if (want.exists()) {
            want.delete();
            tell();
        }
        if (job == null) return false;
        File out = new File(dir, job.getName().replace(".job", ".out"));
        try {
            transcribe(new JSONObject(Files.readText(job)), job, out);
        } catch (IOException | JSONException | RuntimeException e) {
            Log.e("Mohen", "speech", e);
            fail(job, e.getMessage() == null ? e.toString() : e.getMessage());
        }
        tell();
        return true;
    }

    /** The oldest job that has no result yet. */
    private File next() {
        File[] l = dir.listFiles((d, n) -> n.endsWith(".job"));
        File best = null;
        if (l != null) for (File f : l) {
            Object[] s = Speech.read(new File(dir, f.getName().replace(".job", ".out")), new Recording.Data());
            if ((int) s[1] == 0 && s[3] == null && (best == null || f.lastModified() < best.lastModified())) best = f;
        }
        return best;
    }

    private void fail(File job, String why) throws IOException {
        try {
            line(new File(dir, job.getName().replace(".job", ".out")), new JSONObject().put("error", why));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private void tell() { sendBroadcast(new Intent(this, Speech.Done.class)); }

    private void status(String what, int percent) {
        String s = what + "\t" + percent;
        if (s.equals(shown)) return;
        shown = s;
        File f = new File(dir, "status"), t = new File(dir, "status.tmp");
        try (FileOutputStream o = new FileOutputStream(t)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w("Mohen", "status: " + e);
        }
        t.renameTo(f);
        if (percent % 10 == 0) getSystemService(NotificationManager.class).notify(2,
                RecordService.note(this, what.equals("model") ? T.s("墨痕正在下载语音包") : T.s("墨痕正在转文字"), percent + "%").build());
    }

    private static void line(File out, JSONObject o) throws IOException {
        // The leading line break ends a line that a crash cut off.
        try (FileOutputStream f = new FileOutputStream(out, true)) {
            f.write(("\n" + o).getBytes(StandardCharsets.UTF_8));
            f.getFD().sync();
        }
    }

    private void transcribe(JSONObject job, File jobFile, File out) throws IOException, JSONException {
        String id = jobFile.getName().replace(".job", "");
        Object[] before = Speech.read(out, new Recording.Data());
        long from = (long) before[0], length = Math.max(1, job.optLong("ms"));
        if ((int) before[2] >= 3) throw new IOException(T.s("转文字几次都中断了，可以稍后再试"));
        line(out, new JSONObject().put("start", 1));
        File audio = new File(job.getString("audio"));
        if (!audio.exists()) throw new IOException(T.s("录音文件不在了"));
        ActivityManager.MemoryInfo mem = new ActivityManager.MemoryInfo();
        ((ActivityManager) getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mem);
        if (mem.availMem - mem.threshold < 400_000_000L) throw new IOException(T.s("内存不足，关掉几个应用后再试"));
        status(id, (int) Math.min(99, from * 100 / length));

        long begin = SystemClock.elapsedRealtime();
        if (loaded == null) loaded = recognizer(job.optBoolean("writing") ? THREADS_WRITING : THREADS_IDLE);
        OfflineRecognizer rec = loaded;
        Vad vad = vad();
        Log.i("Mohen", "speech model loaded in " + (SystemClock.elapsedRealtime() - begin) + " ms");
        try {
            long[] first = {0}, fed = {0};
            float[] rest = new float[VAD_WINDOW];
            int[] kept = {0};
            boolean[] cancelled = {false};
            // The first sample's time is only known after decoding began, but it is the same for seeks to the same place.
            long start = from == 0 ? 0 : Sound.decode(audio, from, s -> false);
            first[0] = start;
            Sound.decode(audio, from, s -> {
                for (int k = 0; k < s.length; ) {
                    int n = Math.min(VAD_WINDOW - kept[0], s.length - k);
                    System.arraycopy(s, k, rest, kept[0], n);
                    kept[0] += n;
                    k += n;
                    if (kept[0] < VAD_WINDOW) break;
                    vad.acceptWaveform(rest);
                    kept[0] = 0;
                    fed[0] += VAD_WINDOW;
                    if (!vad.empty()) segments(vad, rec, out, first[0]);
                }
                long now = first[0] + fed[0] * 1000 / Sound.RATE;
                status(id, (int) Math.min(99, now * 100 / length));
                if (stop || !jobFile.exists()) {
                    cancelled[0] = true;
                    return false;
                }
                return true;
            });
            if (cancelled[0]) return;
            vad.flush();
            segments(vad, rec, out, first[0]);
            line(out, new JSONObject().put("done", 1));
            long took = SystemClock.elapsedRealtime() - begin;
            Log.i("Mohen", "speech: " + (length - from) / 1000 + " s of sound in " + took / 1000 + " s");
        } finally {
            vad.release();
        }
    }

    private void segments(Vad vad, OfflineRecognizer rec, File out, long base) throws IOException {
        while (!vad.empty()) {
            SpeechSegment s = vad.front();
            vad.pop();
            float[] x = s.getSamples();
            long t = base + s.getStart() * 1000L / Sound.RATE, e = t + x.length * 1000L / Sound.RATE;
            OfflineStream q = rec.createStream();
            String text;
            try {
                q.acceptWaveform(x, Sound.RATE);
                rec.decode(q);
                text = Recording.tidy(rec.getResult(q).getText());
            } finally {
                q.release();
            }
            try {
                JSONObject o = new JSONObject().put("p", e);
                if (!text.isEmpty()) o.put("t", t).put("e", e).put("x", text);
                line(out, o);
            } catch (JSONException err) {
                throw new IOException(err);
            }
        }
    }

    private OfflineRecognizer recognizer(int threads) {
        File d = SpeechModel.dir(getFilesDir());
        OfflineTransducerModelConfig t = new OfflineTransducerModelConfig();
        t.setEncoder(new File(d, SpeechModel.ENCODER).getPath());
        t.setDecoder(new File(d, SpeechModel.DECODER).getPath());
        t.setJoiner(new File(d, SpeechModel.JOINER).getPath());
        OfflineModelConfig m = new OfflineModelConfig();
        m.setTransducer(t);
        m.setTokens(new File(d, SpeechModel.TOKENS).getPath());
        m.setNumThreads(threads);
        OfflineRecognizerConfig c = new OfflineRecognizerConfig();
        c.setModelConfig(m);
        return new OfflineRecognizer(null, c);
    }

    private Vad vad() {
        SileroVadModelConfig s = new SileroVadModelConfig();
        s.setModel("silero_vad.int8.onnx");
        s.setMinSilenceDuration(0.5f);
        s.setMaxSpeechDuration(18);
        s.setWindowSize(VAD_WINDOW);
        VadModelConfig c = new VadModelConfig();
        c.setSileroVadModelConfig(s);
        c.setSampleRate(Sound.RATE);
        return new Vad(getAssets(), c);
    }
}
