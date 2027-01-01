package com.inkdesk.note.ink;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import com.inkdesk.note.InkTrace;
import com.inkdesk.note.Trail;
import com.inkdesk.note.model.Edit;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.model.PageSession;
import com.inkdesk.note.model.SoundEl;
import com.inkdesk.note.model.TextEl;
import com.inkdesk.note.model.Stroke;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * The page on screen. The panel below it (see Panel) is only a pipe for pen input and refreshes: this class draws all
 * pixels itself, so what is on the screen always comes from the vector model and erased ink cannot survive anywhere.
 *
 * Bitmaps in screen orientation: paper (background only), base (paper + committed ink) and the panel's canvases
 * (base + whatever is temporary: wet ink, lasso, selection frame). Temporary marks are removed by copying from base;
 * erased areas are rebuilt from paper + elements.
 *
 * Threads: pen samples may arrive on a thread of the panel, which holds `lock` meanwhile. Every other access to the
 * model or the bitmaps must take the same lock.
 */
public final class InkView extends FrameLayout implements Panel.Owner {
    private static final String TAG = "Mohen";
    private static final int FAST = Panel.FAST, FAST_ERASE = Panel.FAST_ERASE, CLEAN = Panel.CLEAN, DEEP = Panel.DEEP;
    private static final float SAMPLE_MS = 2.8f;

    public enum Mode { PEN, ERASE, LASSO, TEXT }
    public enum Eraser { PARTIAL, STROKE, REGION }

    public interface Host {
        void onInkChanged();
        void onSelectionChanged();
        void onSwipe(int direction);
        void onTapGesture(boolean redo);
        /** A highlighter stroke was finished. */
        void onMarked(Stroke s);
        /** The lasso went around nothing of ours; poly = x, y, _ triples in page units. */
        void onLassoEmpty(float[] poly);
        /** The card of a recording was tapped with a finger or the pen. */
        void onSound(SoundEl s);
        /** With the text tool: at = the text that was tapped, or null for a new one in box (no width after a tap). */
        void onText(TextEl at, RectF box);
        /** Split view: the other half is the one being worked on now. */
        void onPaneChanged();
    }

    public Host host;
    // Tool state, written by the UI under lock.
    private Mode mode = Mode.PEN;
    private Eraser eraser = Eraser.PARTIAL;
    private int penTool = Stroke.FOUNTAIN, penColor = Color.BLACK;
    private float penWidth = 5, eraserRadius = 20;
    public boolean holdForShape = true, fingerTurn = true, deepCleanAfterErase = true;
    public int activeLayer;
    /** View area covered by the floating selection menu; pen contacts starting there belong to the menu. */
    private volatile Cover[] covers = {};

    private final Panel panel;
    private final Object lock;
    private Canvas[] canvases;
    private Bitmap base, paper;
    private Canvas baseCanvas;
    private final Paint copy = new Paint();
    private boolean ready;

    private PageSession session;
    private float fit = 1, scale = 1, tx, ty;
    private final Matrix viewToPhys = new Matrix();
    private Matrix pageToPhys = new Matrix(), physToPage = new Matrix(), home = new Matrix();

    // Split view: one surface, two pages. The vendor's surface must not be resized while it is in
    // use, and this way both halves keep the fast ink. The fields above and below describe the half being worked on;
    // the other one waits here. Touching it exchanges the two.
    private static final class Pane {
        PageSession session;
        Bitmap paper;
        float fit = 1, scale = 1, tx, ty;
        int layer;
        Rect box = new Rect(), phys = new Rect();
        Matrix pageToPhys = new Matrix(), physToPage = new Matrix(), home = new Matrix();
    }
    private static final int GAP = 16;
    private Pane other;
    /** Where the page is shown, in view and in buffer pixels. */
    private Rect box = new Rect(), phys = new Rect();
    /** Side by side instead of one above the other; the share of the first half; whether that is the one in use. */
    private boolean across, first = true;
    private float share = 0.5f;

    // Current pen contact (overlay thread).
    private enum Act { NONE, WRITE, ERASE, LASSO, DRAG, PICK, FRAME }
    private Act act = Act.NONE;
    private StrokeBuilder wet;
    private int wetDrawn;
    private float clock;
    private long lastBatch;
    /** For the trace: fast refreshes of this contact, and when it was last noted. */
    private volatile int quick;
    private long beat;
    private volatile long lastPen;
    private float lastX, lastY, downX, downY, dwellX, dwellY;
    private long dwellSince;
    private boolean snapped, regionErase;
    private Stroke shape;
    private final RectF tempArea = new RectF();
    private final Rect flush = new Rect(), inkSettle = new Rect(), eraseSettle = new Rect();
    private int flushMode;
    private final Stroke.Pts lassoPts = new Stroke.Pts();
    private float lassoLen;
    private final Map<Long, Element> erased = new LinkedHashMap<>(), fragments = new LinkedHashMap<>();

    // Selection.
    private final List<Element> selection = new ArrayList<>();
    private final RectF selBox = new RectF();
    private int dragKind;
    private float[] dragM = identity();
    private Bitmap dragBmp;
    private final Rect dragOrigin = new Rect(), dragShown = new Rect();
    private long dragTime;

    /** Area of the temporary boxes around search results. */
    private final Rect marks = new Rect();
    private Stroke marked;
    /** The colour pass should follow at once. */
    private boolean quickSettle;
    private IntConsumer picker;
    private float[] emptyLasso;

