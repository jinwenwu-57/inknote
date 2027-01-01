package com.inkdesk.note.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.search.Translate;

import java.io.IOException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Small window over the page showing recognised or marked text and its translation. */
final class TextPanel {
    interface Source { String get() throws IOException; }

    private final Activity a;
    private final FrameLayout stage;
    /** Tells the ink view what floats over the page and where; null when it closes. */
    private final BiConsumer<View, Rect> area;
    private final Consumer<String> insert;
    private LinearLayout view;
    private int turn;

    TextPanel(Activity a, FrameLayout stage, BiConsumer<View, Rect> area, Consumer<String> insert) {
        this.a = a;
        this.stage = stage;
        this.area = area;
        this.insert = insert;
    }

    boolean isOpen() { return view != null; }

    void close() {
        turn++;
        if (view == null) return;
        stage.removeView(view);
        view = null;
        area.accept(null, null);
    }

    /** Finds the text in the background. quiet: without text nothing is shown at all. */
    void show(RectF near, boolean translate, boolean quiet, Source source) {
        close();
        int me = turn;
        if (!quiet) build(near, T.s("正在识别…"), null);
        Ui.BG.execute(() -> {
            String[] r = {null, null, null};
            try {
                r[0] = source.get().trim();
            } catch (IOException e) {
                r[2] = e.getMessage();
            }
            Ui.MAIN.post(() -> {
                if (me != turn || a.isDestroyed()) return;
                boolean none = r[0] == null || r[0].isEmpty();
                if (none && quiet) return;
                if (none) {
                    build(near, r[2] != null ? r[2] : T.s("这里没有可识别的文字"), null);
                    return;
                }
                if (translate) translate(near, r[0]);
                else build(near, r[0], null);
            });
        });
    }

    private void translate(RectF near, String text) {
        int me = turn;
        // Drawn once with the result: an intermediate state would only cost another panel refresh.
        Runnable waiting = () -> { if (me == turn) build(near, text, T.s("正在翻译…（第一次使用要先下载语言包）")); };
        Ui.MAIN.postDelayed(waiting, 1500);
        Ui.BG.execute(() -> {
            String t;
            try {
                t = Translate.text(text);
            } catch (IOException e) {
                t = T.s("翻译失败：{0}", e.getMessage());
            }
            String result = t;
            Ui.MAIN.post(() -> {
                Ui.MAIN.removeCallbacks(waiting);
                if (me == turn && !a.isDestroyed()) build(near, text, result);
            });
        });
    }

    private void build(RectF near, String text, String translation) {
        if (view != null) stage.removeView(view);
        LinearLayout v = Ui.column(a);
        v.setBackground(Ui.box(a, Color.WHITE, 1.5f, 6));
        v.setPadding(px(28), px(22), px(28), px(12));
        TextView src = Ui.text(a, text, translation == null ? 17 : 14);
        src.setMaxLines(translation == null ? 14 : 4);
        src.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.addView(src);
        if (translation != null) {
            TextView t = Ui.text(a, translation, 18);
            t.setPadding(0, px(14), 0, 0);
            t.setMaxLines(18);
            t.setMovementMethod(new android.text.method.ScrollingMovementMethod());
            v.addView(t);
        }
        LinearLayout row = Ui.row(a);
        row.setGravity(Gravity.END);
        String main = translation == null ? text : translation;
        if (translation == null) button(row, T.s("翻译"), () -> translate(near, text));
        else button(row, T.s("复制原文"), () -> copy(text));
        button(row, T.s("复制"), () -> copy(main));
        button(row, T.s("放进笔记"), () -> { close(); insert.accept(main); });
        button(row, T.s("关闭"), this::close);
        v.addView(row, new LinearLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        int W = stage.getWidth(), H = stage.getHeight(), w = Math.min(W - px(80), px(1240)), gap = px(40);
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H * 2 / 3, View.MeasureSpec.AT_MOST));
        int h = v.getMeasuredHeight();
        int x = Math.round(Math.max(gap / 2, Math.min(W - w - gap / 2, near.centerX() - w / 2f)));
        int y = Math.round(near.bottom + gap + h < H ? near.bottom + gap : near.top - gap - h > 0 ? near.top - gap - h : H - h - gap / 2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = x;
        lp.topMargin = y;
        stage.addView(v, lp);
        view = v;
        area.accept(v, new Rect(x, y, x + w, y + h));
    }

    private void button(LinearLayout row, String s, Runnable r) {
        TextView t = Ui.text(a, s, 15);
        t.setPadding(px(24), px(18), px(24), px(18));
        t.setOnClickListener(v -> r.run());
        row.addView(t);
    }

    private int px(float v) { return Ui.px(a, v); }

    private void copy(String s) {
        a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Mohen", s));
        Ui.toast(a, T.s("已复制"));
    }
}
