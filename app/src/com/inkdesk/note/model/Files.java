package com.inkdesk.note.model;

import com.inkdesk.note.T;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class Files {
    private Files() {}

    public static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pump(i, out);
            return out.toByteArray();
        }
    }

    public static String readText(File f) throws IOException {
        return new String(readAll(new FileInputStream(f)), StandardCharsets.UTF_8);
    }

    public static void pump(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    public static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
            pump(in, out);
            out.getFD().sync();
        }
    }

    /** Reads a container completely. Fails if anything is missing or differs from its checksum. */
    public static void verify(File f) throws IOException {
        java.util.Set<String> found = new java.util.HashSet<>();
        org.json.JSONObject entries = null;
        byte[] buf = new byte[65536];
        try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(f), 65536))) {
            for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
                found.add(e.getName());
                java.io.ByteArrayOutputStream man = e.getName().equals("manifest.json") ? new java.io.ByteArrayOutputStream() : null;
                // Reading to the end of an entry checks its CRC.
                for (int k; (k = z.read(buf)) > 0; ) if (man != null) man.write(buf, 0, k);
                if (man != null) entries = new org.json.JSONObject(man.toString("UTF-8")).getJSONObject("entries");
            }
            if (entries == null || !found.contains("note.json")) throw new IOException("incomplete");
            for (java.util.Iterator<String> it = entries.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!found.contains(k)) throw new IOException("missing " + k);
            }
        } catch (org.json.JSONException | IllegalArgumentException e) {
            throw new IOException(e);
        }
    }

    /** Forces a file somebody else wrote onto the disk. */
    public static void sync(File f) throws IOException {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "rw")) { r.getFD().sync(); }
    }

    /** What became of the last attempt to force a rename onto the disk; for the trail. */
    public static volatile String dirSync = "none";

    /** A rename survives a crash only once its directory is on the disk too. */
    public static void syncDir(File dir) {
        try (java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ)) {
            c.force(true);
            dirSync = "ok";
        } catch (IOException | RuntimeException e) { // not possible on Windows (unit tests)
            dirSync = e.toString();
        }
    }

    /** Write to a temp file, fsync, rename: readers see either the old or the new content, never half of it. */
    public static void writeAtomic(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            // Windows (unit tests) cannot rename over an existing file.
            if (!f.delete() || !tmp.renameTo(f)) throw new IOException("cannot replace " + f);
        }
        syncDir(f.getAbsoluteFile().getParentFile());
    }

    public static String hex(byte[] d) {
        StringBuilder s = new StringBuilder();
        for (byte b : d) s.append(String.format("%02x", b));
        return s.toString();
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256(byte[] d) { return hex(sha256().digest(d)); }

    public static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    /** File-system and Dropbox safe name. */
    public static String safeName(String s) {
        String n = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (n.endsWith(".")) n = n.substring(0, n.length() - 1).trim();
        if (n.length() > 80) n = n.substring(0, 80).trim();
        return n.isEmpty() ? T.s("未命名") : n;
    }
}