    /** standard = do not use the vendor's handwriting service even if there is one. */
    public InkView(Context context, boolean standard) {
        super(context);
        copy.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
        panel = Panel.Chooser.create(context, this, standard);
        lock = panel.lock();
        InkPaint.direct = panel.direct();
        addView(panel.view(), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        Trail.add("ink: " + Panel.Chooser.used);
    }

    /** Whether this page is written through the tablet maker's service (never in a system split screen). */
    public boolean direct() { return panel.direct(); }

    public void setFingerInk(boolean on) { panel.setFingerInk(on); }

    /** Whether pen input and refreshes go through the tablet maker's own handwriting service. */
    public static boolean vendorInk() { return Panel.Chooser.used.equals("vendor"); }

    /** For the settings, before any page has been opened. */
    public static boolean vendorAvailable() {
        try {
            Class.forName("com.xrz.NoteView");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean penAvailable() { return StandardPanel.hasPen(); }

    // ---- lifecycle ----

    /** Longest panel waveform plus margin. */
    private static final long PANEL_BUSY_MS = 700;
    private volatile long lastCommit;
    /** The display buffer is gone or going: nothing may draw or refresh until the next onViewChanged. */
    private volatile boolean closing;
    /** The editor is not in front: no refreshes, or they would queue up behind a sleeping panel. */
    private volatile boolean paused;

    // The Bigme inkNote Color+ goes into standby five seconds after the last touch, without pausing the editor and with
    // the display still reported as on; it ignores keep-screen-on. The panel should not be driven while the system
    // suspends, so nothing is sent to it then. Strokes are kept and shown after waking.
    private final android.os.PowerManager power = getContext().getSystemService(android.os.PowerManager.class);
    private final Rect held = new Rect();
    private volatile boolean dozing;

    private boolean asleep() {
        boolean a = panel.direct() && !power.isInteractive();
        if (a && !dozing) {
            Trail.add("tablet asleep, drawing held back");
            postDelayed(wake, 200);
        }
        dozing = a;
        return a;
    }

    private final Runnable wake = this::showHeld;

    private void showHeld() {
        synchronized (lock) {
            removeCallbacks(wake);
            if (closing || paused) return;
            if (!power.isInteractive()) {
                postDelayed(wake, 200);
                return;
            }
            dozing = false;
            Rect d = new Rect(held);
            held.setEmpty();
            if (!d.isEmpty()) panel.refresh(d, FAST);
            if (owed != 0) onFocus(hasWindowFocus());
        }
    }

    /** Leaving the editor or locking the screen: keeps the stroke being written and stops refreshing. */
    public void pause() {
        removeCallbacks(settle);
        synchronized (lock) {
            finishContact();
            paused = true;
        }
        // The page drawn ahead is given back at once, not whenever Java tidies up. Behind a page being drawn, so nothing waits.
        AHEAD.execute(() -> {
            synchronized (aheadLock) {
                aheadPage = null;
                if (ahead != null) ahead.recycle();
                ahead = null;
            }
        });
    }

    public void resume() {
        if (!paused) return;
        synchronized (lock) {
            paused = false;
            if (ready && session != null) renderBoth(CLEAN);
        }
    }

    /** The pen will not be seen lifting any more: what is written so far becomes a normal stroke. */
    private void finishContact() {
        try {
            if (act == Act.WRITE && session != null && ready && wet != null) {
                removeCallbacks(dwellTick);
                flush.setEmpty();
                endStroke();
                act = Act.NONE;
                wet = null;
                Trail.add("unfinished stroke kept");
                if (host != null) post(host::onInkChanged);
            } else cancelContact();
        } catch (RuntimeException e) {
            Log.e(TAG, "finish contact", e);
        }
    }

    @Override
    public void onSurfaceCreated() {
        closing = false;
        Trail.add("ink surface created");
    }

    @Override public void onSurfaceOpening() { closing = false; }

    /** Refresh mode owed for changes made while a dialog was in front, or 0. */
    private volatile int owed;

    @Override
    public boolean mayShow(int mode) {
        if (closing || paused) return false;
        if (mode != 0 && asleep()) {
            owed = mode == DEEP || owed == DEEP ? DEEP : CLEAN;
            return false;
        }
        if (panel.direct() && mode != 0 && !hasWindowFocus()) {
            // The vendor service writes straight to the panel, so it would paint the page over the dialog.
            owed = mode == DEEP || owed == DEEP ? DEEP : CLEAN;
            return false;
        }
        if (mode != 0) {
            lastCommit = SystemClock.uptimeMillis();
            // Fast ones come many times a second while writing: those are only counted.
            if (act != Act.NONE && (mode == FAST || mode == FAST_ERASE)) quick++;
            else InkTrace.add(mode == DEEP ? "refresh deep" : mode == CLEAN ? "refresh clean" : mode == FAST || mode == FAST_ERASE ? "refresh fast" : "refresh " + mode);
        }
        return true;
    }

    @Override
    public void onFocus(boolean focus) {
        if (!focus) return;
        synchronized (lock) {
            if (!ready || paused || session == null) return;
            int mode = owed;
            owed = 0;
            if (mode != 0) panel.refresh(null, mode);
            if (!inkSettle.isEmpty() || !eraseSettle.isEmpty()) settleLater();
        }
    }

    // ---- small windows over the page ----

    /** A menu or panel floating over the page. */
    private static final class Cover {
        String slot;
        Rect at;
        Bitmap picture;
    }

    /**
     * Refreshes of the page go straight to the panel and know nothing of views above it: whatever floats over the page
     * was painted over by the next one. So the page's own buffer carries a picture of it. Pen contacts there are ignored.
     * v = null when it is gone; call again after its text has changed.
     */
    public void cover(String slot, android.view.View v, Rect at) {
        Cover n = null;
        if (v != null) {
            v.measure(MeasureSpec.makeMeasureSpec(at.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(at.height(), MeasureSpec.EXACTLY));
            v.layout(at.left, at.top, at.right, at.bottom);
            n = new Cover();
            n.slot = slot;
            n.at = new Rect(at);
            n.picture = Bitmap.createBitmap(at.width(), at.height(), Bitmap.Config.ARGB_8888);
            v.draw(new Canvas(n.picture));
        }
        synchronized (lock) {
            List<Cover> l = new ArrayList<>();
            Cover old = null;
            for (Cover c : covers) if (c.slot.equals(slot)) old = c; else l.add(c);
            if (n != null) l.add(n);
            if (n == null && old == null) return;
            covers = l.toArray(new Cover[0]);
            if (!ready || canvases == null || session == null) return;
            if (old != null && (n == null || !n.at.equals(old.at))) {
                Rect d = area(old);
                restore(d);
                show(d, act == Act.NONE ? CLEAN : FAST);
                inkSettle.union(d);
                settleLater();
            }
            if (n != null) drawCovers(area(n));
        }
    }

    private Rect area(Cover c) {
        RectF f = new RectF(c.at);
        viewToPhys.mapRect(f);
        Rect r = new Rect();
        f.round(r);
        return r.intersect(0, 0, base.getWidth(), base.getHeight()) ? r : new Rect();
    }

    /** Puts the pictures back after something was drawn over them. d = null: everywhere. */
    private void drawCovers(Rect d) {
        for (Cover v : covers) {
            Rect a = area(v);
            if (d != null && !a.intersect(d)) continue;
            for (Canvas c : canvases) {
                if (c == null) continue;
                c.save();
                c.clipRect(a);
                c.concat(viewToPhys);
                c.drawBitmap(v.picture, v.at.left, v.at.top, null);
                c.restore();
            }
        }
    }

    /** Keeps temporary marks off the floating windows. */
    private void clipCovers(Canvas c) { for (Cover v : covers) c.clipOutRect(area(v)); }

    @Override
    public void onSurfaceLeaving(boolean resized) {
        Trail.add(resized ? "ink surface resized" : "ink surface closing");
        removeCallbacks(settle);
        synchronized (lock) { // waits for a stroke being drawn
            finishContact();
            closing = true;
            ready = false;
            canvases = new Canvas[0];
        }
        panel.halt();
        if (panel.direct()) awaitPanel();
        if (!resized) Trail.add("ink surface quiet");
    }

    private void awaitPanel() {
        long wait = lastCommit + PANEL_BUSY_MS - SystemClock.uptimeMillis();
        if (wait > 0) SystemClock.sleep(Math.min(wait, PANEL_BUSY_MS));
    }

    @Override
    public void onSurfaceReady(int vw, int vh, int pw, int ph, int rotation, Canvas[] c) {
        canvases = c;
        if (pw <= 0 || ph <= 0) return;
        viewToPhys.reset();
        switch (rotation) {
            case 90: viewToPhys.setTranslate(0, -vh); viewToPhys.postRotate(90); break;
            case 180: viewToPhys.setTranslate(-vw, -vh); viewToPhys.postRotate(180); break;
            case 270: viewToPhys.setTranslate(-vw, 0); viewToPhys.postRotate(-90); break;
            default:
        }
        if (base == null || base.getWidth() != pw || base.getHeight() != ph) {
            base = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
            baseCanvas = new Canvas(base);
        }
        ready = true;
        Trail.add("ink surface ready " + pw + "x" + ph);
        layoutPanes();
        if (session != null) renderBoth(CLEAN);
    }

    @Override
    public boolean drawPage() {
        if (!ready || session == null || canvases == null || canvases[0] == null
                || canvases[0].getWidth() != base.getWidth() || canvases[0].getHeight() != base.getHeight()) return false;
        canvases[0].drawBitmap(base, 0, 0, copy);
        drawCovers(null);
        return true;
    }

    public void setSession(PageSession s, boolean deep) {
        synchronized (lock) {
            finishContact();
            clearSelectionState();
            session = s;
            activeLayer = Math.min(activeLayer, s.note.layers.size() - 1);
            marks.setEmpty();
            if (ready) {
                fitPage();
                renderAll(deep ? DEEP : CLEAN);
            }
        }
        notifySelection();
    }

    public Object lock() { return lock; }

    public void setPen(int tool, int color, float width) {
        synchronized (lock) {
            mode = Mode.PEN;
            penTool = tool;
            penColor = color;
            penWidth = width;
        }
        clearSelection();
    }

    public void setEraser(Eraser e, float radius) {
        synchronized (lock) {
            mode = Mode.ERASE;
            configureEraser(e, radius);
        }
        clearSelection();
    }

    /** Eraser settings also apply to the pen tail, whatever tool is selected. */
    public void configureEraser(Eraser e, float radius) {
        synchronized (lock) {
            eraser = e;
            eraserRadius = radius;
        }
    }

    public void setLasso() {
        synchronized (lock) { mode = Mode.LASSO; }
    }

    public void setText() {
        synchronized (lock) { mode = Mode.TEXT; }
    }

    // ---- geometry ----

    /** Divides the surface and fits both pages. */
    private void layoutPanes() {
        Rect a = new Rect(0, 0, getWidth(), getHeight()), b = new Rect(a);
        if (other != null) {
            if (across) {
                a.right = Math.round(a.width() * share) - GAP / 2;
                b.left = a.right + GAP;
            } else {
                a.bottom = Math.round(a.height() * share) - GAP / 2;
                b.top = a.bottom + GAP;
            }
            exchange();
            place(first ? b : a);
            exchange();
        }
        place(first || other == null ? a : b);
    }

    private void place(Rect to) {
        box.set(to);
        RectF f = new RectF(to);
        viewToPhys.mapRect(f);
        f.round(phys);
        if (!phys.intersect(0, 0, base.getWidth(), base.getHeight())) phys.setEmpty();
        // 16 bits are plenty for a 4096-colour panel and halve the memory.
        int w = Math.max(1, phys.width()), h = Math.max(1, phys.height());
        if (paper == null || paper.getWidth() != w || paper.getHeight() != h) paper = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        if (session != null) fitPage();
    }

    /** The half in use and the waiting one change roles. Nothing is drawn. */
    private void exchange() {
        Pane o = other, n = new Pane();
        n.session = session; n.paper = paper; n.fit = fit; n.scale = scale; n.tx = tx; n.ty = ty; n.layer = activeLayer;
        n.box = box; n.phys = phys; n.pageToPhys = pageToPhys; n.physToPage = physToPage; n.home = home;
        session = o.session; paper = o.paper; fit = o.fit; scale = o.scale; tx = o.tx; ty = o.ty; activeLayer = o.layer;
        box = o.box; phys = o.phys; pageToPhys = o.pageToPhys; physToPage = o.physToPage; home = o.home;
        other = n;
    }

    /** Goes on in the other half. Under the lock; what has to be shown is added to flush. */
    private void changePane() {
        if (!selection.isEmpty()) dropSelection();
        exchange();
        first = !first;
        divider();
    }

    /** The page being worked on. */
    public PageSession session() { synchronized (lock) { return session; } }

    /** The strip between the halves; its dark side is next to the one in use. */
    private void divider() {
        if (other == null || canvases == null) return;
        Rect v = new Rect(box);
        v.union(other.box);
        Rect a = first ? box : other.box, half;
        if (across) v.set(a.right, v.top, a.right + GAP, v.bottom);
        else v.set(v.left, a.bottom, v.right, a.bottom + GAP);
        half = new Rect(v);
        if (across) { if (first) half.right -= GAP / 2; else half.left += GAP / 2; }
        else if (first) half.bottom -= GAP / 2; else half.top += GAP / 2;
        Paint p = new Paint();
        baseCanvas.save();
        baseCanvas.concat(viewToPhys);
        p.setColor(0xFFC8C8C8);
        baseCanvas.drawRect(v, p);
        p.setColor(Color.BLACK);
        baseCanvas.drawRect(half, p);
        baseCanvas.restore();
        RectF f = new RectF(v);
        viewToPhys.mapRect(f);
        Rect d = new Rect();
        f.round(d);
        if (!d.intersect(0, 0, base.getWidth(), base.getHeight())) return;
        restore(d);
        addFlush(d);
        inkSettle.union(d);
    }

    public boolean isSplit() { synchronized (lock) { return other != null; } }

    /** Shows a second page next to the open one, which stays the one in use. Again: with another page or another division. */
    public void split(PageSession second, int layer, boolean sideBySide, float firstShare, boolean openFirst) {
        synchronized (lock) {
            finishContact();
            clearSelectionState();
            if (other == null) other = new Pane();
            if (other.session != second) other.layer = layer;
            other.session = second;
            across = sideBySide;
            share = firstShare;
            first = openFirst;
            arrange();
        }
        notifySelection();
    }

    /** Back to one page: the one in use. */
    public void unsplit() {
        synchronized (lock) {
            if (other == null) return;
            finishContact();
            clearSelectionState();
            other = null;
            first = true;
            arrange();
        }
        notifySelection();
    }

    private void arrange() {
        marks.setEmpty();
        synchronized (aheadLock) { aheadPage = null; }
        if (!ready) return;
        layoutPanes();
        if (session != null) renderBoth(DEEP);
    }

    private void fitPage() {
        Note.Page p = session.page;
        fit = Math.min(box.width() / (float) p.w, box.height() / (float) p.h);
        // Our own page size fills the screen 1:1, which keeps ink pixel-sharp.
        if (Math.abs(fit - 1) < 0.03f) fit = 1;
        scale = fit;
        // Half a screen is too small for a whole page: it starts at full width and is moved with a finger.
        if (other != null) scale = Math.max(fit, box.width() / (float) p.w);
        if (Math.abs(scale - 1) < 0.01f) scale = Math.max(fit, 1);
        tx = box.left;
        ty = box.top;
        updateMatrix();
        home.set(pageToPhys);
    }

    private void updateMatrix() {
        float pw = session.page.w * scale, ph = session.page.h * scale;
        tx = pw <= box.width() ? box.left + (box.width() - pw) / 2 : Math.max(box.right - pw, Math.min(box.left, tx));
        ty = ph <= box.height() ? box.top + (box.height() - ph) / 2 : Math.max(box.bottom - ph, Math.min(box.top, ty));
        if (scale == 1) {
            tx = Math.round(tx);
            ty = Math.round(ty);
        }
        pageToPhys.setScale(scale, scale);
        pageToPhys.postTranslate(tx, ty);
        pageToPhys.postConcat(viewToPhys);
        pageToPhys.invert(physToPage);
    }

    public boolean isZoomed() { return scale > fit * 1.01f; }

    /** Page point at the centre of what is visible, for pasting. */
    public float[] visibleCenter() {
        return new float[]{(box.exactCenterX() - tx) / scale, (box.exactCenterY() - ty) / scale};
    }

    private Rect toPhys(float l, float t, float r, float b, int pad) {
        RectF f = new RectF(l, t, r, b);
        pageToPhys.mapRect(f);
        Rect o = new Rect();
        f.roundOut(o);
        o.inset(-pad, -pad);
        if (!o.intersect(phys)) o.setEmpty();
        return o;
    }

    private Rect toPhys(Element e) { return toPhys(e.l, e.t, e.r, e.b, 3); }

    // ---- painting (all under lock) ----

    /** Draws one page's paper in the background. Drawing a PDF page is most of the time a page turn takes. */
    private static final java.util.concurrent.ExecutorService AHEAD = java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE);
        r.run();
    }, "ahead"));
    private final Object aheadLock = new Object();
    private Bitmap ahead;
    private Note.Page aheadPage;
    private String aheadLook;
    private final Matrix aheadMatrix = new Matrix();

