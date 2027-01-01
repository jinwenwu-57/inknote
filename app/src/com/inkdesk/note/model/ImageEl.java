package com.inkdesk.note.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** A placed picture. m maps the cropped picture (0,0)-(w,h) to the page; the asset itself is never modified. */
public final class ImageEl extends Element {
    public final String asset;
    public final float[] m;
    /** Crop rectangle in asset pixels. */
    public final int cl, ct, cr, cb;
    /** 255 = opaque. */
    public final int alpha;

    public ImageEl(String asset, float[] m, int cl, int ct, int cr, int cb) { this(asset, m, cl, ct, cr, cb, 255); }

    public ImageEl(String asset, float[] m, int cl, int ct, int cr, int cb, int alpha) {
        this.alpha = Math.max(0, Math.min(255, alpha));
        this.asset = asset;
        this.m = m;
        this.cl = cl; this.ct = ct; this.cr = cr; this.cb = cb;
        float[] q = quad(m, cr - cl, cb - ct);
        l = min(q, 0); t = min(q, 1); r = max(q, 0); b = max(q, 1);
    }

    static float[] quad(float[] m, float w, float h) {
        return new float[]{m[4], m[5], m[0] * w + m[4], m[1] * w + m[5],
                m[0] * w + m[2] * h + m[4], m[1] * w + m[3] * h + m[5], m[2] * h + m[4], m[3] * h + m[5]};
    }

    static float min(float[] q, int o) { return Math.min(Math.min(q[o], q[o + 2]), Math.min(q[o + 4], q[o + 6])); }
    static float max(float[] q, int o) { return Math.max(Math.max(q[o], q[o + 2]), Math.max(q[o + 4], q[o + 6])); }

    public static float[] concat(float[] n, float[] m) {
        return new float[]{n[0] * m[0] + n[2] * m[1], n[1] * m[0] + n[3] * m[1],
                n[0] * m[2] + n[2] * m[3], n[1] * m[2] + n[3] * m[3],
                n[0] * m[4] + n[2] * m[5] + n[4], n[1] * m[4] + n[3] * m[5] + n[5]};
    }

    /** Same picture and position with a different crop (new crop in asset pixels). */
    public ImageEl cropped(int l2, int t2, int r2, int b2) {
        return like(new ImageEl(asset, concat(m, new float[]{1, 0, 0, 1, l2 - cl, t2 - ct}), l2, t2, r2, b2, alpha));
    }

    public ImageEl faded(int alpha) { return like(new ImageEl(asset, m, cl, ct, cr, cb, alpha)); }

    /** An opaque picture stays readable for versions up to 1.13. */
    @Override public int type() { return alpha == 255 ? IMAGE : IMAGE_FADED; }

    @Override public Element transformed(float[] n) {
        return like(new ImageEl(asset, concat(n, m), cl, ct, cr, cb, alpha));
    }

    @Override protected void writeBody(DataOutputStream out) throws IOException {
        out.writeUTF(asset);
        for (float v : m) out.writeFloat(v);
        out.writeInt(cl);
        out.writeInt(ct);
        out.writeInt(cr);
        out.writeInt(cb);
        if (alpha != 255) out.writeByte(alpha);
    }

    static ImageEl readBody(DataInputStream in, boolean faded) throws IOException {
        String asset = in.readUTF();
        float[] m = new float[6];
        for (int i = 0; i < 6; i++) m[i] = in.readFloat();
        return new ImageEl(asset, m, in.readInt(), in.readInt(), in.readInt(), in.readInt(), faded ? in.readUnsignedByte() : 255);
    }
}
