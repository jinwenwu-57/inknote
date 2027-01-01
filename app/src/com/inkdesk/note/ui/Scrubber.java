package com.inkdesk.note.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import com.inkdesk.note.T;
import com.inkdesk.note.rec.Recording;

import java.util.List;

/** The position in a recording: drag or tap to go anywhere. Small marks show where something was written. */
final class Scrubber extends View {
    interface Listener {
        /** done = the finger or pen has been lifted. */
        void moved(long ms, boolean done);
    }

    private final Listener listener;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float u;
    private long length = 1, at, shown;
    private long[] marks = {};
    private boolean dragging;

    Scrubber(Context c, Listener l) {
        super(c);
        listener = l;
        u = Ui.px(c, 100) / 100f;
        line.setColor(Color.BLACK);
        fill.setColor(Color.WHITE);
        setContentDescription(T.s("播放进度"));
    }

    boolean dragging() { return dragging; }

    void length(long ms) {
        if (length == Math.max(1, ms)) return;
        length = Math.max(1, ms);
        invalidate();
    }

    void marks(List<Recording.Spot> spots) {
        marks = new long[spots.size()];
        for (int i = 0; i < marks.length; i++) marks[i] = spots.get(i).t;
        invalidate();
    }

    void at(long ms) {
        if (dragging || at == ms) return;
        at = ms;
        invalidate();
    }

    private float edge() { return 26 * u; }
    private float x(long ms) { return edge() + (getWidth() - 2 * edge()) * Math.min(1, ms / (float) length); }

    @Override
    protected void onDraw(Canvas c) {
        float y = getHeight() * 0.56f, x = x(at);
        line.setStyle(Paint.Style.FILL);
        for (long m : marks) c.drawRect(x(m) - 1.5f * u, y - 30 * u, x(m) + 1.5f * u, y - 12 * u, line);
        c.drawRect(edge(), y - 1.5f * u, getWidth() - edge(), y + 1.5f * u, line);
        c.drawRect(edge(), y - 4 * u, x, y + 4 * u, line);
        c.drawCircle(x, y, 17 * u, fill);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(4 * u);
        c.drawCircle(x, y, 15 * u, line);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            dragging = true;
            shown = 0;
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (!dragging) return true;
        if (a == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            listener.moved(at, true);
            return true;
        }
        long to = time(e.getX());
        boolean done = a == MotionEvent.ACTION_UP;
        long now = SystemClock.uptimeMillis();
        // E-paper cannot follow every movement; a picture now and then is enough.
        if (done || now - shown > 140) {
            shown = now;
            at = to;
            invalidate();
            if (done) dragging = false;
            listener.moved(at, done);
        }
        return true;
    }

    /** The time at a place; close to a mark it is the mark. */
    private long time(float px) {
        float w = Math.max(1, getWidth() - 2 * edge());
        long t = (long) (length * Math.max(0, Math.min(1, (px - edge()) / w)));
        long best = t;
        float near = 12 * u;
        for (long m : marks) {
            float d = Math.abs(x(m) - px);
            if (d < near) {
                near = d;
                best = m;
            }
        }
        return best;
    }
}