    /** Everything about a page besides its place that decides how its paper looks. */
    private static String look(Note.Page p) { return p.asset + "/" + p.pdfPage + "/" + p.template + "/" + p.w + "x" + p.h; }

    /** Gets a page ready that will probably be opened next. Only PDF pages are slow enough to matter. */
    public void prepare(com.inkdesk.note.model.Library lib, Note note, Note.Page p) {
        Matrix m = new Matrix();
        int w, h;
        synchronized (lock) {
            if (!ready || paused || session == null || !p.isPdf() || p.w != session.page.w || p.h != session.page.h) return;
            m.set(home);
            m.postTranslate(-phys.left, -phys.top);
            w = paper.getWidth();
            h = paper.getHeight();
        }
        String look = look(p);
        AHEAD.execute(() -> {
            synchronized (aheadLock) {
                if (aheadPage == p && look.equals(aheadLook) && m.equals(aheadMatrix)) return;
                aheadPage = null;
                try {
                    if (ahead == null || ahead.getWidth() != w || ahead.getHeight() != h) ahead = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
                } catch (OutOfMemoryError e) {
                    return; // it is only a convenience
                }
                InkPaint.paper(ahead, m, lib, note, p, 4);
                aheadMatrix.set(m);
                aheadLook = look;
                aheadPage = p;
            }
        });
    }

    /** Uses the page drawn ahead if it is exactly the one needed now. */
    private boolean takeAhead(Matrix m) {
        synchronized (aheadLock) {
            if (aheadPage != session.page || !look(session.page).equals(aheadLook) || !m.equals(aheadMatrix)
                    || ahead.getWidth() != paper.getWidth() || ahead.getHeight() != paper.getHeight()) return false;
            Bitmap b = paper;
            paper = ahead;
            ahead = b;
            aheadPage = null;
            return true;
        }
    }

