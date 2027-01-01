package com.inkdesk.note.model;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Page file: "INKP", version, then records {len, payload, crc32}. Every edit is appended and fsynced, so a crash
 * or power loss can only damage the last record, which is dropped (and cut off) on the next load.
 */
public final class PageLog {
    private static final int MAGIC = 0x494E4B50, VERSION = 1;

    private PageLog() {}

    public static final class Loaded {
        public final List<Element> elements = new ArrayList<>();
        public int records;
        /** Bytes of damaged tail that were ignored. */
        public long dropped;
        /** Elements whose id had been given away a second time. */
        public int rescued;
    }

    static byte[] encode(Edit e) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(e.removed.size());
        for (Element x : e.removed) out.writeLong(x.id);
        out.writeInt(e.added.size());
        for (Element x : e.added) x.write(out);
        byte[] payload = bytes.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(payload);
        return ByteBuffer.allocate(payload.length + 8).putInt(payload.length).put(payload).putInt((int) crc.getValue()).array();
    }

    private static byte[] header() {
        return ByteBuffer.allocate(8).putInt(MAGIC).putInt(VERSION).array();
    }

    public static void append(File f, Edit e) throws IOException {
        byte[] rec = encode(e);
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            if (raf.length() < 8) {
                raf.setLength(0);
                raf.write(header());
            }
            long end = raf.length();
            try {
                raf.seek(end);
                raf.write(rec);
                raf.getFD().sync();
            } catch (IOException x) {
                // Half a record in the middle would hide everything written after it.
                raf.setLength(end);
                throw x;
            }
        }
    }

    /** Rewrites the file as one record holding only live elements. */
    public static void compact(File f, List<Element> elements) throws IOException {
        Files.writeAtomic(f, snapshot(elements));
    }

    public static byte[] snapshot(List<Element> elements) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(header());
        if (!elements.isEmpty()) out.write(encode(new Edit(new ArrayList<>(), elements)));
        return out.toByteArray();
    }

    public static Loaded load(File f) throws IOException {
        if (!f.exists()) return new Loaded();
        Loaded r = parse(Files.readAll(new FileInputStream(f)));
        if (r.dropped > 0) {
            // Keep the damaged original for inspection, then cut the tail so new records stay readable.
            Files.copy(f, new File(f.getPath() + ".damaged-" + System.currentTimeMillis()));
            try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
                raf.setLength(raf.length() - r.dropped);
                raf.getFD().sync();
            }
        }
        return r;
    }

    public static Loaded parse(byte[] data) throws IOException {
        Loaded r = new Loaded();
        ByteBuffer buf = ByteBuffer.wrap(data);
        if (data.length < 8) {
            r.dropped = data.length;
            return r;
        }
        if (buf.getInt() != MAGIC) throw new IOException("not an ink page");
        int v = buf.getInt();
        if (v > VERSION) throw new IOException("page written by a newer app version (" + v + ")");
        LinkedHashMap<Long, Element> live = new LinkedHashMap<>();
        while (buf.remaining() >= 8) {
            int start = buf.position();
            int len = buf.getInt();
            if (len < 0 || len > buf.remaining() - 4) {
                buf.position(start);
                break;
            }
            byte[] payload = new byte[len];
            buf.get(payload);
            CRC32 crc = new CRC32();
            crc.update(payload);
            if (buf.getInt() != (int) crc.getValue()) {
                buf.position(start);
                break;
            }
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            for (int i = in.readInt(); i > 0; i--) live.remove(in.readLong());
            for (int i = in.readInt(); i > 0; i--) {
                Element e = Element.read(in);
                Element same = live.remove(e.id);
                if (same != null) {
                    // Versions up to 1.3 could give a new stroke the id of an old one. Both are real, so the old one
                    // gets another id: always the same one, because later records refer to it.
                    do same.id = other(same.id); while (live.containsKey(same.id) || same.id == e.id);
                    live.put(same.id, same);
                    r.rescued++;
                }
                live.put(e.id, e);
            }
            r.records++;
        }
        r.dropped = buf.remaining();
        r.elements.addAll(live.values());
        r.elements.sort(ORDER);
        return r;
    }

    private static long other(long id) {
        long x = id + 0x9E3779B97F4A7C15L;
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        x = (x ^ (x >>> 31)) & Long.MAX_VALUE;
        return x == 0 ? 1 : x;
    }

    public static final java.util.Comparator<Element> ORDER = (x, y) ->
            x.layer != y.layer ? Integer.compare(x.layer, y.layer) : Long.compare(x.z, y.z);
}
