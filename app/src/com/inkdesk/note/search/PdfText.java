package com.inkdesk.note.search;

import android.graphics.Rect;
import android.graphics.RectF;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Stroke;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.legere.pdfiumandroid.PdfDocument;
import io.legere.pdfiumandroid.PdfPage;
import io.legere.pdfiumandroid.PdfTextPage;
import io.legere.pdfiumandroid.PdfiumCore;
import io.legere.pdfiumandroid.api.Bookmark;

/** The text layer of PDF files (PDFium). One document is kept open; all calls are serialised. */
public final class PdfText {
    private static PdfiumCore core;
    private static PdfDocument doc;
    private static String path;

    private PdfText() {}

    public static synchronized void close() {
        if (doc != null) doc.close();
        doc = null;
        path = null;
    }

    private static PdfDocument open(File f) throws IOException {
        if (core == null) core = new PdfiumCore();
        if (!f.getPath().equals(path)) {
            close();
            doc = core.newDocument(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY));
            path = f.getPath();
        }
        return doc;
    }

    private interface Use<R> { R with(PdfPage p, PdfTextPage t, int chars) throws IOException; }

    private static synchronized <R> R on(File f, int page, Use<R> u) throws IOException {
        try (PdfPage p = open(f).openPage(page)) {
            if (p == null) throw new IOException(T.s("PDF 第 {0} 页打不开", (page + 1)));
            try (PdfTextPage t = p.openTextPage()) {
                return u.with(p, t, Math.max(0, t.textPageCountChars()));
            }
        } catch (RuntimeException e) {
            throw new IOException(T.s("读取 PDF 文字失败"), e);
        }
    }

    private static String all(PdfTextPage t, int n) {
        String s = n == 0 ? "" : t.textPageGetText(0, n);
        return s == null ? "" : s;
    }

    public static String page(File f, int page) throws IOException { return on(f, page, (p, t, n) -> all(t, n)); }

    /** Boxes of all matches, in page units of a w x h page. */
    public static List<RectF> find(File f, int page, int w, int h, List<String> words) throws IOException {
        return on(f, page, (p, t, n) -> {
            List<RectF> r = new ArrayList<>();
            for (int[] m : SearchText.matches(all(t, n), words)) {
                RectF line = null;
                for (int i = m[0]; i < Math.min(m[1], n); i++) {
                    RectF c = box(p, t, i, w, h);
                    if (c == null) continue;
                    if (line == null || c.top > line.bottom || c.left < line.left - 5) r.add(line = c);
                    else line.union(c);
                }
            }
            return r;
        });
    }

    private static RectF box(PdfPage p, PdfTextPage t, int i, int w, int h) {
        RectF c = t.textPageGetCharBox(i);
        if (c == null || c.width() == 0 && c.height() == 0) return null;
        Rect d = p.mapRectToDevice(0, 0, w, h, 0, c);
        d.sort();
        return d.isEmpty() ? null : new RectF(d);
    }

    private interface Hit { boolean at(float x, float y, RectF box); }

    private static String collect(File f, int page, int w, int h, boolean wholeWords, Hit hit) throws IOException {
        return on(f, page, (p, t, n) -> {
            String s = all(t, n);
            n = Math.min(n, s.length());
            boolean[] in = new boolean[n];
            for (int i = 0; i < n; i++) {
                if (s.charAt(i) <= ' ') continue;
                RectF c = box(p, t, i, w, h);
                in[i] = c != null && hit.at(c.centerX(), c.centerY(), c);
            }
            if (wholeWords) {
                for (int i = 1; i < n; i++) in[i] |= in[i - 1] && latin(s.charAt(i)) && latin(s.charAt(i - 1));
                for (int i = n - 2; i >= 0; i--) in[i] |= in[i + 1] && latin(s.charAt(i)) && latin(s.charAt(i + 1));
            }
            StringBuilder b = new StringBuilder();
            for (int i = 0, last = -1; i < n; i++) {
                if (!in[i]) continue;
                // Keep the spaces, line breaks and hyphens between two taken characters.
                if (last >= 0 && i > last + 1) {
                    String gap = s.substring(last + 1, i);
                    b.append(gap.trim().isEmpty() || gap.length() < 4 && gap.charAt(0) <= 2 ? gap : "\n");
                }
                b.append(s.charAt(i));
                last = i;
            }
            return SearchText.flow(b.toString()).trim();
        });
    }

    private static boolean latin(char c) { return c < 0x2E80 && Character.isLetterOrDigit(c); }

    /** Text covered by a highlighter stroke; words that are only partly covered are completed. */
    public static String under(File f, int page, int w, int h, Stroke s) throws IOException {
        return collect(f, page, w, h, true, (x, y, c) -> {
            float reach = s.p[2] / 2 + 2;
            // Only the core of the pen counts vertically, so neighbouring lines are not caught by a wide tip.
            return s.touches(x, y, x, y, 0) && near(s.p, x, y) < Math.max(reach * 0.75f, Math.min(reach, c.height() * 0.45f));
        });
    }

    private static float near(float[] p, float x, float y) {
        float best = Float.MAX_VALUE;
        for (int i = 0; i < p.length; i += 3) {
            float ax = p[i], ay = p[i + 1], bx = i + 3 < p.length ? p[i + 3] : ax, by = i + 3 < p.length ? p[i + 4] : ay;
            float dx = bx - ax, dy = by - ay, d2 = dx * dx + dy * dy;
            float k = d2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / d2));
            best = Math.min(best, (float) Math.hypot(x - ax - k * dx, y - ay - k * dy));
        }
        return best;
    }

    /** Text inside a lasso; poly holds x, y, _ triples. */
    public static String inside(File f, int page, int w, int h, float[] poly) throws IOException {
        return collect(f, page, w, h, false, (x, y, c) -> {
            boolean in = false;
            for (int i = 0, j = poly.length - 3; i < poly.length; j = i, i += 3) {
                if (poly[i + 1] > y != poly[j + 1] > y && x < (poly[j] - poly[i]) * (y - poly[i + 1]) / (poly[j + 1] - poly[i + 1]) + poly[i]) in = !in;
            }
            return in;
        });
    }

    /** Table of contents as {depth, title, page}. */
    public static synchronized List<Object[]> outline(File f) {
        List<Object[]> r = new ArrayList<>();
        try {
            walk(open(f).getTableOfContents(), 0, r);
        } catch (IOException | RuntimeException e) {
            Log.w("Mohen", "outline: " + e);
        }
        return r;
    }

    private static void walk(List<Bookmark> bs, int depth, List<Object[]> r) {
        for (Bookmark b : bs) {
            r.add(new Object[]{depth, String.valueOf(b.getTitle()).trim(), (int) b.getPageIdx()});
            if (depth < 5) walk(b.getChildren(), depth + 1, r);
        }
    }
}