    private void renderAll(int refresh) {
        renderPage();
        if (!ready || canvases == null) return;
        panel.refresh(other == null ? null : new Rect(phys), refresh);
    }

    private void renderBoth(int refresh) {
        if (other != null) {
            exchange();
            if (session != null) renderPage();
            exchange();
        }
        renderPage();
        divider();
        if (ready && canvases != null) panel.refresh(null, refresh);
    }

    private void renderPage() {
        long begin = SystemClock.uptimeMillis();
        Matrix m = new Matrix(pageToPhys);
        m.postTranslate(-phys.left, -phys.top);
        boolean had = takeAhead(m);
        if (!had) InkPaint.paper(paper, m, session.lib, session.note, session.page);
        Canvas c = new Canvas(paper);
        Path sheet = new Path();
        sheet.addRect(0, 0, session.page.w, session.page.h, Path.Direction.CW);
        sheet.transform(m);
        RectF s = new RectF();
        sheet.computeBounds(s, true);
        c.clipOutRect(s);
        c.drawColor(0xFFE4E4E4);
        repaint(new Rect(phys));
        Log.i(TAG, "page drawn in " + (SystemClock.uptimeMillis() - begin) + " ms" + (had ? ", paper was ready" : ""));
    }

    /** Rebuilds an area of base from paper and elements, then shows it. */
    private void repaint(Rect d) {
        if (d.isEmpty()) return;
        baseCanvas.save();
        baseCanvas.clipRect(d);
        Rect from = new Rect(d);
        from.offset(-phys.left, -phys.top);
        baseCanvas.drawBitmap(paper, from, d, copy);
        baseCanvas.concat(pageToPhys);
        RectF clip = new RectF(d);
        physToPage.mapRect(clip);
        List<Element> els = session.els;
        if (act == Act.DRAG && dragBmp != null) {
            els = new ArrayList<>(els);
            els.removeAll(selection);
        }
        InkPaint.draw(baseCanvas, els, session.lib, session.note, clip);
        baseCanvas.restore();
        restore(d);
    }

    /** Drops temporary marks in an area. */
    private void restore(Rect d) {
        if (d.isEmpty() || canvases == null) return;
        for (Canvas c : canvases) if (c != null) c.drawBitmap(base, d, d, copy);
        drawCovers(d);
    }

    private interface Painter { void paint(Canvas c); }

    private void temp(Painter p) {
        for (Canvas c : canvases) {
            if (c == null) continue;
            c.save();
            c.clipRect(phys);
            clipCovers(c);
            c.concat(pageToPhys);
            p.paint(c);
            c.restore();
        }
    }

    private void show(Rect d, int refresh) {
        if (!d.isEmpty()) panel.refresh(d, refresh);
    }

    // ---- pen input ----

    @Override public void onPenNear() { lastPen = SystemClock.uptimeMillis(); }

    @Override
    public boolean onPen(Panel.Pen b) {
        if (!ready || paused || session == null) return false;
        flush.setEmpty();
        flushMode = FAST;
        long t0 = System.nanoTime();
        long now = SystemClock.uptimeMillis();
        long gap = now - lastBatch;
        lastBatch = now;
        // Samples carry no timestamp; they come at a fixed rate, except after a pause.
        if (gap > 25) clock += gap;
        float[] q = new float[2];
        try {
            for (int i = 0; i < b.n; i++) {
                clock += SAMPLE_MS;
                if (b.act[i] == Panel.Pen.DOWN && otherAt(b.x[i], b.y[i]) && picker == null && !covered(b.x[i], b.y[i])) {
                    if (act != Act.NONE) finishContact();
                    changePane();
                    if (host != null) post(host::onPaneChanged);
                }
                // What leaves its half is not part of the stroke.
                boolean out = b.outside[i] || other != null && picker == null && act != Act.PICK && !phys.contains((int) b.x[i], (int) b.y[i]);
                q[0] = b.x[i];
                q[1] = b.y[i];
                physToPage.mapPoints(q);
                switch (b.act[i]) {
                    case Panel.Pen.DOWN:
                        cut = false;
                        if (!out) down(q[0], q[1], b.pressure[i], b.tail[i], now);
                        quick = 0;
                        beat = now;
                        InkTrace.add("pen down " + act); break;
                    case Panel.Pen.MOVE:
                        // Goes on after what was there had already been saved.
                        if (cut && act == Act.NONE && !out) {
                            cut = false;
                            down(q[0], q[1], b.pressure[i], false, now);
                        }
                        if (act != Act.NONE && !out && (act != Act.WRITE || onSheet(q[0], q[1]))) move(q[0], q[1], b.pressure[i], now); break;
                    case Panel.Pen.UP:
                        cut = false;
                        up(now);
                        InkTrace.add("pen up, " + quick + " fast refreshes"); break;
                    default:
                }
            }
            if (act == Act.WRITE && !snapped) drawWet();
            if (act != Act.NONE && now - beat >= 1000) {
                beat = now;
                InkTrace.add("pen still down, " + quick + " fast refreshes");
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "pen handling", e);
            cancelContact();
        }
        long took = System.nanoTime() - t0;
        drawn++;
        drawNs += took;
        drawMax = Math.max(drawMax, took);
        if (act == Act.NONE) {
            Log.i(TAG, String.format("contact: %d batches, %.1f ms each, longest %.1f ms", drawn, drawNs / 1e6 / drawn, drawMax / 1e6));
            drawn = 0;
            drawNs = drawMax = 0;
        }
        if (!flush.isEmpty() && asleep()) {
            held.union(flush);
            return false;
        }
        if (!held.isEmpty()) {
            flush.union(held);
            held.setEmpty();
        }
        b.flush.set(flush);
        b.mode = flushMode;
        return !flush.isEmpty();
    }

    /** Drawing time of the current contact, logged at pen-up. */
    private int drawn;
    private long drawNs, drawMax;

    private boolean otherAt(float x, float y) { return other != null && other.session != null && other.phys.contains((int) x, (int) y); }

    /** Ink beside the page would be missing from every export. */
    private boolean onSheet(float x, float y) { return x > -12 && y > -12 && x < session.page.w + 12 && y < session.page.h + 12; }

    /** Whether a floating window is there (buffer pixels). */
    private boolean covered(float x, float y) {
        for (Cover c : covers) if (area(c).contains((int) x, (int) y)) return true;
        return false;
    }

    private void down(float x, float y, float pressure, boolean tail, long now) {
        // The last stroke never ended: the lifting of the pen was lost. It is still a stroke.
        if (act != Act.NONE) finishContact();
        removeCallbacks(settle);
        float[] v = {x * scale + tx, y * scale + ty};
        for (Cover c : covers) {
            if (v[0] > c.at.left - 10 && v[0] < c.at.right + 10 && v[1] > c.at.top - 10 && v[1] < c.at.bottom + 10) return;
        }
        clock = 0;
        lastX = downX = dwellX = x;
        lastY = downY = dwellY = y;
        dwellSince = now;
        snapped = false;
        shape = null;
        tempArea.setEmpty();
        clearMarks();
        if (picker != null) {
            act = Act.PICK;
            return;
        }
        boolean erase = tail || mode == Mode.ERASE;
        if (!selection.isEmpty()) {
            dragKind = erase ? 0 : hitSelection(x, y);
            if (dragKind != 0) {
                act = Act.DRAG;
                dragM = identity();
                return;
            }
            dropSelection();
            if (!erase && mode == Mode.TEXT) {
                // This tap only ends the selection.
                act = Act.FRAME;
                frameOff = true;
                return;
            }
        }
        regionErase = false;
        if (erase && eraser != Eraser.REGION) {
            act = Act.ERASE;
            erased.clear();
            fragments.clear();
            eraseTo(x, y);
        } else if (erase || mode == Mode.LASSO) {
            act = Act.LASSO;
            regionErase = erase;
            lassoPts.n = 0;
            lassoPts.add(x, y, 0);
            lassoLen = 0;
        } else if (mode == Mode.TEXT) {
            act = Act.FRAME;
            frameOff = !onSheet(x, y);
            frameAt = now;
        } else if (onSheet(x, y)) {
            act = Act.WRITE;
            wet = new StrokeBuilder(penTool, penColor, penWidth, 1 / scale);
            wetDrawn = 0;
            wet.add(x, y, pressure, clock);
            postDelayed(dwellTick, 250);
        }
    }

