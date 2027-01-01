package com.inkdesk.note.ink;

import com.inkdesk.note.model.Stroke;

/**
 * Turns raw pen samples (~360 Hz) into a smooth centre line with a width at every point.
 * Works incrementally: points already emitted never move, so the wet ink needs no repainting while writing.
 * The exit taper (the "tip" of the stroke) can only be known at pen-up and is applied in finish().
 */
public final class StrokeBuilder {
    /** Pen feel: pressure exponent. Below 1 reaches full width with a light hand. */
    public static float pressureGamma = 0.75f;
    static final float P_MIN = 120, P_MAX = 2700;

    /** Width factors relative to the nominal width, speed thinning, taper lengths in nominal widths. */
    private static final class Feel {
        final float min, max, speed, in, out, inFloor;
        Feel(float min, float max, float speed, float in, float out, float inFloor) {
            this.min = min; this.max = max; this.speed = speed; this.in = in; this.out = out; this.inFloor = inFloor;
        }
    }

    private static final Feel[] FEEL = {
            new Feel(0.80f, 1.10f, 0.00f, 0, 0, 1),          // ball
            new Feel(0.42f, 1.35f, 0.10f, 1.2f, 4.5f, .45f), // fountain
            new Feel(0.16f, 1.95f, 0.20f, 1.6f, 9.0f, .30f), // brush
            new Feel(0.65f, 1.15f, 0.00f, 0, 0, 1),          // pencil
            new Feel(1, 1, 0, 0, 0, 1),                      // dash
            new Feel(1, 1, 0, 0, 0, 1),                      // marker
    };

    public final int tool, color;
    private final float width, unit;
    private final Feel feel;
    /** Emitted x,y,w triples. */
    public final Stroke.Pts out = new Stroke.Pts();

    private float fx, fy, px, py, mx, my, mw, pw;
    private float pressure, speed, travelled, peak;
    private float lastT;
    private int samples;

    /** unit = page units per screen pixel, so smoothing feels the same at any zoom. */
    public StrokeBuilder(int tool, int color, float width, float unit) {
        this.tool = tool;
        this.color = color;
        this.width = width;
        this.unit = unit;
        this.feel = FEEL[tool];
    }

    public void add(float x, float y, float rawPressure, float timeMs) {
        float pn = (float) Math.pow(clamp((rawPressure - P_MIN) / (P_MAX - P_MIN), 0, 1), pressureGamma);
        if (samples++ == 0) {
            fx = px = mx = x;
            fy = py = my = y;
            pressure = pn * 0.6f;
            lastT = timeMs;
            pw = mw = targetWidth();
            emit(x, y, mw);
            return;
        }
        float dist = (float) Math.hypot(x - fx, y - fy) / unit;
        // Heavy smoothing when nearly still (hides 1 px digitizer jitter), almost none when moving fast.
        float a = clamp(0.38f + dist / 14f, 0.38f, 0.9f);
        float nx = fx + (x - fx) * a, ny = fy + (y - fy) * a;
        pressure += (pn - pressure) * 0.35f;
        peak = Math.max(peak, pressure);
        float dt = Math.max(0.5f, timeMs - lastT);
        lastT = timeMs;
        speed += (Math.min(dist / dt, 12f) - speed) * 0.2f;
        fx = nx;
        fy = ny;
        if (Math.hypot(nx - px, ny - py) < 0.7f * unit) return;

        float w = targetWidth();
        // Curve from the previous midpoint to the new one, with the previous sample as control point.
        float qx = (px + nx) / 2, qy = (py + ny) / 2, qw = (pw + w) / 2;
        curveTo(px, py, qx, qy, qw);
        px = nx;
        py = ny;
        pw = w;
    }

    private void curveTo(float cx, float cy, float ex, float ey, float ew) {
        float len = (float) (Math.hypot(cx - mx, cy - my) + Math.hypot(ex - cx, ey - cy));
        int n = Math.max(1, Math.min(40, (int) Math.ceil(len / (2.2f * unit))));
        float sx = mx, sy = my, sw = mw;
        for (int i = 1; i <= n; i++) {
            float u = i / (float) n, v = 1 - u;
            float x = v * v * sx + 2 * v * u * cx + u * u * ex, y = v * v * sy + 2 * v * u * cy + u * u * ey;
            travelled += Math.hypot(x - mx, y - my);
            mx = x;
            my = y;
            emit(x, y, entry(sw + (ew - sw) * u));
        }
        mw = ew;
    }

