package com.inkdesk.note.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.SecureRandom;

/** One immutable object on a page. Coordinates are page units (1 unit = 1 screen pixel at 100% zoom). */
public abstract class Element {
    public static final int STROKE = 1, IMAGE = 2, TEXT = 3, SOUND = 4, TEXT_FONT = 5, IMAGE_FADED = 6;

    public long id;
    public int layer;
    /** Stacking order inside a layer. Fragments keep the z of the stroke they came from. */
    public long z;
    public float l, t, r, b;

    public abstract int type();
    /** m = {a,b,c,d,e,f}: x' = a*x + c*y + e, y' = b*x + d*y + f */
    public abstract Element transformed(float[] m);
    protected abstract void writeBody(DataOutputStream out) throws IOException;

    /**
     * Not ThreadLocalRandom: Android seeds it once before apps are forked, so after every restart it repeats the same
     * numbers, and new strokes replaced old ones that had the same id.
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    public static long newId() {
        long id;
        do id = RANDOM.nextLong() & Long.MAX_VALUE; while (id == 0);
        return id;
    }

    /**
     * What a moved, recoloured or partly erased element has in common with the one it was: recordings know strokes by
     * their id, and lost them with every change up to 1.11. {@link #like} keeps these bits and renews the rest.
     */
    public static long origin(long id) { return id >>> 32; }

    public <T extends Element> T like(T other) {
        do other.id = id & 0x7FFFFFFF00000000L | newId() & 0xFFFFFFFFL; while (other.id == id || other.id == 0);
        other.layer = layer;
        other.z = z;
        return other;
    }

    public boolean intersects(float x0, float y0, float x1, float y1) {
        return l <= x1 && r >= x0 && t <= y1 && b >= y0;
    }

    public final void write(DataOutputStream out) throws IOException {
        out.writeByte(type());
        out.writeLong(id);
        out.writeByte(layer);
        out.writeLong(z);
        writeBody(out);
    }

    public static Element read(DataInputStream in) throws IOException {
        int type = in.readByte();
        long id = in.readLong();
        int layer = in.readByte();
        long z = in.readLong();
        Element e;
        switch (type) {
            case STROKE: e = Stroke.readBody(in); break;
            case IMAGE: e = ImageEl.readBody(in, false); break;
            case IMAGE_FADED: e = ImageEl.readBody(in, true); break;
            case TEXT: e = TextEl.readBody(in, false); break;
            case TEXT_FONT: e = TextEl.readBody(in, true); break;
            case SOUND: e = SoundEl.readBody(in); break;
            default: throw new IOException("unknown element type " + type);
        }
        e.id = id;
        e.layer = layer;
        e.z = z;
        return e;
    }

    static float scaleOf(float[] m) {
        return (float) Math.sqrt(Math.abs(m[0] * m[3] - m[1] * m[2]));
    }

    static void writeVar(DataOutputStream out, int v) throws IOException {
        int n = (v << 1) ^ (v >> 31);
        while ((n & ~0x7F) != 0) {
            out.writeByte((n & 0x7F) | 0x80);
            n >>>= 7;
        }
        out.writeByte(n);
    }

    static int readVar(DataInputStream in) throws IOException {
        int n = 0, shift = 0, c;
        do {
            c = in.readUnsignedByte();
            n |= (c & 0x7F) << shift;
            shift += 7;
        } while ((c & 0x80) != 0 && shift < 35);
        return (n >>> 1) ^ -(n & 1);
    }
}
