package com.inkdesk.note.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A pen stroke. Width is baked into every point, so cutting or scaling a stroke never changes its look. */
public final class Stroke extends Element {
    public static final int BALL = 0, FOUNTAIN = 1, BRUSH = 2, PENCIL = 3, DASH = 4, MARKER = 5;

    public final int tool;
    public final int color;
    /** x, y, width triples. */
    public final float[] p;
    /** Render cache (android.graphics.Path), owned by InkPaint. */
    public transient Object path;

    public Stroke(int tool, int color, float[] p) {
        this.tool = tool;
        this.color = color;
        this.p = p;
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int i = 0; i < p.length; i += 3) {
            float h = p[i + 2] / 2 + 1;
            x0 = Math.min(x0, p[i] - h);
            y0 = Math.min(y0, p[i + 1] - h);
            x1 = Math.max(x1, p[i] + h);
            y1 = Math.max(y1, p[i + 1] + h);
        }
        l = x0; t = y0; r = x1; b = y1;
    }

    @Override public int type() { return STROKE; }

    public Stroke with(int newColor, float widthFactor) {
        float[] q = p.clone();
        for (int i = 2; i < q.length; i += 3) q[i] *= widthFactor;
        return like(new Stroke(tool, newColor, q));
    }

    @Override public Element transformed(float[] m) {
        float s = scaleOf(m);
        float[] q = new float[p.length];
        for (int i = 0; i < p.length; i += 3) {
            q[i] = m[0] * p[i] + m[2] * p[i + 1] + m[4];
            q[i + 1] = m[1] * p[i] + m[3] * p[i + 1] + m[5];
            q[i + 2] = p[i + 2] * s;
        }
        return like(new Stroke(tool, color, q));
    }

    /** True when the eraser capsule (ax,ay)-(bx,by) with radius rad touches the ink. */
    public boolean touches(float ax, float ay, float bx, float by, float rad) {
        if (!intersects(Math.min(ax, bx) - rad, Math.min(ay, by) - rad, Math.max(ax, bx) + rad, Math.max(ay, by) + rad)) return false;
        if (p.length == 3) return distSeg(p[0], p[1], ax, ay, bx, by) <= rad + p[2] / 2;
        for (int i = 0; i + 5 < p.length; i += 3) {
            float d = segSeg(p[i], p[i + 1], p[i + 3], p[i + 4], ax, ay, bx, by);
            if (d <= rad + Math.max(p[i + 2], p[i + 5]) / 2) return true;
        }
        return false;
    }

    /** Removes the part covered by the eraser capsule. Returns null if untouched, else the remaining pieces. */
    public List<Stroke> erase(float ax, float ay, float bx, float by, float rad) {
        if (!touches(ax, ay, bx, by, rad)) return null;
        return cut((x, y, w) -> distSeg(x, y, ax, ay, bx, by) <= rad + w * 0.35f, Math.max(1f, rad * 0.3f));
    }

    public interface Area { boolean contains(float x, float y, float w); }

    /** Removes everything inside the area. Returns null if nothing was inside, else the remaining pieces. */
    public List<Stroke> eraseInside(Area area) {
        boolean hit = false;
        for (int i = 0; i < p.length && !hit; i += 3) {
            hit = area.contains(p[i], p[i + 1], p[i + 2]);
            if (i > 0 && !hit) {
                int k = (int) (Math.hypot(p[i] - p[i - 3], p[i + 1] - p[i - 2]) / 6);
                for (int j = 1; j < k && !hit; j++) {
                    float u = j / (float) k;
                    hit = area.contains(p[i - 3] + (p[i] - p[i - 3]) * u, p[i - 2] + (p[i + 1] - p[i - 2]) * u, p[i + 2]);
                }
            }
        }
        return hit ? cut(area, 6) : null;
    }

    private List<Stroke> cut(Area area, float step) {
        List<Stroke> out = new ArrayList<>();
        Pts cur = new Pts();
        int n = p.length / 3;
        boolean wasIn = area.contains(p[0], p[1], p[2]);
        if (!wasIn) cur.add(p[0], p[1], p[2]);
        for (int i = 1; i < n; i++) {
            int k = i * 3;
            float x0 = p[k - 3], y0 = p[k - 2], w0 = p[k - 1], x1 = p[k], y1 = p[k + 1], w1 = p[k + 2];
            float len = (float) Math.hypot(x1 - x0, y1 - y0);
            int steps = Math.max(1, (int) Math.ceil(len / step));
            float prev = 0;
            for (int s = 1; s <= steps; s++) {
                float u = s / (float) steps;
                boolean in = area.contains(x0 + (x1 - x0) * u, y0 + (y1 - y0) * u, w0 + (w1 - w0) * u);
                if (in != wasIn) {
                    float lo = prev, hi = u;
                    for (int it = 0; it < 8; it++) {
                        float mid = (lo + hi) / 2;
                        boolean mi = area.contains(x0 + (x1 - x0) * mid, y0 + (y1 - y0) * mid, w0 + (w1 - w0) * mid);
                        if (mi == wasIn) lo = mid; else hi = mid;
                    }
                    float c = wasIn ? hi : lo;
                    cur.add(x0 + (x1 - x0) * c, y0 + (y1 - y0) * c, w0 + (w1 - w0) * c);
                    if (!wasIn) flush(cur, out);
                    wasIn = in;
                }
                prev = u;
            }
            if (!wasIn) cur.add(x1, y1, w1);
        }
        flush(cur, out);
        return out;
    }

    private void flush(Pts cur, List<Stroke> out) {
        if (cur.n >= 3) {
            float[] q = cur.toArray();
            float len = 0, w = 0;
            for (int i = 0; i < q.length; i += 3) {
                w = Math.max(w, q[i + 2]);
                if (i > 0) len += Math.hypot(q[i] - q[i - 3], q[i + 1] - q[i - 2]);
            }
            // Crumbs shorter than their own width are what users see as "leftover dots".
            if (len > Math.max(2.5f, w * 0.6f) || p.length == 3) out.add(like(new Stroke(tool, color, q)));
        }
        cur.n = 0;
    }

    public static float distSeg(float x, float y, float ax, float ay, float bx, float by) {
        float dx = bx - ax, dy = by - ay, d2 = dx * dx + dy * dy;
        float u = d2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / d2));
        return (float) Math.hypot(x - ax - u * dx, y - ay - u * dy);
    }

    private static float segSeg(float x0, float y0, float x1, float y1, float ax, float ay, float bx, float by) {
        float d1 = cross(ax, ay, bx, by, x0, y0), d2 = cross(ax, ay, bx, by, x1, y1);
        float d3 = cross(x0, y0, x1, y1, ax, ay), d4 = cross(x0, y0, x1, y1, bx, by);
        if (d1 * d2 < 0 && d3 * d4 < 0) return 0;
        return Math.min(Math.min(distSeg(x0, y0, ax, ay, bx, by), distSeg(x1, y1, ax, ay, bx, by)),
                Math.min(distSeg(ax, ay, x0, y0, x1, y1), distSeg(bx, by, x0, y0, x1, y1)));
    }

    private static float cross(float ax, float ay, float bx, float by, float x, float y) {
        return (bx - ax) * (y - ay) - (by - ay) * (x - ax);
    }

    // ---- storage: 1/16 px coordinates and 1/32 px widths, delta + varint ----

    @Override protected void writeBody(DataOutputStream out) throws IOException {
        out.writeByte(tool);
        out.writeInt(color);
        writeVar(out, p.length / 3);
        int px = 0, py = 0, pw = 0;
        for (int i = 0; i < p.length; i += 3) {
            int x = Math.round(p[i] * 16), y = Math.round(p[i + 1] * 16), w = Math.round(p[i + 2] * 32);
            writeVar(out, x - px);
            writeVar(out, y - py);
            writeVar(out, w - pw);
            px = x; py = y; pw = w;
        }
    }

    static Stroke readBody(DataInputStream in) throws IOException {
        int tool = in.readByte(), color = in.readInt(), n = readVar(in);
        if (n < 1 || n > 1_000_000) throw new IOException("bad point count " + n);
        float[] p = new float[n * 3];
        int x = 0, y = 0, w = 0;
        for (int i = 0; i < p.length; i += 3) {
            x += readVar(in);
            y += readVar(in);
            w += readVar(in);
            p[i] = x / 16f;
            p[i + 1] = y / 16f;
            p[i + 2] = w / 32f;
        }
        return new Stroke(tool, color, p);
    }

    /** Growable float array. */
    public static final class Pts {
        public float[] a = new float[96];
        public int n;

        public void add(float x, float y, float w) {
            if (n + 3 > a.length) a = Arrays.copyOf(a, a.length * 2);
            a[n++] = x;
            a[n++] = y;
            a[n++] = w;
        }

        public float[] toArray() { return Arrays.copyOf(a, n); }
    }

    /** How much of the line lies in a polygon (x, y, _ triples), 0..1. By length: a straight line is stored as very few points. */
    public float inside(float[] poly) {
        if (p.length < 6) return contains(poly, p[0], p[1]) ? 1 : 0;
        double all = 0, in = 0;
        for (int i = 3; i < p.length; i += 3) {
            double d = Math.hypot(p[i] - p[i - 3], p[i + 1] - p[i - 2]);
            int n = (int) Math.max(1, Math.min(200, Math.ceil(d / 6)));
            for (int k = 0; k < n; k++) {
                float u = (k + 0.5f) / n;
                if (contains(poly, p[i - 3] + (p[i] - p[i - 3]) * u, p[i - 2] + (p[i + 1] - p[i - 2]) * u)) in += d / n;
            }
            all += d;
        }
        return all == 0 ? contains(poly, p[0], p[1]) ? 1 : 0 : (float) (in / all);
    }

    public static boolean contains(float[] poly, float x, float y) {
        boolean in = false;
        for (int i = 0, j = poly.length - 3; i < poly.length; j = i, i += 3) {
            if ((poly[i + 1] > y) != (poly[j + 1] > y)
                    && x < (poly[j] - poly[i]) * (y - poly[i + 1]) / (poly[j + 1] - poly[i + 1]) + poly[i]) in = !in;
        }
        return in;
    }
}