    private void emit(float x, float y, float w) { out.add(x, y, Math.max(0.9f, w)); }

    private float entry(float w) {
        float len = feel.in * width;
        if (len == 0 || travelled >= len) return w;
        float u = travelled / len;
        return w * (feel.inFloor + (1 - feel.inFloor) * u * (2 - u));
    }

    private float targetWidth() {
        float f = feel.min + (feel.max - feel.min) * pressure;
        return width * f / (1 + feel.speed * speed);
    }

    public float length() { return travelled; }

    public Stroke finish() {
        if (Math.hypot(fx - mx, fy - my) > 0.3f * unit) curveTo((mx + fx) / 2, (my + fy) / 2, fx, fy, pw);
        if (travelled < width * 0.6f) {
            // A tap: one round dot, sized by how hard it was pressed.
            float w = width * Math.max(0.7f, feel.min + (feel.max - feel.min) * Math.max(peak, pressure));
            return new Stroke(tool, color, new float[]{out.a[0], out.a[1], w, fx, fy, w * 0.85f});
        }
        if (feel.out > 0) exitTaper();
        return new Stroke(tool, color, simplify(out.toArray(), 0.22f * unit, 0.18f * unit));
    }

    /** A quick flick leaves a long sharp tip; a stroke that stops before lifting keeps a full, rounded end. */
    private void exitTaper() {
        float flick = clamp((speed - 0.15f) / 1.4f, 0, 1);
        float len = Math.min(travelled * 0.45f, feel.out * width * (0.12f + 0.88f * flick));
        float tip = 0.55f - 0.47f * flick;
        float d = 0;
        for (int i = out.n - 3; i >= 0 && d < len; i -= 3) {
            float u = d / len;
            out.a[i + 2] = Math.max(0.6f, out.a[i + 2] * (tip + (1 - tip) * (float) Math.pow(u, 0.8)));
            if (i >= 3) d += Math.hypot(out.a[i] - out.a[i - 3], out.a[i + 1] - out.a[i - 2]);
        }
    }

    /** Ramer-Douglas-Peucker on position and width together. */
    public static float[] simplify(float[] p, float tol, float wTol) {
        int n = p.length / 3;
        if (n < 3) return p;
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        int[] stack = new int[2 * n + 2];
        int sp = 0;
        stack[sp++] = 0;
        stack[sp++] = n - 1;
        while (sp > 0) {
            int e = stack[--sp], s = stack[--sp];
            float worst = 1;
            int at = -1;
            float ax = p[s * 3], ay = p[s * 3 + 1], bx = p[e * 3], by = p[e * 3 + 1];
            float dx = bx - ax, dy = by - ay, d2 = dx * dx + dy * dy;
            for (int i = s + 1; i < e; i++) {
                float x = p[i * 3], y = p[i * 3 + 1];
                float u = d2 == 0 ? 0 : clamp(((x - ax) * dx + (y - ay) * dy) / d2, 0, 1);
                float dev = (float) Math.hypot(x - ax - u * dx, y - ay - u * dy) / tol;
                float wd = Math.abs(p[i * 3 + 2] - (p[s * 3 + 2] + (p[e * 3 + 2] - p[s * 3 + 2]) * u)) / wTol;
                float m = Math.max(dev, wd);
                if (m > worst) {
                    worst = m;
                    at = i;
                }
            }
            if (at > 0) {
                keep[at] = true;
                stack[sp++] = s; stack[sp++] = at;
                stack[sp++] = at; stack[sp++] = e;
            }
        }
        Stroke.Pts r = new Stroke.Pts();
        for (int i = 0; i < n; i++) if (keep[i]) r.add(p[i * 3], p[i * 3 + 1], p[i * 3 + 2]);
        return r.toArray();
    }

    static float clamp(float v, float lo, float hi) { return v < lo ? lo : Math.min(v, hi); }
}
