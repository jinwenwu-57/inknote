package com.inkdesk.note.search;

import android.os.Handler;
import android.os.Looper;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.IOException;

/** Chinese-English translation on the device (ML Kit). The text never leaves the tablet. Never call on the main thread. */
public final class Translate {
    private static final long KEEP_MS = 90_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable CLOSE = () -> new Thread(Translate::close, "translate-close").start();
    private static Translator translator;
    private static boolean toChinese;

    private Translate() {}

    /** English is built in; only the Chinese model has to be fetched, about 30 MB. */
    public static boolean ready() {
        try {
            return Handwriting.wait(RemoteModelManager.getInstance().isModelDownloaded(new TranslateRemoteModel.Builder(TranslateLanguage.CHINESE).build()), 20);
        } catch (IOException e) {
            return false;
        }
    }

    public static void download() throws IOException {
        Handwriting.wait(RemoteModelManager.getInstance().download(new TranslateRemoteModel.Builder(TranslateLanguage.CHINESE).build(),
                new DownloadConditions.Builder().build()), 240);
    }

    /** Chinese becomes English, everything else Chinese. */
    public static synchronized String text(String s) throws IOException {
        MAIN.removeCallbacks(CLOSE);
        boolean zh = !SearchText.chinese(s);
        if (translator == null || zh != toChinese) {
            close();
            toChinese = zh;
            translator = Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(zh ? TranslateLanguage.ENGLISH : TranslateLanguage.CHINESE)
                    .setTargetLanguage(zh ? TranslateLanguage.CHINESE : TranslateLanguage.ENGLISH).build());
        }
        Handwriting.wait(translator.downloadModelIfNeeded(), 240);
        StringBuilder out = new StringBuilder();
        // The model works sentence by sentence and loses the thread in long input.
        for (String p : s.split("(?<=[.!?][\"”)]?)\\s+(?=[A-Z\"“(\\u4E00-\\u9FFF])|(?<=[。！？；])|\\n+")) {
            if (p.trim().isEmpty()) continue;
            if (out.length() > 0 && !zh) out.append(' ');
            out.append(Handwriting.wait(translator.translate(p.trim()), 60));
        }
        MAIN.postDelayed(CLOSE, KEEP_MS);
        return out.toString();
    }

    public static synchronized void close() {
        if (translator != null) translator.close();
        translator = null;
    }
}
