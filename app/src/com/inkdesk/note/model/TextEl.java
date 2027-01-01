package com.inkdesk.note.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A typed text box. w/h are measured by the UI when the text is laid out. */
public final class TextEl extends Element {
    public final String text;
    public final int color;
    public final float size, w, h;
    public final float[] m;
    /** "" = the system font, "serif", "mono" or "file:name"; a * at the end = bold. */
    public final String font;

    public TextEl(String text, int color, float size, float w, float h, float[] m) { this(text, color, size, w, h, m, ""); }

    public TextEl(String text, int color, float size, float w, float h, float[] m, String font) {
        this.font = font;
        this.text = text;
        this.color = color;
        this.size = size;
        this.w = w;
        this.h = h;
        this.m = m;
        float[] q = ImageEl.quad(m, w, h);
        l = ImageEl.min(q, 0); t = ImageEl.min(q, 1); r = ImageEl.max(q, 0); b = ImageEl.max(q, 1);
    }

    /** Text in the system font stays readable for versions up to 1.12. */
    @Override public int type() { return font.isEmpty() ? TEXT : TEXT_FONT; }

    @Override public Element transformed(float[] n) {
        return like(new TextEl(text, color, size, w, h, ImageEl.concat(n, m), font));
    }

    @Override protected void writeBody(DataOutputStream out) throws IOException {
        byte[] s = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(s.length);
        out.write(s);
        out.writeInt(color);
        out.writeFloat(size);
        out.writeFloat(w);
        out.writeFloat(h);
        for (float v : m) out.writeFloat(v);
        if (!font.isEmpty()) out.writeUTF(font);
    }

    static TextEl readBody(DataInputStream in, boolean font) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 4_000_000) throw new IOException("bad text length " + n);
        byte[] s = new byte[n];
        in.readFully(s);
        int color = in.readInt();
        float size = in.readFloat(), w = in.readFloat(), h = in.readFloat();
        float[] m = new float[6];
        for (int i = 0; i < 6; i++) m[i] = in.readFloat();
        return new TextEl(new String(s, StandardCharsets.UTF_8), color, size, w, h, m, font ? in.readUTF() : "");
    }
}
