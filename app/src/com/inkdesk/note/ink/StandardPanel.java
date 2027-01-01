package com.inkdesk.note.ink;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

/**
 * Any other Android tablet, with nothing but public interfaces: unbuffered pen events, every sample of the digitizer,
 * and only the changed area is sent to the screen, from a thread of its own.
 */
final class StandardPanel extends SurfaceView implements SurfaceHolder.Callback, Panel {
    private static final String TAG = "Mohen";
    /** The strokes were tuned for samples this far apart. */
    private static final float STEP_MS = 2.8f;
    private static final float FULL = 4096, FLAT = 1250;

    private final Owner owner;
    private final Object lock = new Object();
    private final Paint copy = new Paint();
    private final Canvas[] canvases = new Canvas[1];
    private Bitmap front;

    private HandlerThread thread;
    private Handler out;
    /** Held while the surface is being drawn on, so that it cannot go away meanwhile. */
    private final Object surface = new Object();
    private boolean open;
    private final Rect dirty = new Rect();
    private boolean posted;

    private boolean fingerInk;
    private final Pen pen = new Pen();
    private int penId = -1;
    private boolean tail, flat, finger;
    private float maxPressure = 1, ax, ay, ap, bx, by, bp, startX, startY;
    private long at, bt;
    private float carry;

    // How long after touching the ink was handed to the screen, for the contact going on.
    private volatile long newest;
    private int shown;
    private long lateSum, lateMax;

    StandardPanel(Context c, Owner owner) {
        super(c);
        this.owner = owner;
        copy.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
        getHolder().setFormat(PixelFormat.RGBX_8888);
        getHolder().addCallback(this);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
    }

    @Override public View view() { return this; }
    @Override public Object lock() { return lock; }
    @Override public boolean direct() { return false; }
    @Override public void setFingerInk(boolean on) { fingerInk = on; }
    @Override public void halt() {}

    // ---- surface ----

    @Override
    public void surfaceCreated(SurfaceHolder h) {
        owner.onSurfaceCreated();
        thread = new HandlerThread("ink-out", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        out = new Handler(thread.getLooper());
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int format, int w, int hh) {
        if (w <= 0 || hh <= 0) return;
        boolean sized = front != null && (front.getWidth() != w || front.getHeight() != hh);
        if (sized) owner.onSurfaceLeaving(true);
        synchronized (lock) {
            if (front == null || sized) {
                front = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888);
                front.eraseColor(0xFFFFFFFF);
                canvases[0] = new Canvas(front);
            }
        }
        synchronized (surface) { open = true; }
        owner.onSurfaceOpening();
        synchronized (lock) { owner.onSurfaceReady(w, hh, w, hh, 0, canvases.clone()); }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        owner.onSurfaceLeaving(false);
        penId = -1;
        synchronized (surface) { open = false; }
        if (thread != null) thread.quitSafely();
        thread = null;
        synchronized (dirty) {
            out = null;
            posted = false;
            dirty.setEmpty();
        }
    }

    @Override
    public void refresh(Rect d, int mode) {
        if (!owner.mayShow(mode)) return;
        synchronized (dirty) {
            if (out == null || front == null) return;
            if (d == null) dirty.set(0, 0, front.getWidth(), front.getHeight());
            else dirty.union(d);
            // While the screen is busy, further changes join the next picture instead of queueing up.
            if (!posted) posted = out.post(this::send);
        }
    }

