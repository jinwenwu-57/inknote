package com.inkdesk.note.ink;

import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Log;
import android.util.LruCache;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.ImageEl;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.model.Stroke;
import com.inkdesk.note.model.SoundEl;
import com.inkdesk.note.model.TextEl;

import java.io.File;
import java.util.List;
import java.util.Random;

/** Draws page content onto any canvas: screen, thumbnail or PDF. Thread-safe. */
public final class InkPaint {
    private static final LruCache<String, Bitmap> IMAGES = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static Bitmap grain;

    private InkPaint() {}

    /** Gives back everything that can be rebuilt. */
    public static void trim() {
        IMAGES.evictAll();
        synchronized (InkPaint.class) {
            if (pdf != null) pdf.close();
            pdf = null;
            pdfPath = null;
        }
    }

    // ---- strokes ----

    static Paint paintFor(int tool, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        if (tool == Stroke.MARKER) {
            // Per-channel minimum: overlaps do not get darker and black ink or print stays black.
            p.setBlendMode(BlendMode.DARKEN);
        } else if (tool == Stroke.PENCIL && PDF.get() != null) {
            // A texture with transparency becomes a picture of the whole page for every single stroke. An opaque one is
            // shared by all of them, and multiplying makes its white disappear.
            p.setShader(new BitmapShader(PDF.get().computeIfAbsent(color, InkPaint::opaqueGrain), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            p.setBlendMode(BlendMode.MULTIPLY);
            p.setAlpha(255);
        } else if (tool == Stroke.PENCIL) {
            p.setShader(new BitmapShader(grain(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            p.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
            p.setAlpha(255); // the filter already carries the opacity
        }
        return p;
    }

    /** Brightness 0..1 of a colour as it looks on white paper. */
    static float brightness(int color) {
        float a = Color.alpha(color) / 255f;
        return 1 - a + a * (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f;
    }

    /** The fast panel mode only knows black and white: anything lighter than this stays invisible in it. */
    static boolean pale(int color) { return brightness(color) > 0.42f; }

    /** Whether growing ink is shown by a fast mode that knows only black and white. */
    static volatile boolean direct = true;

    private static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};
    private static final Bitmap[] DOTS = new Bitmap[17];

    /**
     * Paint for ink that is still being written. Always opaque or a fixed dot pattern, so the overlapping pieces of
     * a growing stroke never add up; pale and translucent ink appears as black dots until the pen lifts.
     */
    static synchronized Paint wetPaint(int tool, int color, Matrix physToPage) {
        if (!direct || !pale(color)) {
            float a = Color.alpha(color) / 255f;
            int solid = Color.rgb(Math.round(255 - a * (255 - Color.red(color))), Math.round(255 - a * (255 - Color.green(color))),
                    Math.round(255 - a * (255 - Color.blue(color))));
            return paintFor(tool, solid);
        }
        int k = Math.max(3, Math.min(9, Math.round((1 - brightness(color)) * 16)));
        if (DOTS[k] == null) {
            int[] px = new int[64];
            // 2x2 pixel dots: single pixels hardly show under the colour filter.
            for (int i = 0; i < 64; i++) px[i] = BAYER[i / 16 * 4 + i % 8 / 2] < k ? Color.BLACK : 0;
            DOTS[k] = Bitmap.createBitmap(px, 8, 8, Bitmap.Config.ARGB_8888);
        }
        Paint p = new Paint();
        BitmapShader s = new BitmapShader(DOTS[k], Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        s.setLocalMatrix(physToPage);
        p.setShader(s);
        return p;
    }

    /** Set while this thread writes a PDF: the pencil textures of that file, by colour. */
    public static final ThreadLocal<java.util.Map<Integer, Bitmap>> PDF = new ThreadLocal<>();

    private static Bitmap opaqueGrain(int color) {
        Bitmap b = Bitmap.createBitmap(grain().getWidth(), grain().getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Paint p = new Paint();
        p.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(grain(), 0, 0, p);
        b.setHasAlpha(false);
        return b;
    }

    private static synchronized Bitmap grain() {
        if (grain == null) {
            int n = 192;
            int[] px = new int[n * n];
            Random r = new Random(7);
            for (int i = 0; i < px.length; i++) {
                float v = r.nextFloat();
                px[i] = Color.argb(v < 0.22f ? 0 : v < 0.45f ? 110 : 225, 0, 0, 0);
            }
            grain = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
        }
        return grain;
    }

    public static void draw(Canvas c, Stroke s) {
        Paint p = paintFor(s.tool, s.color);
        if (s.tool == Stroke.DASH) {
            float w = s.p[2];
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(w);
            p.setPathEffect(new DashPathEffect(new float[]{w * 3.2f, w * 2.4f}, 0));
            Path line = new Path();
            line.moveTo(s.p[0], s.p[1]);
            for (int i = 3; i < s.p.length; i += 3) line.lineTo(s.p[i], s.p[i + 1]);
            c.drawPath(line, p);
            return;
        }
        Path path = (Path) s.path;
        if (path == null) s.path = path = outline(s.p, 0, s.p.length);
        c.drawPath(path, p);
    }

    /**
     * Variable-width outline of points [from, to) as one winding-filled path, so there are no seams inside a stroke.
     * Circles cover the ends and every bend that is tight compared to the pen width.
     */
    static Path outline(float[] p, int from, int to) {
        Path path = new Path();
        int n = (to - from) / 3;
        path.addCircle(p[from], p[from + 1], p[from + 2] / 2, Path.Direction.CCW);
        if (n < 2) return path;
        float[] left = new float[n * 4], right = new float[n * 4];
        int k = 0;
        float pnx = 0, pny = 0;
        for (int i = 0; i < n; i++) {
            int a = from + i * 3;
            float x = p[a], y = p[a + 1], h = p[a + 2] / 2;
            float nx = pnx, ny = pny, seg = Float.MAX_VALUE;
            if (i < n - 1) {
                float dx = p[a + 3] - x, dy = p[a + 4] - y;
                float d = (float) Math.hypot(dx, dy);
                if (d > 1e-3f) {
                    nx = -dy / d;
                    ny = dx / d;
                    seg = d;
                }
            }
            if (i == 0) {
                pnx = nx;
                pny = ny;
            }
            float cos = pnx * nx + pny * ny, sin = Math.abs(pnx * ny - pny * nx);
            if (cos < 0.9f || h * sin > seg * 0.4f) path.addCircle(x, y, h, Path.Direction.CCW);
            if (cos < 0.9f) {
                left[k] = x + pnx * h; left[k + 1] = y + pny * h;
                right[k] = x - pnx * h; right[k + 1] = y - pny * h;
                k += 2;
            } else {
                float mx = pnx + nx, my = pny + ny, m = (float) Math.hypot(mx, my);
                if (m > 1e-3f) {
                    left[k] = x + mx / m * h; left[k + 1] = y + my / m * h;
                    right[k] = x - mx / m * h; right[k + 1] = y - my / m * h;
                    k += 2;
                    pnx = nx;
                    pny = ny;
                    continue;
                }
            }
            left[k] = x + nx * h; left[k + 1] = y + ny * h;
            right[k] = x - nx * h; right[k + 1] = y - ny * h;
            k += 2;
            pnx = nx;
            pny = ny;
        }
        path.moveTo(left[0], left[1]);
        for (int i = 2; i < k; i += 2) path.lineTo(left[i], left[i + 1]);
        for (int i = k - 2; i >= 0; i -= 2) path.lineTo(right[i], right[i + 1]);
        path.close();
        path.addCircle(p[to - 3], p[to - 2], p[to - 1] / 2, Path.Direction.CCW);
        return path;
    }

    // ---- other elements ----

    static Matrix matrix(float[] m) {
        Matrix r = new Matrix();
        r.setValues(new float[]{m[0], m[2], m[4], m[1], m[3], m[5], 0, 0, 1});
        return r;
    }

    public static Bitmap image(File f) {
        Bitmap b = IMAGES.get(f.getPath());
        if (b == null) {
            b = BitmapFactory.decodeFile(f.getPath());
            if (b != null) IMAGES.put(f.getPath(), b);
        }
        return b;
    }

    /** Fonts the user has added. */
    public static volatile File fontDir;
    private static final java.util.Map<String, Typeface> FONTS = new java.util.concurrent.ConcurrentHashMap<>();

    /** See TextEl.font. A font file that is missing here becomes the system font. */
    public static Typeface typeface(String font) {
        Typeface f = FONTS.get(font);
        if (f != null) return f;
        if (font.endsWith("*")) f = Typeface.create(typeface(font.substring(0, font.length() - 1)), Typeface.BOLD);
        else if (font.equals("serif")) f = Typeface.SERIF;
        else if (font.equals("mono")) f = Typeface.MONOSPACE;
        else if (font.startsWith("file:") && fontDir != null) f = fontFile(new File(fontDir, new File(font.substring(5)).getName()));
        if (f == null) return Typeface.DEFAULT;
        FONTS.put(font, f);
        return f;
    }

    /** null = not a font. */
    public static Typeface fontFile(File f) {
        try {
            return f.isFile() ? new Typeface.Builder(f).build() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static StaticLayout layout(String text, int color, float size, int width) { return layout(text, color, size, width, ""); }

    public static StaticLayout layout(String text, int color, float size, int width, String font) {
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(color);
        tp.setTextSize(size);
        tp.setTypeface(typeface(font));
        return StaticLayout.Builder.obtain(text, 0, text.length(), tp, Math.max(1, width))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0, 1.15f).build();
    }

    public static void draw(Canvas c, Element e, Library lib, Note note) {
        if (e instanceof Stroke) {
            draw(c, (Stroke) e);
            return;
        }
        c.save();
        if (e instanceof ImageEl) {
            ImageEl im = (ImageEl) e;
            c.concat(matrix(im.m));
            RectF dst = new RectF(0, 0, im.cr - im.cl, im.cb - im.ct);
            Bitmap b = image(lib.asset(note, im.asset));
            if (b != null) {
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                p.setAlpha(im.alpha);
                c.drawBitmap(b, new Rect(im.cl, im.ct, im.cr, im.cb), dst, p);
            } else {
                Paint p = new Paint();
                p.setStyle(Paint.Style.STROKE);
                c.drawRect(dst, p);
            }
        } else if (e instanceof TextEl) {
            TextEl t = (TextEl) e;
            c.concat(matrix(t.m));
            layout(t.text, t.color, t.size, (int) Math.ceil(t.w), t.font).draw(c);
        } else if (e instanceof SoundEl) {
            c.concat(matrix(((SoundEl) e).m));
            card(c, (SoundEl) e, note.recording(((SoundEl) e).rec));
        }
        c.restore();
    }

    private static void card(Canvas c, SoundEl s, com.inkdesk.note.rec.Recording r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF box = new RectF(2, 2, SoundEl.W - 2, SoundEl.H - 2);
        p.setColor(Color.WHITE);
        c.drawRoundRect(box, 18, 18, p);
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        c.drawRoundRect(box, 18, 18, p);
        c.drawCircle(60, SoundEl.H / 2, 34, p);
        p.setStyle(Paint.Style.FILL);
        Path play = new Path();
        play.moveTo(50, SoundEl.H / 2 - 18);
        play.lineTo(80, SoundEl.H / 2);
        play.lineTo(50, SoundEl.H / 2 + 18);
        play.close();
        c.drawPath(play, p);
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(36);
        c.drawText(android.text.TextUtils.ellipsize(r == null ? s.name : r.name, tp, SoundEl.W - 140, android.text.TextUtils.TruncateAt.END).toString(), 116, 50, tp);
        tp.setTextSize(28);
        c.drawText(r == null ? T.s("录音已删除") : T.s("{0}　点一下播放", com.inkdesk.note.rec.Recording.clock(r.ms)), 116, 92, tp);
    }

    public static void draw(Canvas c, List<Element> els, Library lib, Note note, RectF clip) {
        for (Element e : els) {
            if (e.layer < note.layers.size() && !note.layers.get(e.layer).visible) continue;
            if (clip == null || e.intersects(clip.left, clip.top, clip.right, clip.bottom)) draw(c, e, lib, note);
        }
    }

    // ---- paper ----

    private static PdfRenderer pdf;
    private static String pdfPath;

    private static PdfRenderer open(File f) throws java.io.IOException {
        if (!f.getPath().equals(pdfPath)) {
            if (pdf != null) pdf.close();
            pdf = null;
            pdfPath = null;
            pdf = new PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY));
            pdfPath = f.getPath();
        }
        return pdf;
    }

    /** Renders the PDF page into target; toTarget maps page units to target pixels. */
    private static synchronized void pdfPage(File f, Note.Page page, Bitmap target, Matrix toTarget, boolean print, int strips) {
        try (PdfRenderer.Page p = open(f).openPage(page.pdfPage)) {
            Matrix m = new Matrix();
            m.setScale(page.w / (float) p.getWidth(), page.h / (float) p.getHeight());
            m.postConcat(toTarget);
            int mode = print ? PdfRenderer.Page.RENDER_MODE_FOR_PRINT : PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY;
            if (target.getConfig() == Bitmap.Config.ARGB_8888) {
                p.render(target, null, m, mode);
                return;
            }
            // The renderer only knows 32-bit bitmaps; ours for the screen has 16.
            // In strips it takes longer but less memory, which suits pages drawn in the background.
            int h = (target.getHeight() + strips - 1) / strips;
            Bitmap part = Bitmap.createBitmap(target.getWidth(), h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(target);
            Paint dither = new Paint(Paint.DITHER_FLAG);
            for (int y = 0; y < target.getHeight(); y += h) {
                part.eraseColor(Color.WHITE); // text is blended wrongly on a transparent ground
                Matrix at = new Matrix(m);
                at.postTranslate(0, -y);
                p.render(part, null, at, mode);
                c.drawBitmap(part, 0, y, dither);
            }
            part.recycle();
        } catch (Exception e) {
            Log.e("Mohen", "PDF page", e);
        }
    }

    /** White sheet plus template, picture or PDF page. c must already map page units to target pixels via toTarget. */
    public static void paper(Bitmap target, Matrix toTarget, Library lib, Note note, Note.Page page) { paper(target, toTarget, lib, note, page, 1); }

    static void paper(Bitmap target, Matrix toTarget, Library lib, Note note, Note.Page page, int strips) {
        Canvas c = new Canvas(target);
        c.drawColor(Color.WHITE);
        if (page.isPdf()) {
            pdfPage(lib.asset(note, page.asset), page, target, toTarget, false, strips);
            // PDF pages may be transparent outside their own content; the sheet itself is white already.
        }
        c.concat(toTarget);
        vectorPaper(c, lib, note, page);
    }

    /** The parts of the paper that are not a PDF page. */
    public static void vectorPaper(Canvas c, Library lib, Note note, Note.Page page) {
        if (page.asset != null && !page.isPdf()) {
            Bitmap b = image(lib.asset(note, page.asset));
            if (b != null) c.drawBitmap(b, null, new RectF(0, 0, page.w, page.h), new Paint(Paint.FILTER_BITMAP_FLAG));
        }
        Templates.draw(c, page.template, page.w, page.h);
    }

    /** PDF page as a bitmap for export, at the given scale of page units. */
    public static Bitmap pdfBitmap(Library lib, Note note, Note.Page page, float scale) {
        Bitmap b = Bitmap.createBitmap(Math.round(page.w * scale), Math.round(page.h * scale), Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.WHITE);
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        pdfPage(lib.asset(note, page.asset), page, b, m, true, 1);
        return b;
    }

    public static Bitmap thumbnail(Library lib, Note note, Note.Page page, List<Element> els, int width) {
        float s = width / (float) page.w;
        Bitmap b = Bitmap.createBitmap(width, Math.max(1, Math.round(page.h * s)), Bitmap.Config.ARGB_8888);
        Matrix m = new Matrix();
        m.setScale(s, s);
        paper(b, m, lib, note, page);
        Canvas c = new Canvas(b);
        c.concat(m);
        draw(c, els, lib, note, null);
        return b;
    }
}