    private void move(float x, float y, float pressure, long now) {
        switch (act) {
            case WRITE:
                if (Math.hypot(x - dwellX, y - dwellY) * scale > 7) {
                    dwellX = x;
                    dwellY = y;
                    dwellSince = now;
                }
                if (!snapped) wet.add(x, y, pressure, clock);
                break;
            case ERASE: eraseTo(x, y); break;
            case LASSO: lassoTo(x, y); break;
            case DRAG: dragTo(x, y, now, false); break;
            case FRAME: frameTo(x, y, now); break;
            default:
        }
        lastX = x;
        lastY = y;
    }

    private void up(long now) {
        Act a = act;
        SoundEl tapped = null;
        TextEl text = null;
        RectF box = null;
        if (a == Act.WRITE) {
            float most = 25 / scale + 2 * penWidth;
            if (!snapped && tempArea.width() < most && tempArea.height() < most) tapped = soundAt(downX, downY);
            if (tapped != null) {
                // A tap on the card, not a dot on it.
                Rect d = toPhys(tempArea.left, tempArea.top, tempArea.right, tempArea.bottom, 6);
                restore(d);
                addFlush(d);
                inkSettle.union(d);
            } else {
                if (!snapped) trySnap(now, 420);
                endStroke();
            }
        } else if (a == Act.ERASE) {
            endErase();
        } else if (a == Act.LASSO) {
            endLasso();
        } else if (a == Act.DRAG) {
            if (mode == Mode.TEXT && dragBmp == null && dragKind == 1 && selection.size() == 1 && selection.get(0) instanceof TextEl) text = (TextEl) selection.get(0);
            dragTo(lastX, lastY, now, true);
        } else if (a == Act.FRAME) {
            clearFrame();
            if (!frameOff) {
                box = new RectF(Math.min(downX, lastX), Math.min(downY, lastY), Math.max(downX, lastX), Math.max(downY, lastY));
                if (box.width() * scale < 40) {
                    text = textAt(downX, downY);
                    box.set(downX, downY, downX, downY);
                }
            }
        } else if (a == Act.PICK) {
            pickAt(lastX, lastY);
        }
        act = Act.NONE;
        wet = null;
        removeCallbacks(dwellTick);
        settleLater();
        if (a != Act.NONE && host != null) {
            Stroke m = marked;
            float[] e = emptyLasso;
            post(host::onInkChanged);
            if (m != null) post(() -> host.onMarked(m));
            if (e != null) post(() -> host.onLassoEmpty(e));
            SoundEl s = tapped;
            if (s != null) post(() -> host.onSound(s));
            TextEl w = text;
            RectF at = box;
            if (w != null || at != null) post(() -> host.onText(w, at));
        }
        marked = null;
        emptyLasso = null;
    }

    // ---- text tool ----

    /** The box being drawn for a new text, and what of it is on the screen. */
    private final RectF frame = new RectF();
    private boolean frameOff;
    private long frameAt;

    private void frameTo(float x, float y, long now) {
        if (frameOff || now - frameAt < 70 || Math.abs(x - downX) * scale < 40) return;
        frameAt = now;
        clearFrame();
        frame.set(Math.min(downX, x), Math.min(downY, y), Math.max(downX, x), Math.max(downY, y));
        Paint p = framePaint();
        temp(c -> c.drawRect(frame, p));
        addFlush(toPhys(frame.left, frame.top, frame.right, frame.bottom, 4));
    }

    private void clearFrame() {
        if (frame.isEmpty()) return;
        float[][] sides = {{frame.left, frame.top, frame.right, frame.top}, {frame.left, frame.bottom, frame.right, frame.bottom},
                {frame.left, frame.top, frame.left, frame.bottom}, {frame.right, frame.top, frame.right, frame.bottom}};
        for (float[] s : sides) {
            Rect d = toPhys(s[0], s[1], s[2], s[3], 4);
            restore(d);
            addFlush(d);
            inkSettle.union(d);
        }
        frame.setEmpty();
    }

    /** The topmost text there that can be changed, or null. */
    private TextEl textAt(float x, float y) {
        TextEl r = null;
        for (Element e : session.els) if (e instanceof TextEl && e.layer == activeLayer && e.intersects(x, y, x, y)) r = (TextEl) e;
        return r;
    }

    private boolean tapText(float x, float y) {
        TextEl t;
        synchronized (lock) {
            if (mode != Mode.TEXT || !selection.isEmpty() || session == null || !onSheet(x, y)) return false;
            t = textAt(x, y);
        }
        if (host != null) host.onText(t, new RectF(x, y, x, y));
        return true;
    }

    /** The topmost visible card there, or null. */
    private SoundEl soundAt(float x, float y) {
        SoundEl r = null;
        for (Element e : session.els) {
            if (e instanceof SoundEl && e.intersects(x, y, x, y) && (e.layer >= session.note.layers.size() || session.note.layers.get(e.layer).visible)) r = (SoundEl) e;
        }
        return r;
    }

    public boolean isReady() { synchronized (lock) { return ready && !paused && session != null; } }

    /** A place of this size in the visible part of the page with nothing on it, or its top right corner. Returns left and top. */
    public float[] freeSpot(float w, float h) {
        synchronized (lock) {
            Note.Page p = session.page;
            float l = Math.max(0, (box.left - tx) / scale) + 40, t = Math.max(0, (box.top - ty) / scale) + 40;
            float r = Math.min(p.w, (box.right - tx) / scale) - 40, b = Math.min(p.h, (box.bottom - ty) / scale) - 40;
            for (float y = t; y + h <= b; y += 58) {
                for (float x : new float[]{r - w, l, (l + r - w) / 2}) {
                    boolean free = x >= 0;
                    for (Element e : session.els) free &= !e.intersects(x - 12, y - 12, x + w + 12, y + h + 12);
                    if (free && (p.asset == null || blank(toPhys(x, y, x + w, y + h, 0)))) return new float[]{x, y};
                }
            }
            return new float[]{Math.max(0, r - w), t};
        }
    }

    /** Whether the printed page is empty there. */
    private boolean blank(Rect d) {
        for (int x = d.left; x < d.right; x += 5) for (int y = d.top; y < d.bottom; y += 3) {
            if (Color.luminance(base.getPixel(x, y)) < 0.7f) return false;
        }
        return true;
    }

    private void clearMarks() {
        if (marks.isEmpty()) return;
        restore(marks);
        addFlush(marks);
        marks.setEmpty();
    }

    /** Frames search results until the pen touches the page. */
    public void mark(List<RectF> boxes) {
        synchronized (lock) {
            if (!ready || session == null || act != Act.NONE || boxes.isEmpty()) return;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(4 / scale);
            // Frames of an earlier search go.
            Rect d = new Rect(marks);
            restore(marks);
            marks.setEmpty();
            for (RectF b : boxes) {
                RectF o = new RectF(b);
                o.inset(-7 / scale, -5 / scale);
                temp(c -> c.drawRoundRect(o, 8 / scale, 8 / scale, p));
                d.union(toPhys(o.left, o.top, o.right, o.bottom, 5));
            }
            marks.union(d);
            show(d, CLEAN);
        }
    }

    private void cancelContact() {
        if (act == Act.ERASE) endErase();
        if (act == Act.DRAG) finishDrag(false);
        if (act == Act.FRAME && !frame.isEmpty()) {
            Rect d = toPhys(frame.left, frame.top, frame.right, frame.bottom, 4);
            clearFrame();
            show(d, FAST);
        }
        if (act == Act.WRITE || act == Act.LASSO) {
            Rect d = toPhys(tempArea.left, tempArea.top, tempArea.right, tempArea.bottom, 6);
            restore(d);
            show(d, FAST);
        }
        act = Act.NONE;
        wet = null;
    }

    private void addFlush(Rect d) { if (!d.isEmpty()) flush.union(d); }

    // ---- writing ----

