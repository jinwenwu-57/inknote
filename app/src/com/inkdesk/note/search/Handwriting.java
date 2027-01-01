package com.inkdesk.note.search;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.MlKitException;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.vision.digitalink.common.RecognitionCandidate;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions;
import com.google.mlkit.vision.digitalink.recognition.Ink;
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext;
import com.google.mlkit.vision.digitalink.recognition.WritingArea;
import com.inkdesk.note.T;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.InkLines;
import com.inkdesk.note.model.Stroke;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Handwriting to text, on the device (ML Kit). Chinese and English models run side by side. Never call on the main thread. */
public final class Handwriting {
    public static final class Line {
        /** Most likely reading, and all readings worth searching. */
        public String best, all;
        public float l, t, r, b;
    }

    private static final String[] TAGS = {"zh-Hani-CN", "en-US"};
    private static final DigitalInkRecognizer[] READERS = new DigitalInkRecognizer[2];

    private Handwriting() {}

    private static DigitalInkRecognitionModel model(int i) throws IOException {
        try {
            DigitalInkRecognitionModelIdentifier id = DigitalInkRecognitionModelIdentifier.fromLanguageTag(TAGS[i]);
            if (id == null) throw new IOException(T.s("没有 {0} 识别模型", TAGS[i]));
            return DigitalInkRecognitionModel.builder(id).build();
        } catch (MlKitException e) {
            throw new IOException(e);
        }
    }

    public static boolean ready() {
        try {
            for (int i = 0; i < 2; i++) if (!wait(RemoteModelManager.getInstance().isModelDownloaded(model(i)), 20)) return false;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static void download() throws IOException {
        for (int i = 0; i < 2; i++) wait(RemoteModelManager.getInstance().download(model(i), new DownloadConditions.Builder().build()), 180);
    }

    static <R> R wait(com.google.android.gms.tasks.Task<R> t, int seconds) throws IOException {
        try {
            return Tasks.await(t, seconds, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause() == null ? e.toString() : e.getCause().getMessage(), e.getCause());
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IOException(T.s("等待超时，请检查网络后再试"), e);
        } catch (InterruptedException e) {
            throw new IOException(e);
        }
    }

    public static synchronized List<Line> read(List<? extends Element> els) throws IOException {
        List<Line> r = new ArrayList<>();
        for (InkLines.Line n : InkLines.of(els)) {
            Ink.Builder ink = Ink.builder();
            for (Stroke s : n.strokes) {
                Ink.Stroke.Builder b = Ink.Stroke.builder();
                float px = Float.NaN, py = 0;
                for (int i = 0; i < s.p.length; i += 3) {
                    float x = s.p[i], y = s.p[i + 1];
                    if (i > 0 && i < s.p.length - 3 && Math.hypot(x - px, y - py) < 3) continue;
                    b.addPoint(Ink.Point.create(x, y));
                    px = x;
                    py = y;
                }
                ink.addStroke(b.build());
            }
            Ink all = ink.build();
            RecognitionContext area = RecognitionContext.builder().setPreContext("").setWritingArea(new WritingArea(Math.max(1, n.r - n.l), Math.max(1, n.height()))).build();
            Line x = new Line();
            x.l = n.l; x.t = n.t; x.r = n.r; x.b = n.b;
            StringBuilder every = new StringBuilder();
            String[] top = {"", ""};
            for (int i = 0; i < 2; i++) {
                if (READERS[i] == null) READERS[i] = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model(i)).build());
                List<RecognitionCandidate> cs = wait(READERS[i].recognize(all, area), 30).getCandidates();
                if (!cs.isEmpty()) top[i] = cs.get(0).getText();
                for (int k = 0; k < Math.min(6, cs.size()); k++) every.append(cs.get(k).getText()).append('\n');
            }
            x.best = SearchText.chinese(top[0]) || top[1].isEmpty() ? top[0] : top[1];
            x.all = every.toString();
            r.add(x);
        }
        return r;
    }

    /** Frees the models' memory. */
    public static synchronized void close() {
        for (int i = 0; i < 2; i++) {
            if (READERS[i] != null) READERS[i].close();
            READERS[i] = null;
        }
    }
}
