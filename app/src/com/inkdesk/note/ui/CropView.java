package com.inkdesk.note.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Drag the corners or edges to crop. */
final class CropView extends View {
    private final Bitmap bmp;
    /** Crop in bitmap pixels. */
    final RectF crop;
    private final RectF shown = new RectF();
    private int grab;
    private float lx, ly;

    CropView(Context c, Bitmap b, RectF start) {
        super(c);
        bmp = b;
        crop = start;
    }

    private float scale() { return shown.width() / bmp.getWidth(); }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float m = 40, s = Math.min((w - 2 * m) / bmp.getWidth(), (h - 2 * m) / bmp.getHeight());
        float bw = bmp.getWidth() * s, bh = bmp.getHeight() * s;
        shown.set((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2);
    }

    private RectF frame() {
        float s = scale();
        return new RectF(shown.left + crop.left * s, shown.top + crop.top * s, shown.left + crop.right * s, shown.top + crop.bottom * s);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawBitmap(bmp, null, shown, new Paint(Paint.FILTER_BITMAP_FLAG));
        RectF f = frame();
        c.save();
        c.clipOutRect(f);
        c.drawColor(0xC0FFFFFF);
        c.restore();
        Paint p = new Paint();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4);
        c.drawRect(f, p);
        p.setStyle(Paint.Style.FILL);
        for (float x : new float[]{f.left, f.right}) for (float y : new float[]{f.top, f.bottom}) c.drawRect(x - 16, y - 16, x + 16, y + 16, p);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            getParent().requestDisallowInterceptTouchEvent(true);
            RectF f = frame();
            float r = 60;
            grab = 0;
            if (y > f.top - r && y < f.bottom + r) grab |= Math.abs(x - f.left) < r ? 1 : Math.abs(x - f.right) < r ? 2 : 0;
            if (x > f.left - r && x < f.right + r) grab |= Math.abs(y - f.top) < r ? 4 : Math.abs(y - f.bottom) < r ? 8 : 0;
            if (grab == 0 && f.contains(x, y)) grab = 16;
        } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dx = (x - lx) / scale(), dy = (y - ly) / scale(), min = 20;
            if (grab == 16) {
                dx = Math.max(-crop.left, Math.min(bmp.getWidth() - crop.right, dx));
                dy = Math.max(-crop.top, Math.min(bmp.getHeight() - crop.bottom, dy));
                crop.offset(dx, dy);
            }
            if ((grab & 1) != 0) crop.left = Math.max(0, Math.min(crop.right - min, crop.left + dx));
            if ((grab & 2) != 0) crop.right = Math.min(bmp.getWidth(), Math.max(crop.left + min, crop.right + dx));
            if ((grab & 4) != 0) crop.top = Math.max(0, Math.min(crop.bottom - min, crop.top + dy));
            if ((grab & 8) != 0) crop.bottom = Math.min(bmp.getHeight(), Math.max(crop.top + min, crop.bottom + dy));
            invalidate();
        }
        lx = x;
        ly = y;
        return true;
    }
}
