package com.inkdesk.note.ink;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import com.inkdesk.note.Trail;

/**
 * The part that differs between tablets: where the pen comes from and how a changed area reaches the screen.
 * Everything else (ink, erasing, lasso, pages) is in InkView and the same everywhere.
 */
interface Panel {
    /** How an area is shown. Only panels that can choose a waveform care. */
    int FAST = 1029, FAST_ERASE = 1030, CLEAN = 1156, DEEP = 1028;

    View view();

    /** Guards the canvases; held while pen samples are handed over. */
    Object lock();

    /** Shows an area of the canvases, or everything (null). */
    void refresh(Rect area, int mode);

    /** Stops whatever draws or sends pen samples, before the buffer goes away. Not called under the lock. */
    void halt();

    /** True if refreshes go straight to an e-paper panel: they then cover windows above the page, and fast ones show only black and white. */
    boolean direct();

    /** One-finger touches write as well (tablets whose pen counts as a finger). */
    void setFingerInk(boolean on);

    /** Pen samples in screen-buffer pixels, evenly spaced in time. */
    final class Pen {
        static final int DOWN = 1, MOVE = 2, UP = 3;
        int n;
        int[] act = new int[64];
        float[] x = new float[64], y = new float[64], pressure = new float[64];
        boolean[] tail = new boolean[64], outside = new boolean[64];
        /** What has to be shown afterwards. */
        final Rect flush = new Rect();
        int mode;

        void clear() { n = 0; }

        /** pressure: 0..4096. tail: the eraser end or the side button. */
        void add(int a, float px, float py, float p, boolean isTail, boolean out) {
            if (n == act.length) {
                int m = n * 2;
                act = java.util.Arrays.copyOf(act, m);
                x = java.util.Arrays.copyOf(x, m);
                y = java.util.Arrays.copyOf(y, m);
                pressure = java.util.Arrays.copyOf(pressure, m);
                tail = java.util.Arrays.copyOf(tail, m);
                outside = java.util.Arrays.copyOf(outside, m);
            }
            act[n] = a;
            x[n] = px;
            y[n] = py;
            pressure[n] = p;
            tail[n] = isTail;
            outside[n++] = out;
        }
    }

    /** The page, as the panel sees it. */
    interface Owner {
        void onSurfaceCreated();
        /** A new buffer is about to be there; refreshes are allowed again. */
        void onSurfaceOpening();
        void onSurfaceReady(int viewW, int viewH, int physW, int physH, int rotation, Canvas[] canvases);
        /** The buffer goes away: returns once nobody uses it. */
        void onSurfaceLeaving(boolean resized);
        /** Draws the page as it is into the first canvas. False if there is none yet. */
        boolean drawPage();
        /** Handles samples (under the lock). True if pen.flush has to be shown. */
        boolean onPen(Pen p);
        /** The pen is close or touching: fingers are a palm now. */
        void onPenNear();
        /** The samples so far were the start of a two-finger gesture. */
        void onPenRevoked(MotionEvent e);
        boolean onFingers(MotionEvent e);
        void onFocus(boolean focus);
        /** Whether a refresh may go out now. */
        boolean mayShow(int mode);
    }

    /** Picks the panel for this tablet. */
    final class Chooser {
        private Chooser() {}

        /** What is in use: "vendor" or "standard". */
        static volatile String used = "";

        static Panel create(Context c, Owner o, boolean standard) {
            if (!standard) {
                try {
                    Class.forName("com.xrz.NoteView");
                    Panel p = Vendor.create(c, o);
                    used = "vendor";
                    return p;
                } catch (ClassNotFoundException e) {
                    Log.i("Mohen", "no vendor ink on this tablet");
                } catch (Throwable t) {
                    // A firmware with another version of the vendor code must still be able to open notes.
                    Log.e("Mohen", "vendor ink unusable", t);
                    Trail.add("vendor ink unusable: " + t);
                }
            }
            used = "standard";
            return new StandardPanel(c, o);
        }
    }

    /** Apart, so that VendorPanel is only loaded where its parent class exists. */
    final class Vendor {
        private Vendor() {}
        static Panel create(Context c, Owner o) throws Exception { return new VendorPanel(c, o); }
    }
}