    private void send() {
        Rect r;
        synchronized (dirty) {
            r = new Rect(dirty);
            dirty.setEmpty();
            posted = false;
        }
        long event = newest;
        synchronized (surface) {
            if (!open || r.isEmpty()) return;
            Canvas c = getHolder().lockCanvas(r); // may enlarge r
            if (c == null) return;
            try {
                synchronized (lock) { c.drawBitmap(front, r, r, copy); }
            } finally {
                getHolder().unlockCanvasAndPost(c);
            }
        }
        if (event != 0) {
            long late = SystemClock.uptimeMillis() - event;
            shown++;
            lateSum += late;
            lateMax = Math.max(lateMax, late);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        owner.onFocus(focus);
    }

    // ---- pen ----

    private static boolean isPen(int tool) { return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER || tool == MotionEvent.TOOL_TYPE_MOUSE; }

    /** Whether any input device of this tablet is a pen. */
    static boolean hasPen() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && d.supportsSource(InputDevice.SOURCE_STYLUS)) return true;
        }
        return false;
    }

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        if (isPen(e.getToolType(0)) && e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) owner.onPenNear();
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked(), i = e.getActionIndex();
        if (penId < 0) {
            if (a != MotionEvent.ACTION_DOWN && a != MotionEvent.ACTION_POINTER_DOWN) return owner.onFingers(e);
            boolean real = isPen(e.getToolType(i));
            if (!real && !(fingerInk && a == MotionEvent.ACTION_DOWN)) return owner.onFingers(e);
            begin(e, i, real);
            return true;
        }
        if (!finger) owner.onPenNear();
        int k = e.findPointerIndex(penId);
        if (a == MotionEvent.ACTION_CANCEL || k < 0) {
            end();
        } else if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) && i == k) {
            // Lifting reports no or odd pressure, so only the place counts.
            sample(e.getX(k), e.getY(k), bp, e.getEventTime());
            end();
        } else if (a == MotionEvent.ACTION_POINTER_DOWN && finger && e.getPointerCount() == 2
                && (e.getEventTime() - e.getDownTime() < 250 || Math.hypot(bx - startX, by - startY) < 30)) {
            // Two fingers zoom, scroll and undo.
            penId = -1;
            synchronized (lock) { owner.onPenRevoked(e); }
        } else if (a == MotionEvent.ACTION_MOVE) {
            pen.clear();
            for (int h = 0; h < e.getHistorySize(); h++) sample(e.getHistoricalX(k, h), e.getHistoricalY(k, h), force(e.getHistoricalPressure(k, h)), e.getHistoricalEventTime(h));
            sample(e.getX(k), e.getY(k), force(e.getPressure(k)), e.getEventTime());
            hand();
        }
        return true;
    }

    private void begin(MotionEvent e, int i, boolean real) {
        requestUnbufferedDispatch(e);
        penId = e.getPointerId(i);
        finger = !real;
        tail = e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER
                || real && (e.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0;
        InputDevice d = e.getDevice();
        InputDevice.MotionRange r = d == null ? null : d.getMotionRange(MotionEvent.AXIS_PRESSURE, e.getSource());
        maxPressure = r != null && r.getMax() > 0 ? r.getMax() : 1;
        // No pen starts at full force; whoever says so cannot measure it.
        flat = finger || e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE || e.getPressure(i) >= maxPressure;
        if (real) owner.onPenNear();
        shown = 0;
        lateSum = lateMax = 0;
        ax = bx = startX = e.getX(i);
        ay = by = startY = e.getY(i);
        ap = bp = force(e.getPressure(i));
        at = bt = e.getEventTime();
        carry = 0;
        newest = at;
        pen.clear();
        put(Pen.DOWN, ax, ay, ap);
        hand();
    }

    private float force(float p) { return flat ? FLAT : Math.max(0, Math.min(1, p / maxPressure)) * FULL; }

    private void end() {
        // The curve stops half a sample early.
        put(Pen.MOVE, bx, by, bp);
        put(Pen.UP, bx, by, bp);
        penId = -1;
        hand();
        newest = 0;
        if (shown > 0) Log.i(TAG, String.format("pen to screen: %d pictures, %.1f ms on average, longest %d ms", shown, lateSum / (float) shown, lateMax));
    }

    /** A new sample b: draws the curve from the middle of (a', a) to the middle of (a, b), in even steps of time. */
    private void sample(float x, float y, float p, long t) {
        if (t < bt || t == bt && x == bx && y == by) return;
        float x0 = (ax + bx) / 2, y0 = (ay + by) / 2, p0 = (ap + bp) / 2, x1 = (bx + x) / 2, y1 = (by + y) / 2, p1 = (bp + p) / 2;
        float ms = Math.max(0.1f, Math.min(60, (t - at) / 2f));
        for (float s = STEP_MS - carry; s <= ms; s += STEP_MS) {
            float u = s / ms, v = 1 - u;
            put(Pen.MOVE, v * v * x0 + 2 * v * u * bx + u * u * x1, v * v * y0 + 2 * v * u * by + u * u * y1, v * v * p0 + 2 * v * u * bp + u * u * p1);
        }
        carry = (carry + ms) % STEP_MS;
        ax = bx;
        ay = by;
        ap = bp;
        at = bt;
        bx = x;
        by = y;
        bp = p;
        bt = t;
        newest = t;
    }

    private void put(int act, float x, float y, float p) { pen.add(act, x, y, p, tail, x < 0 || y < 0 || x >= getWidth() || y >= getHeight()); }

    private void hand() {
        if (pen.n == 0) return;
        synchronized (lock) { if (owner.onPen(pen)) refresh(pen.flush, pen.mode); }
        pen.clear();
    }
}
