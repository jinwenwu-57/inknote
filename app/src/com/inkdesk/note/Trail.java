package com.inkdesk.note;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Last steps before something went wrong: a short log that reaches the disk line by line. It holds events and
 * times only, never what is written. Read it with: adb shell cat /sdcard/Android/data/com.inkdesk.note/files/trail.txt
 */
public final class Trail {
    private static final long MAX = 200_000;
    private static File file;

    private Trail() {}

    static synchronized void start(Context c) {
        File d = c.getExternalFilesDir(null);
        if (d == null) return;
        InkTrace.start(d);
        file = new File(d, "trail.txt");
        if (file.length() > MAX) {
            File old = new File(d, "trail-old.txt");
            old.delete();
            file.renameTo(old);
        }
        add("app start, tablet up " + SystemClock.elapsedRealtime() / 1000 + " s");
    }

    public static synchronized void add(String what) {
        Log.i("Mohen", what);
        if (file == null) return;
        String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS ", Locale.ROOT).format(new Date()) + what + "\n";
        try (FileOutputStream o = new FileOutputStream(file, true)) {
            o.write(line.getBytes("UTF-8"));
            FileDescriptor fd = o.getFD();
            fd.sync();
        } catch (IOException e) {
            Log.w("Mohen", "trail: " + e);
        }
    }
}
