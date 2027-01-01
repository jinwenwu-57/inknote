package com.inkdesk.note.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import com.inkdesk.note.Prefs;
import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.ink.StrokeBuilder;
import com.inkdesk.note.model.Stroke;

/** A toolbar slot: a real stroke of that pen in its colour and width. */
final class PenChip extends View {
    private Prefs.Pen pen;
    private Stroke sample;

    PenChip(Context c, Prefs.Pen pen) {
        super(c);
        this.pen = pen;
        setContentDescription(com.inkdesk.note.T.s(Prefs.TOOL_NAMES[pen.tool]));
    }

    void update() {
        sample = null;
        invalidate();
    }

    static Stroke sample(Prefs.Pen pen, float w, float h) {
        float width = Math.min(pen.width, h * 0.42f);
        StrokeBuilder b = new StrokeBuilder(pen.tool, pen.color, width, 1);
        int n = Math.max(24, (int) (w / 3));
        for (int i = 0; i <= n; i++) {
            float u = i / (float) n;
            float press = u < 0.15f ? 600 + 9000 * u : u < 0.6f ? 1950 - 1400 * (u - 0.15f) : 1320 + 1500 * (u - 0.6f);
            b.add(w * (0.14f + 0.72f * u), h * (0.5f - 0.22f * (float) Math.sin(u * 2 * Math.PI)), press, i * 3f);
        }
        return b.finish();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (sample == null) sample = sample(pen, getWidth(), getHeight());
        InkPaint.draw(c, sample);
        if (isSelected()) {
            Paint p = new Paint();
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.STROKE);
            float w = getWidth() / 26f;
            p.setStrokeWidth(w);
            c.drawRect(w, w, getWidth() - w, getHeight() - w, p);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) { sample = null; }
}
