package com.inkdesk.note.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** The card of a recording on a page. The sound itself belongs to the note, so removing the card never removes the sound. */
public final class SoundEl extends Element {
    public static final float W = 640, H = 116;

    /** Id of the recording. name and ms are only shown when the note does not have it any more. */
    public final String rec, name;
    public final long ms;
    public final float[] m;

    public SoundEl(String rec, String name, long ms, float[] m) {
        this.rec = rec;
        this.name = name;
        this.ms = ms;
        this.m = m;
        float[] q = ImageEl.quad(m, W, H);
        l = ImageEl.min(q, 0); t = ImageEl.min(q, 1); r = ImageEl.max(q, 0); b = ImageEl.max(q, 1);
    }

    @Override public int type() { return SOUND; }

    @Override public Element transformed(float[] n) { return like(new SoundEl(rec, name, ms, ImageEl.concat(n, m))); }

    @Override protected void writeBody(DataOutputStream out) throws IOException {
        out.writeUTF(rec);
        out.writeUTF(name.length() > 200 ? name.substring(0, 200) : name);
        out.writeLong(ms);
        for (float v : m) out.writeFloat(v);
    }

    static SoundEl readBody(DataInputStream in) throws IOException {
        String rec = in.readUTF(), name = in.readUTF();
        long ms = in.readLong();
        float[] m = new float[6];
        for (int i = 0; i < 6; i++) m[i] = in.readFloat();
        return new SoundEl(rec, name, ms, m);
    }
}
