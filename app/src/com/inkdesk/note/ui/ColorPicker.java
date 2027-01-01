package com.inkdesk.note.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;

import java.util.List;
import java.util.function.IntConsumer;

/** Colour field, hue bar, recent colours, hex code, and picking from the page. Opacity is chosen elsewhere. */
final class ColorPicker {
    /** Lets the user touch a colour on the page; the dialogs have to get out of the way first. */
    interface Eyedropper { void pick(IntConsumer done); }

    private ColorPicker() {}

    /** beforeEyedropper closes whatever dialog opened this one. */
    static void show(Context c, int start, Eyedropper eye, Runnable beforeEyedropper, IntConsumer done) {
        LinearLayout box = Ui.column(c);
        int pad = Ui.dp(c, 16);
        box.setPadding(pad, pad, pad, 0);
        TextView now = Ui.text(c, "", 16);
        View swatch = new View(c);
        int[] color = {start | 0xFF000000};
        Field field = new Field(c, color[0]);
        Runnable update = () -> {
            swatch.setBackground(Ui.box(c, color[0], 0.7f, 6));
            now.setText(String.format("#%06X", color[0] & 0xFFFFFF));
        };
        field.changed = k -> {
            color[0] = k;
            update.run();
        };
        LinearLayout head = Ui.row(c);
        head.addView(swatch, Ui.lp(Ui.dp(c, 90), Ui.dp(c, 40), 0, Ui.dp(c, 4)));
        head.addView(now, Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 8)));
        head.addView(Ui.button(c, T.s("输入色号"), v -> Ui.input(c, T.s("颜色（六位十六进制，如 1238C8）"), String.format("%06X", color[0] & 0xFFFFFF), false, s -> {
            if (!s.matches("#?[0-9A-Fa-f]{6}")) {
                Ui.toast(c, T.s("颜色格式不对，应为六位，例如 1238C8"));
                return;
            }
            color[0] = 0xFF000000 | Integer.parseInt(s.replace("#", ""), 16);
            field.set(color[0]);
            update.run();
        })), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(c, 4)));
        box.addView(head);
        box.addView(field, new LinearLayout.LayoutParams(Ui.FILL, Ui.dp(c, 330)));
        List<Integer> recent = Prefs.recentColors(c);
        if (!recent.isEmpty()) {
            box.addView(Ui.text(c, T.s("最近用过"), 13));
            LinearLayout row = Ui.row(c);
            for (int i = 0; i < 10; i++) {
                View v = new View(c);
                if (i < recent.size()) {
                    int k = recent.get(i);
                    v.setBackground(Ui.box(c, k, 0.7f, 6));
                    v.setOnClickListener(x -> {
                        color[0] = k;
                        field.set(k);
                        update.run();
                    });
                }
                row.addView(v, Ui.lp(0, Ui.dp(c, 36), 1, Ui.dp(c, 3)));
            }
            box.addView(row);
        }
        update.run();
        AlertDialog.Builder b = new AlertDialog.Builder(c).setTitle(T.s("选择颜色")).setView(box).setNegativeButton(T.s("取消"), null)
                .setPositiveButton(T.s("使用"), (d, i) -> {
                    Prefs.addRecentColor(c, color[0]);
                    done.accept(color[0]);
                });
        if (eye != null) b.setNeutralButton(T.s("从页面吸取"), (d, i) -> {
            if (beforeEyedropper != null) beforeEyedropper.run();
            eye.pick(k -> {
                Prefs.addRecentColor(c, k);
                done.accept(k);
            });
        });
        b.show();
    }

    /** Saturation-brightness square above a hue bar. */
    private static final class Field extends View {
        private static final int N = 64;
        IntConsumer changed;
        private final float[] hsv = new float[3];
        private final Bitmap square = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888), hues = Bitmap.createBitmap(360, 1, Bitmap.Config.ARGB_8888);
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private boolean onHue;
        private long shown;

        Field(Context c, int color) {
            super(c);
            for (int i = 0; i < 360; i++) hues.setPixel(i, 0, Color.HSVToColor(new float[]{i, 1, 1}));
            set(color);
        }

        void set(int color) {
            float hue = hsv[0];
            Color.colorToHSV(color, hsv);
            if (hsv[1] == 0) hsv[0] = hue; // grey has no hue of its own
            fill();
        }

        private void fill() {
            int[] px = new int[N * N];
            for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) px[y * N + x] = Color.HSVToColor(new float[]{hsv[0], x / (N - 1f), 1 - y / (N - 1f)});
            square.setPixels(px, 0, N, 0, 0, N, N);
            invalidate();
        }

        private int m() { return Ui.dp(getContext(), 10); }
        private Rect area(boolean hue) {
            int m = m(), bar = Ui.dp(getContext(), 44);
            return hue ? new Rect(m, getHeight() - bar - m, getWidth() - m, getHeight() - m) : new Rect(m, m, getWidth() - m, getHeight() - bar - 3 * m);
        }

        @Override
        protected void onDraw(Canvas c) {
            Rect a = area(false), h = area(true);
            c.drawBitmap(square, null, a, p);
            c.drawBitmap(hues, null, h, p);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(Color.BLACK);
            p.setStrokeWidth(2);
            c.drawRect(a, p);
            c.drawRect(h, p);
            float x = a.left + hsv[1] * a.width(), y = a.top + (1 - hsv[2]) * a.height(), hx = h.left + hsv[0] / 360 * h.width();
            for (int i = 0; i < 2; i++) {
                p.setColor(i == 0 ? Color.BLACK : Color.WHITE);
                p.setStrokeWidth(i == 0 ? 10 : 4);
                c.drawCircle(x, y, 20, p);
                c.drawRect(hx - 9, h.top - 6, hx + 9, h.bottom + 6, p);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                onHue = e.getY() > (area(false).bottom + area(true).top) / 2f;
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            Rect r = area(onHue);
            float u = Math.max(0, Math.min(1, (e.getX() - r.left) / r.width())), v = Math.max(0, Math.min(1, (e.getY() - r.top) / r.height()));
            if (onHue) hsv[0] = u * 359.9f;
            else {
                hsv[1] = u;
                hsv[2] = 1 - v;
            }
            // The panel cannot follow a finger at full speed.
            long now = SystemClock.uptimeMillis();
            if (act == MotionEvent.ACTION_UP || now - shown > 150) {
                shown = now;
                if (onHue) fill();
                else invalidate();
                changed.accept(Color.HSVToColor(hsv));
            }
            return true;
        }
    }
}
