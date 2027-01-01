package com.inkdesk.note;

import android.app.Application;

import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.ink.StrokeBuilder;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.search.Index;
import com.inkdesk.note.search.Translate;
import com.inkdesk.note.sync.Backup;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        language(this);
        // Speech recognition has a process of its own, which must not touch the notes.
        if (getProcessName().endsWith(":stt")) return;
        Trail.start(this);
        com.inkdesk.note.ink.InkPaint.fontDir = new java.io.File(getFilesDir(), "fonts");
        StrokeBuilder.pressureGamma = Prefs.gamma(this);
        Library.get(this).write(() -> {
            com.inkdesk.note.model.Files.syncDir(getFilesDir());
            Trail.add("directory sync: " + com.inkdesk.note.model.Files.dirSync);
        });
        Library.get(this).onChanged = () -> {
            Backup.schedule(this, 45_000);
            Index.get(this).refresh(5_000);
        };
        com.inkdesk.note.rec.Outline.words = t -> {
            java.util.List<String> r = new java.util.ArrayList<>();
            android.icu.text.BreakIterator b = android.icu.text.BreakIterator.getWordInstance(java.util.Locale.CHINA);
            b.setText(t);
            for (int from = b.first(), to = b.next(); to != android.icu.text.BreakIterator.DONE; from = to, to = b.next())
                if (Character.isLetterOrDigit(t.charAt(from))) r.add(t.substring(from, to));
            return r;
        };
        new Thread(() -> {
            com.inkdesk.note.rec.Recorder.recover(this);
            com.inkdesk.note.rec.Speech.collect(this);
            com.inkdesk.note.rec.Speech.resume(this);
        }, "recordings").start();
    }

    /** The language chosen in the settings, otherwise Chinese on a Chinese tablet and English everywhere else. */
    public static void language(android.content.Context c) {
        String l = Prefs.get(c).getString("lang", "");
        if (l.isEmpty()) l = c.getResources().getConfiguration().getLocales().get(0).getLanguage().equals("zh") ? "zh" : "en";
        try (java.io.Reader r = l.equals("zh") ? null : new java.io.InputStreamReader(c.getAssets().open("lang/" + l + ".txt"), java.nio.charset.StandardCharsets.UTF_8)) {
            T.load(l, r);
        } catch (java.io.IOException e) {
            android.util.Log.e("Mohen", "language " + l, e);
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration to) {
        super.onConfigurationChanged(to);
        String before = T.lang();
        language(this);
        if (!before.equals(T.lang())) android.util.Log.i("Mohen", "language is now " + T.lang());
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) new Thread(() -> { InkPaint.trim(); Translate.close(); }, "trim").start();
    }
}
