package com.inkdesk.note.model;

import java.util.ArrayList;
import java.util.List;

/** Groups loose strokes into lines of writing, as handwriting recognition needs them. */
public final class InkLines {
    public static final class Line {
        public final List<Stroke> strokes = new ArrayList<>();
        public float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        /** Vertical centre band, so that a long descender does not glue two lines together. */
        private float sum, weight;

        private void add(Stroke s) {
            strokes.add(s);
            l = Math.min(l, s.l); t = Math.min(t, s.t); r = Math.max(r, s.r); b = Math.max(b, s.b);
            float h = Math.max(1, s.b - s.t);
            sum += (s.t + s.b) / 2 * h;
            weight += h;
        }
        private float mid() { return sum / weight; }
        /** Centre of the writing near x: people often write uphill or downhill, so only close strokes count. */
        private float midNear(float x0, float x1, float reach) {
            float a = 0, w = 0;
            for (Stroke s : strokes) {
                float gap = Math.max(0, Math.max(s.l - x1, x0 - s.r));
                if (gap > reach) continue;
                float h = Math.max(1, s.b - s.t);
                a += (s.t + s.b) / 2 * h;
                w += h;
            }
            return w == 0 ? mid() : a / w;
        }
        public float height() { return b - t; }
    }

    private InkLines() {}

    private static boolean straight(Stroke s) {
        double len = 0;
        for (int i = 3; i < s.p.length; i += 3) len += Math.hypot(s.p[i] - s.p[i - 3], s.p[i + 1] - s.p[i - 2]);
        int e = s.p.length - 3;
        return Math.hypot(s.p[e] - s.p[0], s.p[e + 1] - s.p[1]) > len * 0.93;
    }

    /** How often the pen changes between going up and going down by more than a few units. */
    private static int turns(Stroke s) {
        int n = 0, dir = 0;
        float ref = s.p[1];
        for (int i = 4; i < s.p.length; i += 3) {
            float d = s.p[i] - ref;
            if (Math.abs(d) < 8) continue;
            int now = d > 0 ? 1 : -1;
            if (now != dir) n++;
            dir = now;
            ref = s.p[i];
        }
        return n;
    }

    /** els in stacking order, which is writing order. Highlighter and drawings are left out. */
    public static List<Line> of(List<? extends Element> els) {
        List<Stroke> ink = new ArrayList<>();
        for (Element e : els) if (e instanceof Stroke && ((Stroke) e).tool != Stroke.MARKER) ink.add((Stroke) e);
        List<Line> lines = new ArrayList<>();
        if (ink.isEmpty()) return lines;
        List<Float> hs = new ArrayList<>();
        // Long flat strokes say nothing about the size of the writing.
        for (Stroke s : ink) {
            float w = s.r - s.l, h = s.b - s.t;
            if (h > 14 && !(w > h * 3 && w > 150)) hs.add(Math.max(h, Math.min(w * 0.6f, h * 1.5f)));
        }
        java.util.Collections.sort(hs);
        // Characters are taller than their typical stroke.
        float unit = hs.isEmpty() ? 60 : Math.max(24, hs.get(Math.min(hs.size() - 1, hs.size() * 7 / 10)) * 1.2f);

        List<Stroke> small = new ArrayList<>();
        for (Stroke s : ink) {
            float w = s.r - s.l, h = s.b - s.t;
            if (h > unit * 5 || w > unit * 12 && h > unit * 2) continue; // a drawing or frame, not writing
            if (w > unit * 1.8f && w > h * 3.5f && turns(s) < w / h * 1.1f) continue; // a wavy line, far too smooth for a word
            if (w > unit * 2.5f && h < w * 0.12f && straight(s)) continue; // underline, strike-through or table line
            if (Math.max(w, h) < unit * 0.3f) {
                small.add(s);
                continue;
            }
            Line best = null;
            float d = unit * 0.62f;
            for (Line x : lines) {
                float dy = Math.abs(x.midNear(s.l, s.r, unit * 1.3f) - (s.t + s.b) / 2);
                if (dy < d && s.l < x.r + unit * 3.5f && s.r > x.l - unit * 3.5f) {
                    d = dy;
                    best = x;
                }
            }
            if (best == null) lines.add(best = new Line());
            best.add(s);
        }
        // Dots and commas belong to whatever is next to them.
        for (Stroke s : small) {
            Line best = null;
            float d = unit * 1.3f, x = (s.l + s.r) / 2, y = (s.t + s.b) / 2;
            for (Line n : lines) {
                float dx = Math.max(0, Math.max(n.l - x, x - n.r)), dy = Math.max(0, Math.max(n.t - y, y - n.b));
                float k = (float) Math.hypot(dx, dy) + 0.05f * Math.abs(n.mid() - y);
                if (k < d) {
                    d = k;
                    best = n;
                }
            }
            if (best != null) best.add(s);
        }
        for (Line n : lines) n.strokes.sort(java.util.Comparator.comparingInt(ink::indexOf));
        lines.sort((a, b) -> Math.abs(a.mid() - b.mid()) < unit * 0.5f ? Float.compare(a.l, b.l) : Float.compare(a.mid(), b.mid()));
        return lines;
    }
}
