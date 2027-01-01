package com.inkdesk.note.rec;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.function.IntPredicate;

/**
 * The offline speech model (X-ASR Zipformer, Chinese and English with punctuation, Apache-2.0). It is fetched once, from a
 * fixed version, and every file is checked against its known SHA-256 before it is used.
 */
final class SpeechModel {
    private static final String BASE = "https://huggingface.co/csukuangfj2/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03/resolve/ce812cc05d858539a68dd42e86f4fd7a9ce1acf0/";
    static final String ENCODER = "encoder-epoch-99-avg-1.int8.onnx", DECODER = "decoder-epoch-99-avg-1.onnx",
            JOINER = "joiner-epoch-99-avg-1.int8.onnx", TOKENS = "tokens.txt";
    private static final Object[][] FILES = {
            {TOKENS, 58806L, "b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c"},
            {JOINER, 2581422L, "aedb7fa697b2ab43f20499826fff7c997eea7d67db77be97769aeeeb726e63b3"},
            {DECODER, 11309084L, "a9fe7c320337e6f510809c028a8accf074d45f42aab852e2d29830babc41a3f9"},
            {ENCODER, 161744450L, "fe0198b52626f2a1012ebb6d6a7259c5137c4c964f3a524135e353f4687b5d14"}};
    static final long TOTAL = 175_693_762L;
    /** Bytes per second at most, and how much is written before it is forced to the disk. The flash gets time to breathe. */
    private static final long SPEED = 5_000_000, STEP = 2_000_000;

    private SpeechModel() {}

    static File dir(File filesDir) { return new File(filesDir, "speech"); }

    static boolean ready(File dir) {
        for (Object[] f : FILES) if (new File(dir, (String) f[0]).length() != (long) f[1]) return false;
        return true;
    }

    /** Continues where an earlier attempt stopped. progress gets the percentage and returns false to stop. */
    static void download(File dir, IntPredicate progress) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(T.s("无法创建目录"));
        if (dir.getUsableSpace() < TOTAL + 500_000_000L) throw new IOException(T.s("存储空间不足"));
        long done = 0;
        for (Object[] f : FILES) {
            File to = new File(dir, (String) f[0]);
            if (to.length() != (long) f[1]) one(to, (long) f[1], (String) f[2], done, progress);
            done += (long) f[1];
        }
        Files.syncDir(dir);
    }

    private static void one(File to, long size, String sha, long before, IntPredicate progress) throws IOException {
        File part = new File(to.getPath() + ".part");
        IOException last = null;
        for (int tries = 0; tries < 6 && part.length() < size; tries++) {
            if (tries > 0) sleep(3000L * tries);
            long had = part.length();
            try {
                fetch(to.getName(), part, size, before, progress);
            } catch (Stopped e) {
                throw e;
            } catch (IOException e) {
                last = e;
            }
            if (part.length() > had) tries = 0;
        }
        if (part.length() != size) {
            if (part.length() > size) part.delete();
            throw new IOException(T.s("下载没有完成，请检查网络后再试{0}", (last == null ? "" : T.s("（{0}）", last.getMessage()))));
        }
        MessageDigest md = Files.sha256();
        try (InputStream in = new java.io.FileInputStream(part)) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) md.update(b, 0, n);
        }
        if (!Files.hex(md.digest()).equals(sha)) {
            part.delete();
            throw new IOException(T.s("下载的文件校验不对，已丢弃，请再试一次"));
        }
        if (!part.renameTo(to)) throw new IOException(T.s("无法保存语音包"));
    }

    static final class Stopped extends IOException {
        Stopped() { super(T.s("已停止")); }
    }

    private static void fetch(String name, File part, long size, long before, IntPredicate progress) throws IOException {
        long at = part.length();
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + name).openConnection();
        c.setConnectTimeout(20_000);
        c.setReadTimeout(30_000);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (at > 0) c.setRequestProperty("Range", "bytes=" + at + "-");
        try (RandomAccessFile out = new RandomAccessFile(part, "rw")) {
            int code = c.getResponseCode();
            if (code == 200) at = 0;
            else if (code != 206) throw new IOException(T.s("服务器返回 {0}", code));
            out.setLength(at);
            out.seek(at);
            byte[] b = new byte[1 << 16];
            long begin = System.nanoTime(), got = 0, open = 0;
            try (InputStream in = c.getInputStream()) {
                for (int n; (n = in.read(b)) > 0; ) {
                    out.write(b, 0, n);
                    got += n;
                    open += n;
                    if (open >= STEP) {
                        out.getFD().sync();
                        open = 0;
                        if (!progress.test((int) ((before + at + got) * 100 / TOTAL))) throw new Stopped();
                    }
                    long ahead = got * 1000 / SPEED - (System.nanoTime() - begin) / 1_000_000;
                    if (ahead > 20) sleep(ahead);
                }
            } finally {
                out.getFD().sync();
            }
        } finally {
            c.disconnect();
        }
    }

    private static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new Stopped();
        }
    }
}
