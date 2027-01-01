package com.inkdesk.note.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.model.Stroke;

import java.util.List;

/** Edits one toolbar slot: pen type, colour, width; also copy, move and delete the slot. */
final class PenDialog {
    private PenDialog() {}

    static void show(Context c, List<Prefs.Pen> pens, int index, ColorPicker.Eyedropper eye, java.util.function.IntConsumer changed) {
        Prefs.Pen pen = pens.get(index);
        LinearLayout box = Ui.column(c);
        int pad = Ui.dp(c, 16);
        box.setPadding(pad, pad, pad, 0);
        AlertDialog[] dlg = new AlertDialog[1];

        PenChip preview = new PenChip(c, pen);
        preview.setBackground(Ui.box(c, Color.WHITE, 0.7f, 4));
        box.addView(preview, Ui.lp(Ui.FILL, Ui.dp(c, 70), 0, 4));

        LinearLayout tools = Ui.row(c);
        box.addView(tools);
        LinearLayout[] colors = {Ui.row(c), Ui.row(c)};
        box.addView(colors[0]);
        box.addView(colors[1]);
        TextView widthText = Ui.text(c, "", 15);
        SeekBar width = new SeekBar(c);
        Runnable[] redraw = new Runnable[1];

        TextView[] tb = new TextView[Prefs.TOOL_NAMES.length];
        for (int t = 0; t < tb.length; t++) {
            int tool = t;
            tb[t] = Ui.button(c, T.s(Prefs.TOOL_NAMES[t]), v -> {
                boolean was = pen.tool == Stroke.MARKER, is = tool == Stroke.MARKER;
                if (was != is) {
                    pen.color = Prefs.sameOpacity(is ? Prefs.MARK[0] : Color.BLACK, pen.color);
                    pen.width = is ? 34 : 5;
                }
                pen.tool = tool;
                redraw[0].run();
            });
            tb[t].setPadding(0, Ui.dp(c, 9), 0, Ui.dp(c, 9));
            tools.addView(tb[t], Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 3)));
        }

        redraw[0] = () -> {
            for (int t = 0; t < tb.length; t++) Ui.selected(tb[t], pen.tool == t);
            int[] palette = pen.tool == Stroke.MARKER ? Prefs.MARK : Prefs.INK;
            for (int r = 0; r < 2; r++) {
                colors[r].removeAllViews();
                for (int i = 0; i < 6; i++) {
                    int color = palette[r * 6 + i];
                    View s = new View(c);
                    s.setBackground(Ui.box(c, color, (pen.color & 0xFFFFFF) == (color & 0xFFFFFF) ? 3.5f : 0.7f, 6));
                    s.setOnClickListener(v -> {
                        pen.color = Prefs.sameOpacity(color, pen.color);
                        redraw[0].run();
                    });
                    colors[r].addView(s, Ui.lp(0, Ui.dp(c, 42), 1, Ui.dp(c, 4)));
                }
            }
            float min = Prefs.minWidth(pen.tool), max = Prefs.maxWidth(pen.tool);
            width.setMax(Math.round((max - min) * 2));
            width.setProgress(Math.round((pen.width - min) * 2));
            widthText.setText(T.s("粗细 {0}", pen.width));
            preview.update();
        };

        LinearLayout wr = Ui.row(c);
        widthText.setMinWidth(Ui.dp(c, 80));
        wr.addView(widthText);
        wr.addView(width, Ui.lp(0, Ui.dp(c, 48), 1, 0));
        box.addView(wr);
        width.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (!user) return;
                pen.width = Prefs.minWidth(pen.tool) + v / 2f;
                widthText.setText(T.s("粗细 {0}", pen.width));
                preview.update();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });

        TextView alphaText = Ui.text(c, "", 15);
        SeekBar alpha = new SeekBar(c);
        alpha.setMax(19); // 5 % to 100 % in steps of 5
        LinearLayout ar = Ui.row(c);
        alphaText.setMinWidth(Ui.dp(c, 104));
        ar.addView(alphaText);
        ar.addView(alpha, Ui.lp(0, Ui.dp(c, 48), 1, 0));
        box.addView(ar);
        Runnable showAlpha = () -> alphaText.setText(T.s("不透明度 {0}%", Prefs.opacity(pen.color)));
        alpha.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (!user) return;
                pen.color = Prefs.withOpacity(pen.color, (v + 1) * 5);
                showAlpha.run();
                preview.update();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        alpha.setProgress(Math.round(Prefs.opacity(pen.color) / 5f) - 1);
        showAlpha.run();

        LinearLayout more = Ui.row(c);
        java.util.function.IntConsumer use = k -> {
            pen.color = Prefs.sameOpacity(k, pen.color);
            redraw[0].run();
        };
        // After picking from the page this dialog opens again with the new colour.
        ColorPicker.Eyedropper reopen = done -> eye.pick(k -> {
            done.accept(k);
            Prefs.savePens(c, pens);
            show(c, pens, pens.indexOf(pen), eye, changed);
        });
        more.addView(Ui.button(c, T.s("调色盘…"), v -> ColorPicker.show(c, pen.color, reopen, () -> dlg[0].dismiss(), use)), Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 3)));
        more.addView(Ui.button(c, T.s("从页面吸取颜色"), v -> {
            dlg[0].dismiss();
            reopen.pick(k -> {
                Prefs.addRecentColor(c, k);
                use.accept(k);
            });
        }), Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 3)));
        box.addView(more, 4);

        LinearLayout ops = Ui.row(c);
        int[] at = {index};
        ops.addView(Ui.button(c, T.s("← 移"), v -> at[0] = move(pens, at[0], -1)), Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 3)));
        ops.addView(Ui.button(c, T.s("移 →"), v -> at[0] = move(pens, at[0], 1)), Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 3)));
        ops.addView(Ui.button(c, T.s("复制一支"), v -> {
            pens.add(++at[0], new Prefs.Pen(pen.tool, pen.color, pen.width));
            dlg[0].dismiss();
            show(c, pens, at[0], eye, changed);
        }), Ui.lp(0, Ui.WRAP, 1.3f, Ui.dp(c, 3)));
        ops.addView(Ui.button(c, T.s("删除"), v -> {
            if (pens.size() == 1) {
                Ui.toast(c, T.s("至少保留一支笔"));
                return;
            }
            pens.remove(at[0]);
            at[0] = Math.max(0, at[0] - 1);
            dlg[0].dismiss();
        }), Ui.lp(0, Ui.WRAP, 1, Ui.dp(c, 3)));
        for (int i = 0; i < ops.getChildCount(); i++) ops.getChildAt(i).setPadding(0, Ui.dp(c, 9), 0, Ui.dp(c, 9));
        box.addView(ops);

        redraw[0].run();
        dlg[0] = new AlertDialog.Builder(c).setView(box).setPositiveButton(T.s("完成"), null).create();
        dlg[0].setOnDismissListener(d -> {
            Prefs.savePens(c, pens);
            changed.accept(at[0]);
        });
        dlg[0].show();
    }

    private static int move(List<Prefs.Pen> pens, int i, int d) {
        int j = i + d;
        if (j < 0 || j >= pens.size()) return i;
        java.util.Collections.swap(pens, i, j);
        return j;
    }
}
