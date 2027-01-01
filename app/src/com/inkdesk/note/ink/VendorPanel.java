package com.inkdesk.note.ink;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import com.inkdesk.note.InkTrace;
import com.inkdesk.note.Trail;
import com.xrz.FlushInfo;
import com.xrz.NoteView;
import com.xrz.PenPoint;

import java.lang.reflect.Field;
import java.util.LinkedList;

/**
 * Tablets with the xrz handwriting service (tested on a Bigme inkNote Color+): pen samples come straight
 * from the service and refreshes go straight to the panel. Pen samples arrive on the vendor's overlay thread, which
 * holds the lock while calling onDraw.
 */
final class VendorPanel extends NoteView implements Panel {
    private static final String TAG = "Mohen";
    private final Owner owner;
    private final Object lock;
    private final Pen pen = new Pen();

    VendorPanel(Context c, Owner owner) throws NoSuchFieldException, IllegalAccessException {
        super(c);
        this.owner = owner;
        lock = field("mCommitLock").get(this);
        // Better to find out now than in the middle of a stroke.
        for (String f : new String[]{"mNoteCanvasArray", "mLastUpdateBgTime", "mStopThread", "mOverlayThread", "mDrawThread"}) field(f);
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field f = NoteView.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Override public View view() { return this; }
    @Override public Object lock() { return lock; }
    @Override public boolean direct() { return true; }
    @Override public void setFingerInk(boolean on) {}
    @Override public void refresh(Rect d, int mode) { inValidateNoteView(new FlushInfo(d == null ? null : new Rect(d), false, d == null, mode)); }

    @Override
    public void inValidateNoteView(FlushInfo info) {
        if (!owner.mayShow(info == null ? 0 : info.mFlushMode)) return;
        long t = android.os.SystemClock.uptimeMillis();
        super.inValidateNoteView(info);
        t = android.os.SystemClock.uptimeMillis() - t;
        if (t > 200) InkTrace.add("refresh waited " + t + " ms"); // the vendor code waits for the one before
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        owner.onFocus(focus);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        owner.onSurfaceCreated();
    }

    // The vendor view frees its display buffer right after these two hooks. It must not go while the panel is
    // still being driven from it, so the owner waits until all is quiet.

    @Override
    public void onRestart() {
        owner.onSurfaceLeaving(true);
        super.onRestart();
        // onViewChanged, which follows once the new buffer exists, allows drawing again.
    }

    @Override
    public void onDestroy() {
        owner.onSurfaceLeaving(false);
        super.onDestroy();
    }

    /** The vendor code gives its threads 100 ms to stop and then frees the buffer even if they are still busy. */
    @Override
    public void halt() {
        try {
            field("mStopThread").setBoolean(this, true);
            for (String name : new String[]{"mOverlayThread", "mDrawThread"}) {
                Field f = field(name);
                Thread t = (Thread) f.get(this);
                if (t == null) continue;
                t.interrupt();
                t.join(2000);
                if (t.isAlive()) Trail.add(name + " did not stop");
                else f.set(this, null); // a finished thread cannot be started again, so the vendor code must make a new one
            }
        } catch (ReflectiveOperationException e) {
            Log.e(TAG, "vendor NoteView changed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    protected void onViewChanged(Rect layout, Rect phy, boolean rotationChanged, boolean isRestart) {
        owner.onSurfaceOpening();
        super.onViewChanged(layout, phy, rotationChanged, isRestart);
        synchronized (lock) {
            Canvas[] c;
            try {
                c = (Canvas[]) field("mNoteCanvasArray").get(this);
                // The vendor view drops pen input for 1 s after a background update; ours is static.
                field("mLastUpdateBgTime").setLong(this, 0);
            } catch (ReflectiveOperationException e) {
                Log.e(TAG, "vendor NoteView changed", e);
                return;
            }
            owner.onSurfaceReady(layout.width(), layout.height(), phy.width(), phy.height(), getAbsoluteRotation(), c);
        }
    }

    @Override
    public void onDrawForeground(Bitmap ignored) {
        if (!owner.drawPage()) super.onDrawForeground((Bitmap) null);
    }

    @Override
    public int onInputTouch(int eventType, int x, int y, int pressure, int toolType) {
        if (toolType == 2) return 0; // fingers are handled by onTouchEvent
        owner.onPenNear();
        return super.onInputTouch(eventType, x, y, pressure, toolType);
    }

    @Override
    public FlushInfo onDraw(Canvas[] vendorCanvases, LinkedList<PenPoint> points) {
        pen.clear();
        for (PenPoint p : points) pen.add(p.getEventType(), p.getX(), p.getY(), p.getPressure(), p.getToolType() == 1, p.isOutside());
        return owner.onPen(pen) ? new FlushInfo(new Rect(pen.flush), false, false, pen.mode) : null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) { return e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER || owner.onFingers(e); }
}