    private void drawWet() {
        int n = wet.out.n;
        if (n - wetDrawn < 3) return;
        int from = Math.max(0, wetDrawn - 3);
        float[] a = wet.out.a;
        RectF d = new RectF(a[from], a[from + 1], a[from], a[from + 1]);
        float w = 0;
        for (int i = from; i < n; i += 3) {
            d.union(a[i], a[i + 1]);
            w = Math.max(w, a[i + 2]);
        }
        d.inset(-w / 2 - 1, -w / 2 - 1);
        Paint paint = InkPaint.wetPaint(wet.tool, wet.color, physToPage);
        Path piece = wet.tool == Stroke.DASH ? null : InkPaint.outline(a, from, n);
        temp(c -> {
            if (piece != null) {
                c.drawPath(piece, paint);
                return;
            }
            // Dashes: skip the gaps by travelled length; the exact pattern is drawn at pen-up.
            float run = 0;
            for (int i = 3; i < n; i += 3) {
                run += Math.hypot(a[i] - a[i - 3], a[i + 1] - a[i - 2]);
                if (i > from && run % (penWidth * 5.6f) < penWidth * 3.2f) c.drawCircle(a[i], a[i + 1], a[i + 2] / 2, paint);
            }
        });
        wetDrawn = n;
        tempArea.union(d);
        addFlush(toPhys(d.left, d.top, d.right, d.bottom, 2));
    }

    /** The stroke going on was saved because no samples came any more; the pen may still be down. */
    private boolean cut;

    /** Checks for "draw and hold" even when a resting pen sends no samples. */
    private final Runnable dwellTick = new Runnable() {
        @Override public void run() {
            synchronized (lock) {
                if (act != Act.WRITE || session == null) return;
                flush.setEmpty();
                if (!snapped) trySnap(SystemClock.uptimeMillis(), 520);
                if (snapped) show(flush, FAST);
                if (SystemClock.uptimeMillis() - lastBatch > 3000) {
                    finishContact();
                    show(flush, FAST);
                    settleLater();
                    cut = true;
                } else postDelayed(this, snapped ? 1000 : 120);
            }
        }
    };

    private void trySnap(long now, long hold) {
        if (!holdForShape || now - dwellSince < hold || wet.length() * scale < 60) return;
        Stroke s = ShapeRecognizer.recognize(wet.tool, wet.color, penWidth, wet.out.toArray());
        if (s == null) return;
        snapped = true;
        shape = s;
        Rect old = toPhys(tempArea.left, tempArea.top, tempArea.right, tempArea.bottom, 3);
        restore(old);
        addFlush(old);
        Paint wetP = InkPaint.wetPaint(s.tool, s.color, physToPage);
        if (InkPaint.pale(s.color)) temp(c -> c.drawPath(InkPaint.outline(s.p, 0, s.p.length), wetP));
        else temp(c -> InkPaint.draw(c, s));
        tempArea.union(s.l, s.t, s.r, s.b);
        addFlush(toPhys(s));
    }

    private void endStroke() {
        Stroke s = session.place(snapped ? shape : wet.finish(), activeLayer);
        session.commit(new Edit(new ArrayList<>(), one(s)), false);
        if (s.tool == Stroke.MARKER) marked = s;
        boolean onTop = true;
        for (int i = activeLayer + 1; i < session.note.layers.size(); i++) onTop &= !session.note.layers.get(i).visible;
        if (activeLayer < session.note.layers.size() && !session.note.layers.get(activeLayer).visible) onTop = false;
        Rect d = toPhys(s);
        if (onTop) {
            baseCanvas.save();
            baseCanvas.clipRect(phys);
            baseCanvas.concat(pageToPhys);
            InkPaint.draw(baseCanvas, s);
            baseCanvas.restore();
        } else {
            repaint(d);
        }
        d.union(toPhys(tempArea.left, tempArea.top, tempArea.right, tempArea.bottom, 3));
        restore(d);
        // Pale ink would vanish in the fast mode, so its dots stay on the panel until the colour pass replaces them.
        if (panel.direct() && InkPaint.pale(s.color)) quickSettle = true;
        else addFlush(d);
        inkSettle.union(d);
    }

    // ---- erasing ----

    private void eraseTo(float x, float y) {
        flushMode = FAST_ERASE;
        float rad = eraserRadius / scale;
        RectF d = new RectF();
        for (Element e : new ArrayList<>(session.els)) {
            if (e.layer != activeLayer || !(e instanceof Stroke)) continue;
            Stroke s = (Stroke) e;
            if (!s.touches(lastX, lastY, x, y, rad)) continue;
            List<Stroke> rest = eraser == Eraser.STROKE ? new ArrayList<>() : s.erase(lastX, lastY, x, y, rad);
            if (rest == null) continue;
            session.els.remove(s);
            if (fragments.remove(s.id) == null) erased.put(s.id, s);
            for (Stroke f : rest) {
                session.insert(f);
                fragments.put(f.id, f);
            }
            // The whole stroke area: dropped crumbs can lie outside the eraser itself.
            d.union(s.l, s.t, s.r, s.b);
        }
        if (d.isEmpty()) return;
        Rect p = toPhys(d.left, d.top, d.right, d.bottom, 3);
        repaint(p);
        addFlush(p);
        eraseSettle.union(p);
    }

    private void endErase() {
        if (!erased.isEmpty())
            session.commit(new Edit(new ArrayList<>(erased.values()), new ArrayList<>(fragments.values())), true);
        erased.clear();
        fragments.clear();
    }

    // ---- lasso ----

    private void lassoTo(float x, float y) {
        float ox = lastX, oy = lastY;
        float step = (float) Math.hypot(x - ox, y - oy);
        if (step == 0) return;
        lassoPts.add(x, y, 0);
        boolean on = (lassoLen * scale) % 22 < 13;
        lassoLen += step;
        Paint p = framePaint();
        p.setPathEffect(null);
        if (on) temp(c -> c.drawLine(ox, oy, x, y, p));
        RectF d = new RectF(Math.min(ox, x), Math.min(oy, y), Math.max(ox, x), Math.max(oy, y));
        d.inset(-3 / scale, -3 / scale);
        tempArea.union(d);
        addFlush(toPhys(d.left, d.top, d.right, d.bottom, 2));
    }

    private void endLasso() {
        Rect marks = toPhys(tempArea.left, tempArea.top, tempArea.right, tempArea.bottom, 4);
        restore(marks);
        addFlush(marks);
        inkSettle.union(marks);
        float[] v = lassoPts.toArray();
        boolean tap = lassoLen * scale < 25;
        if (regionErase) {
            if (!tap) eraseRegion(v);
            return;
        }
        List<Element> hit = new ArrayList<>();
        for (Element e : session.els) {
            if (e.layer != activeLayer) continue;
            if (tap) {
                if (!(e instanceof Stroke) && e.intersects(downX, downY, downX, downY)) {
                    hit.clear();
                    hit.add(e);
                }
            } else if (encloses(v, e)) {
                hit.add(e);
            }
        }
        if (!hit.isEmpty()) select(hit);
        else if (!tap) emptyLasso = v;
    }

    /** Strokes count when most of their length is inside; pictures and text when their centre is. */
    private static boolean encloses(float[] poly, Element e) {
        return e instanceof Stroke ? ((Stroke) e).inside(poly) >= 0.6f : contains(poly, (e.l + e.r) / 2, (e.t + e.b) / 2);
    }

    private static boolean contains(float[] poly, float x, float y) { return Stroke.contains(poly, x, y); }

    private void eraseRegion(float[] poly) {
        flushMode = FAST_ERASE;
        List<Element> gone = new ArrayList<>(), rest = new ArrayList<>();
        RectF d = new RectF();
        for (Element e : session.els) {
            if (e.layer != activeLayer) continue;
            if (e instanceof Stroke) {
                List<Stroke> f = ((Stroke) e).eraseInside((x, y, w) -> contains(poly, x, y));
                if (f == null) continue;
                rest.addAll(f);
            } else if (!(contains(poly, e.l, e.t) && contains(poly, e.r, e.b) && contains(poly, e.l, e.b) && contains(poly, e.r, e.t))) {
                continue;
            }
            gone.add(e);
            d.union(e.l, e.t, e.r, e.b);
        }
        if (gone.isEmpty()) return;
        session.commit(new Edit(gone, rest), false);
        Rect p = toPhys(d.left, d.top, d.right, d.bottom, 3);
        repaint(p);
        addFlush(p);
        eraseSettle.union(p);
    }

    // ---- selection ----

