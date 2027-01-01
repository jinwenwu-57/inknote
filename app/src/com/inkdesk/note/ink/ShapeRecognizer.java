package com.inkdesk.note.ink;

import com.inkdesk.note.model.Stroke;

/** "Draw and hold": turns a rough line, polygon or ellipse into a clean one. Returns null when unsure. */
public final class ShapeRecognizer {
    private ShapeRecognizer() {}

    public static Stroke recognize(int tool, int color, float width, float[] p) {
        int n = p.length / 3;
        if (n < 2) return null;
        float len = 0, x0 = p[0], x1 = p[0], y0 = p[1], y1 = p[1];
        for (int i = 3; i < p.length; i += 3) {
            len += Math.hypot(p[i] - p[i - 3], p[i + 1] - p[i - 2]);
            x0 = Math.min(x0, p[i]); x1 = Math.max(x1, p[i]);
            y0 = Math.min(y0, p[i + 1]); y1 = Math.max(y1, p[i + 1]);
        }
        if (len < 40) return null;
        float sx = p[0], sy = p[1], ex = p[p.length - 3], ey = p[p.length - 2];
        float chord = (float) Math.hypot(ex - sx, ey - sy);

        float dev = 0;
        for (int i = 0; i < p.length; i += 3) dev = Math.max(dev, Stroke.distSeg(p[i], p[i + 1], sx, sy, ex, ey));
        if (chord > 0.88f * len && dev < 0.07f * chord) {
            double ang = Math.toDegrees(Math.atan2(ey - sy, ex - sx));
            double near = Math.round(ang / 90) * 90;
            if (Math.abs(ang - near) < 5) {
                if (near % 180 == 0) ey = sy = (sy + ey) / 2;
                else ex = sx = (sx + ex) / 2;
            }
            return poly(tool, color, width, new float[]{sx, sy, ex, ey}, false);
        }

        float diag = (float) Math.hypot(x1 - x0, y1 - y0);
        boolean closed = chord < 0.22f * diag;
        float[] c = corners(p, 0.07f * diag, closed);
        int k = c.length / 2;
        if (!closed) return k >= 3 && k <= 6 && straightness(p, c, false) < 0.035f * diag ? poly(tool, color, width, c, false) : null;

        float polyErr = k >= 3 && k <= 6 ? straightness(p, c, true) : Float.MAX_VALUE;
        float cx = (x0 + x1) / 2, cy = (y0 + y1) / 2, rx = (x1 - x0) / 2, ry = (y1 - y0) / 2;
        float ellErr = 0;
        if (rx > 5 && ry > 5) {
            for (int i = 0; i < p.length; i += 3) {
                double q = Math.hypot((p[i] - cx) / rx, (p[i + 1] - cy) / ry);
                ellErr += Math.abs(q - 1) * Math.min(rx, ry);
            }
            ellErr /= n;
        } else {
            ellErr = Float.MAX_VALUE;
        }
        if (k == 4 && polyErr < ellErr) {
            float[] rect = asRect(c, x0, y0, x1, y1);
            return poly(tool, color, width, rect != null ? rect : c, true);
        }
        if ((k == 3 || k == 5 || k == 6) && polyErr < ellErr * 0.8f) return poly(tool, color, width, c, true);
        if (ellErr < 0.16f * Math.min(rx, ry)) {
            if (Math.abs(rx - ry) < 0.12f * Math.max(rx, ry)) rx = ry = (rx + ry) / 2;
            Stroke.Pts o = new Stroke.Pts();
            int seg = Math.max(36, (int) ((rx + ry) / 5));
            for (int i = 0; i <= seg; i++) {
                double a = 2 * Math.PI * i / seg;
                o.add(cx + rx * (float) Math.cos(a), cy + ry * (float) Math.sin(a), width);
            }
            return new Stroke(tool, color, o.toArray());
        }
        return null;
    }

    private static Stroke poly(int tool, int color, float w, float[] c, boolean close) {
        Stroke.Pts o = new Stroke.Pts();
        for (int i = 0; i < c.length; i += 2) o.add(c[i], c[i + 1], w);
        if (close) o.add(c[0], c[1], w);
        return new Stroke(tool, color, o.toArray());
    }

    private static float[] corners(float[] p, float tol, boolean closed) {
        float[] src = p;
        if (closed) {
            // Start RDP at the point farthest from the centroid: always a true corner, never mid-edge.
            float cx = 0, cy = 0;
            int n = p.length / 3, far = 0;
            for (int i = 0; i < p.length; i += 3) { cx += p[i] / n; cy += p[i + 1] / n; }
            for (int i = 0; i < n; i++)
                if (Math.hypot(p[i * 3] - cx, p[i * 3 + 1] - cy) > Math.hypot(p[far * 3] - cx, p[far * 3 + 1] - cy)) far = i;
            src = new float[p.length + 3];
            for (int i = 0; i <= n; i++) {
                int j = ((far + i) % n) * 3;
                src[i * 3] = p[j];
                src[i * 3 + 1] = p[j + 1];
            }
        }
        float[] flat = src.clone();
        for (int i = 2; i < flat.length; i += 3) flat[i] = 0;
        float[] s = StrokeBuilder.simplify(flat, tol, 1);
        int m = s.length / 3 - (closed ? 1 : 0);
        float[] c = new float[m * 2];
        for (int i = 0; i < m; i++) {
            c[i * 2] = s[i * 3];
            c[i * 2 + 1] = s[i * 3 + 1];
        }
        return c;
    }

    /** Mean distance of the drawn points to the candidate polygon. */
    private static float straightness(float[] p, float[] c, boolean closed) {
        int k = c.length / 2;
        float sum = 0;
        for (int i = 0; i < p.length; i += 3) {
            float best = Float.MAX_VALUE;
            for (int j = 0; j < (closed ? k : k - 1); j++) {
                int q = (j + 1) % k;
                best = Math.min(best, Stroke.distSeg(p[i], p[i + 1], c[j * 2], c[j * 2 + 1], c[q * 2], c[q * 2 + 1]));
            }
            sum += best;
        }
        return sum / (p.length / 3);
    }

    private static float[] asRect(float[] c, float x0, float y0, float x1, float y1) {
        for (int i = 0; i < 4; i++) {
            int a = ((i + 3) % 4) * 2, b = i * 2, d = ((i + 1) % 4) * 2;
            double u = Math.atan2(c[a + 1] - c[b + 1], c[a] - c[b]), v = Math.atan2(c[d + 1] - c[b + 1], c[d] - c[b]);
            double ang = Math.abs(Math.toDegrees(u - v)) % 360;
            if (ang > 180) ang = 360 - ang;
            if (Math.abs(ang - 90) > 18) return null;
        }
        double tilt = Math.toDegrees(Math.atan2(c[3] - c[1], c[2] - c[0]));
        if (Math.abs(tilt - Math.round(tilt / 90) * 90) > 10) return null;
        return new float[]{x0, y0, x1, y0, x1, y1, x0, y1};
    }
}
