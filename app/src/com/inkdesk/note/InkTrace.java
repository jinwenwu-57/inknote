package com.inkdesk.note;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * When the pen went down and up and when the screen was refreshed: to see what came last when something goes wrong.
 * Kinds and times only, never positions or what is written. Callers only queue a line; one thread puts it on the disk.
 * Read it with: adb shell cat /sdcard/Android/data/com.inkdesk.note/files/ink.txt
 */
public final class InkTrace {
    private static final class Line {
        final long at = System.currentTimeMillis();
        final String what;
        Line(String what) { this.what = what; }
    }

    private static final BlockingQueue<Line> QUEUE = new LinkedBlockingQueue<>(4000);
    private static volatile boolean on;

    private InkTrace() {}

    static synchronized void start(File dir) {
        if (dir == null || on) return;
        on = true;
        Thread t = new Thread(() -> run(dir), "ink trace");
        t.setDaemon(true);
        t.start();
    }

    /** Never waits; if the disk cannot keep up, lines are dropped. */
    public static void add(String what) { if (on) QUEUE.offer(new Line(what)); }

    private static void run(File dir) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss.SSS ", Locale.ROOT);
        List<Line> l = new ArrayList<>();
        try (Store s = new Store(dir, 200_000)) {
            while (true) {
                l.add(QUEUE.take());
                QUEUE.drainTo(l);
                StringBuilder b = new StringBuilder();
                for (Line x : l) b.append(f.format(new Date(x.at))).append(x.what).append('\n');
                l.clear();
                s.write(b.toString());
            }
        } catch (IOException | InterruptedException e) {
            on = false;
            QUEUE.clear();
        }
    }

    /** A file whose space is taken in advance, so a line costs one small write and no change of the file system. */
    public static final class Store implements Closeable {
        private final File file, old;
        private final int size;
        private RandomAccessFile f;
        private int end;

        public Store(File dir, int size) throws IOException {
            file = new File(dir, "ink.txt");
            old = new File(dir, "ink-old.txt");
            this.size = size;
            open();
        }

        private void open() throws IOException {
            boolean there = file.length() == size;
            f = new RandomAccessFile(file, "rw");
            byte[] b = new byte[size];
            end = 0;
            if (there) {
                f.readFully(b);
                end = size;
                while (end > 0 && b[end - 1] == ' ') end--;
            } else {
                java.util.Arrays.fill(b, (byte) ' ');
                f.setLength(0);
                f.write(b);
                f.getFD().sync();
            }
        }

        public void write(String s) throws IOException {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            if (b.length > size) return;
            if (end + b.length > size) {
                f.close();
                old.delete();
                if (!file.renameTo(old)) file.delete();
                open();
            }
            f.seek(end);
            f.write(b);
            f.getChannel().force(false);
            end += b.length;
        }

        @Override public void close() throws IOException { f.close(); }
    }
}