    private Paint framePaint() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.5f / scale);
        p.setPathEffect(new DashPathEffect(new float[]{12 / scale, 8 / scale}, 0));
        return p;
    }

    private void select(List<Element> els) {
        selection.clear();
        selection.addAll(els);
        selBox.setEmpty();
        for (Element e : els) selBox.union(e.l, e.t, e.r, e.b);
        selBox.inset(-10 / scale, -10 / scale);
        drawFrame(identity());
        notifySelection();
    }

    private Rect frameArea(float[] m) {
        Path q = new Path();
        q.addRect(selBox, Path.Direction.CW);
        q.transform(InkPaint.matrix(m));
        RectF b = new RectF();
        q.computeBounds(b, true);
        return toPhys(b.left, b.top, b.right, b.bottom, 40);
    }

    /** Dashed frame with a scale handle (bottom right) and a rotate handle (top right). */
    private void drawFrame(float[] m) {
        Paint frame = framePaint(), fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = framePaint();
        ring.setPathEffect(null);
        fill.setColor(Color.WHITE);
        float r = 15 / scale;
        temp(c -> {
            c.concat(InkPaint.matrix(m));
            c.drawRect(selBox, frame);
            c.drawRect(selBox.right - r, selBox.bottom - r, selBox.right + r, selBox.bottom + r, fill);
            c.drawRect(selBox.right - r, selBox.bottom - r, selBox.right + r, selBox.bottom + r, ring);
            c.drawCircle(selBox.right, selBox.top, r, fill);
            c.drawCircle(selBox.right, selBox.top, r, ring);
        });
        addFlush(frameArea(m));
    }

    /** 0 outside, 1 move, 2 scale, 3 rotate. */
    private int hitSelection(float x, float y) {
        float r = 48 / scale;
        if (Math.hypot(x - selBox.right, y - selBox.bottom) < r) return 2;
        if (Math.hypot(x - selBox.right, y - selBox.top) < r) return 3;
        return selBox.contains(x, y) ? 1 : 0;
    }

    private void dropSelection() {
        Rect d = frameArea(identity());
        clearSelectionState();
        restore(d);
        addFlush(d);
        inkSettle.union(d);
        notifySelection();
    }

    private void clearSelectionState() {
        selection.clear();
        selBox.setEmpty();
        dragBmp = null;
    }

    private void notifySelection() {
        if (host != null) post(host::onSelectionChanged);
    }

    private void dragTo(float x, float y, long now, boolean end) {
        if (dragBmp == null) {
            if (Math.hypot(x - downX, y - downY) * scale < 6) return;
            // Lift the selection off the page: a snapshot follows the pen, base shows the page without it.
            dragOrigin.set(toPhys(selBox.left, selBox.top, selBox.right, selBox.bottom, 4));
            if (dragOrigin.isEmpty()) return;
            dragBmp = Bitmap.createBitmap(dragOrigin.width(), dragOrigin.height(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(dragBmp);
            c.translate(-dragOrigin.left, -dragOrigin.top);
            c.concat(pageToPhys);
            InkPaint.draw(c, selection, session.lib, session.note, null);
            dragShown.set(frameArea(identity()));
            repaint(dragShown);
            notifySelection();
        }
        float cx = selBox.centerX(), cy = selBox.centerY();
        if (dragKind == 1) {
            dragM = new float[]{1, 0, 0, 1, x - downX, y - downY};
        } else if (dragKind == 2) {
            float w = selBox.width(), h = selBox.height();
            float s = ((x - selBox.left) * w + (y - selBox.top) * h) / (w * w + h * h);
            s = Math.max(0.08f, Math.min(12, s));
            dragM = new float[]{s, 0, 0, s, selBox.left * (1 - s), selBox.top * (1 - s)};
        } else {
            double a = Math.atan2(y - cy, x - cx) - Math.atan2(selBox.top - cy, selBox.right - cx);
            double q = Math.round(a / (Math.PI / 2)) * (Math.PI / 2);
            if (Math.abs(a - q) < 0.06) a = q;
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            dragM = new float[]{cos, sin, -sin, cos, cx - cos * cx + sin * cy, cy - sin * cx - cos * cy};
        }
        if (end) {
            finishDrag(true);
            return;
        }
        if (now - dragTime < 55) return;
        dragTime = now;
        restore(dragShown);
        addFlush(dragShown);
        Matrix m = new Matrix(physToPage);
        m.postConcat(InkPaint.matrix(dragM));
        m.postConcat(pageToPhys);
        Paint f = new Paint(Paint.FILTER_BITMAP_FLAG);
        for (Canvas c : canvases) {
            if (c == null) continue;
            c.save();
            c.clipRect(phys);
            clipCovers(c);
            c.concat(m);
            c.drawBitmap(dragBmp, dragOrigin.left, dragOrigin.top, f);
            c.restore();
        }
        drawFrame(dragM);
        dragShown.set(frameArea(dragM));
    }

    private void finishDrag(boolean keep) {
        if (dragBmp == null) return;
        dragBmp = null;
        act = Act.NONE;
        Rect d = new Rect(dragShown);
        d.union(frameArea(identity()));
        if (keep) d.union(frameArea(dragM));
        List<Element> now = new ArrayList<>(selection);
        if (keep) {
            now.clear();
            for (Element e : selection) now.add(e.transformed(dragM));
            session.commit(new Edit(new ArrayList<>(selection), now), false);
        }
        repaint(d);
        addFlush(d);
        eraseSettle.union(d);
        select(now);
    }

    // ---- API for the editor (UI thread) ----

    public List<Element> selection() {
        synchronized (lock) { return new ArrayList<>(selection); }
    }

    /** Selection frame in view coordinates, or null. */
    public RectF selectionFrame() {
        synchronized (lock) {
            if (selection.isEmpty() || act == Act.DRAG) return null;
            return new RectF(selBox.left * scale + tx, selBox.top * scale + ty, selBox.right * scale + tx, selBox.bottom * scale + ty);
        }
    }

    /** The next touch on the page reports the colour under it instead of writing. Null cancels. */
    public void pickColor(IntConsumer done) {
        clearSelection();
        synchronized (lock) { picker = done; }
    }

    private void pickAt(float x, float y) {
        IntConsumer p = picker;
        picker = null;
        if (p == null || base == null) return;
        // Anywhere on the screen, also in the other half.
        float[] q = {x, y};
        pageToPhys.mapPoints(q);
        Rect d = new Rect((int) q[0] - 3, (int) q[1] - 3, (int) q[0] + 4, (int) q[1] + 4);
        if (!d.intersect(0, 0, base.getWidth(), base.getHeight())) return;
        // The commonest colour nearby: an average would mix ink with paper.
        java.util.HashMap<Integer, Integer> n = new java.util.HashMap<>();
        int best = base.getPixel(d.centerX(), d.centerY()) | 0xFF000000, most = 0;
        for (int i = d.left; i < d.right; i++) for (int j = d.top; j < d.bottom; j++) {
            int c = base.getPixel(i, j) | 0xFF000000, k = n.merge(c, 1, Integer::sum);
            // Paper only wins when there is nothing else.
            if (c != Color.WHITE && k > most) {
                most = k;
                best = c;
            }
        }
        int color = best;
        post(() -> p.accept(color));
    }

    public RectF toView(RectF page) {
        synchronized (lock) { return new RectF(page.left * scale + tx, page.top * scale + ty, page.right * scale + tx, page.bottom * scale + ty); }
    }

    public void clearSelection() {
        synchronized (lock) {
            if (selection.isEmpty() || !ready) return;
            flush.setEmpty();
            dropSelection();
            show(flush, FAST);
            settleLater();
        }
    }

    /** Applies an edit made by the UI and optionally selects the new elements. */
    public void commit(Edit e, boolean selectAdded) {
        synchronized (lock) {
            if (session == null) return;
            // An edit prepared for the other half must never end up in this note.
            for (Element x : e.removed) if (!session.els.contains(x)) {
                Trail.add("edit for another page refused");
                return;
            }
            clearSelection();
            session.commit(e, false);
            showEdit(e);
            if (selectAdded && !e.added.isEmpty()) {
                if (mode != Mode.TEXT) mode = Mode.LASSO;
                flush.setEmpty();
                select(e.added);
                show(flush, FAST);
            }
        }
        if (host != null) post(host::onInkChanged);
    }

    private void showEdit(Edit e) {
        if (!ready) return;
        Rect d = new Rect();
        for (Element x : e.removed) d.union(toPhys(x));
        for (Element x : e.added) d.union(toPhys(x));
        repaint(d);
        show(d, FAST);
        (e.removed.isEmpty() ? inkSettle : eraseSettle).union(d);
        settleLater();
    }

    public void undo(boolean redo) {
        synchronized (lock) {
            if (session == null || act != Act.NONE) return;
            clearSelection();
            Edit e = redo ? session.redo() : session.undo();
            if (e != null) showEdit(e);
        }
        if (host != null) post(host::onInkChanged);
    }

    /** Repaints everything, e.g. after a layer or template change. */
    public void refresh(boolean deep) {
        synchronized (lock) {
            if (!ready || session == null) return;
            clearSelectionState();
            renderAll(deep ? DEEP : CLEAN);
        }
        notifySelection();
    }

    // ---- ghosting ----

    private void settleLater() {
        removeCallbacks(settle);
        postDelayed(settle, quickSettle ? 90 : 650);
    }

    /**
     * Fast modes leave grey residue and cannot show colour. Once the pen rests, written areas get a clean pass
     * without flashing, and erased areas a full-waveform pass that removes the ghost completely.
     */
    private final Runnable settle = this::settleNow;

    private void settleNow() {
        synchronized (lock) {
            // Behind a dialog it waits until the dialog is gone.
            if (act != Act.NONE || !ready || !hasWindowFocus()) return;
            // Elsewhere the tablet decides about waveforms by itself, and showing the same again would only cost time.
            if (panel.direct()) {
                if (!inkSettle.isEmpty() && !eraseSettle.contains(inkSettle)) show(inkSettle, CLEAN);
                show(eraseSettle, deepCleanAfterErase ? DEEP : CLEAN);
            }
            inkSettle.setEmpty();
            eraseSettle.setEmpty();
            quickSettle = false;
        }
    }

    // ---- fingers ----

    private float gx, gy, gSpan, gScale, gTx, gTy, g0x, g0y;
    private int gMax;
    private long gTime, gShown, gLastTap;
    private boolean gActive, gMoved;
    /** The finger is on the other half. It changes over once it is clear that it is no palm. */
    private boolean gOther;

    /** What was written so far belongs to a gesture. */
    @Override
    public void onPenRevoked(MotionEvent e) {
        cancelContact();
        gActive = session != null && ready;
        gMax = 2;
        gTime = e.getDownTime();
        gMoved = false;
        g0x = e.getX();
        g0y = e.getY();
        lastPen = 0;
        anchor(e);
    }

    @Override
    public boolean onFingers(MotionEvent e) {
        long now = SystemClock.uptimeMillis();
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            // A palm lands just before, during or just after writing.
            gActive = now - lastPen > 500 && session != null && ready;
            gMax = 1;
            gTime = now;
            gMoved = false;
            g0x = e.getX();
            g0y = e.getY();
            synchronized (lock) { gOther = gActive && picker == null && other != null && other.session != null && other.box.contains((int) g0x, (int) g0y); }
            anchor(e);
            return true;
        }
        if (!gActive) return true;
        if (now - lastPen < 200 || a == MotionEvent.ACTION_CANCEL) {
            gActive = false;
            if (gMoved) applyZoom();
            return true;
        }
        if (gOther) {
            if (a == MotionEvent.ACTION_MOVE && Math.hypot(e.getX() - g0x, e.getY() - g0y) < 24) return true;
            gOther = false;
            synchronized (lock) {
                if (other == null || act != Act.NONE) return true;
                flush.setEmpty();
                changePane();
                show(flush, FAST);
                settleLater();
            }
            // At once: the gesture that follows is meant for this half.
            if (host != null) host.onPaneChanged();
            anchor(e);
        }
        if (a == MotionEvent.ACTION_POINTER_DOWN || a == MotionEvent.ACTION_POINTER_UP) {
            gMax = Math.max(gMax, e.getPointerCount());
            anchor(e);
            return true;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            float[] f = focus(e, -1);
            boolean pinch = e.getPointerCount() == 2;
            if (!gMoved && Math.hypot(f[0] - gx, f[1] - gy) < 24 && (!pinch || Math.abs(f[2] - gSpan) < 40)) return true;
            if (!pinch && !(gMax == 1 && isZoomed())) return true;
            // A page no wider than its half only moves up and down; sideways still turns it.
            if (!pinch && !gMoved && session.page.w * scale <= box.width() + 1 && Math.abs(f[0] - gx) > Math.abs(f[1] - gy)) return true;
            if (!gMoved) clearSelection();
            gMoved = true;
            synchronized (lock) {
                float s = pinch ? gScale * f[2] / Math.max(1, gSpan) : gScale;
                s = Math.max(fit, Math.min(fit * 6, s));
                float k = s / gScale;
                tx = f[0] - (gx - gTx) * k;
                ty = f[1] - (gy - gTy) * k;
                if (now - gShown > 90) {
                    gShown = now;
                    preview(s);
                }
                scale = s;
            }
            return true;
        }
        if (a == MotionEvent.ACTION_UP) {
            gActive = false;
            if (gMoved) {
                applyZoom();
                return true;
            }
            float dx = e.getX() - g0x, dy = e.getY() - g0y;
            boolean still = Math.hypot(dx, dy) < 30 && now - gTime < 260;
            if (gMax >= 2) {
                if (now - gTime < 350 && host != null) host.onTapGesture(gMax > 2);
            } else if (still && picker != null) {
                pickAt((g0x - tx) / scale, (g0y - ty) / scale);
            } else if (still && (tapSound((g0x - tx) / scale, (g0y - ty) / scale) || tapText((g0x - tx) / scale, (g0y - ty) / scale))) {
                gLastTap = 0;
            } else if (still) {
                if (now - gLastTap < 350 && isZoomed()) {
                    synchronized (lock) {
                        scale = fit;
                        applyZoom();
                    }
                }
                gLastTap = now;
            } else if (fingerTurn && Math.abs(dx) > 220 && Math.abs(dx) > 2 * Math.abs(dy) && now - gTime < 900 && host != null) {
                host.onSwipe(dx < 0 ? 1 : -1);
            }
        }
        return true;
    }

    private boolean tapSound(float x, float y) {
        SoundEl s;
        synchronized (lock) { s = selection.isEmpty() && session != null ? soundAt(x, y) : null; }
        if (s == null || host == null) return false;
        host.onSound(s);
        return true;
    }

    private float[] focus(MotionEvent e, int skip) {
        float x = 0, y = 0;
        int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == skip) continue;
            x += e.getX(i);
            y += e.getY(i);
            n++;
        }
        float span = e.getPointerCount() == 2 && skip < 0 ? (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) : 0;
        return new float[]{x / n, y / n, span};
    }

    private void anchor(MotionEvent e) {
        float[] f = focus(e, e.getActionMasked() == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1);
        gx = f[0];
        gy = f[1];
        gSpan = f[2];
        gScale = scale;
        gTx = tx;
        gTy = ty;
    }

    /** Cheap zoom preview: the last sharp rendering, stretched. */
    private void preview(float s) {
        Matrix m = new Matrix(physToPage);
        m.postScale(s, s);
        m.postTranslate(tx, ty);
        m.postConcat(viewToPhys);
        for (Canvas c : canvases) {
            if (c == null) continue;
            c.save();
            c.clipRect(phys);
            c.drawColor(Color.WHITE, PorterDuff.Mode.SRC);
            // Only what belongs to this page.
            c.concat(m);
            c.clipRect(phys);
            c.drawBitmap(base, 0, 0, null);
            c.restore();
        }
        drawCovers(null);
        panel.refresh(other == null ? null : new Rect(phys), FAST);
    }

    private void applyZoom() {
        synchronized (lock) {
            if (scale < fit * 1.05f) scale = fit;
            updateMatrix();
            renderAll(CLEAN);
        }
    }

    // ---- helpers ----

    private static float[] identity() { return new float[]{1, 0, 0, 1, 0, 0}; }

    private static List<Element> one(Element e) {
        List<Element> l = new ArrayList<>(1);
        l.add(e);
        return l;
    }
}
