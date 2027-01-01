package com.inkdesk.note.ui;

import android.app.Dialog;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.R;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** All pages of a note: tap to open; tick to move, copy, send to another note or delete. */
final class PagesDialog extends Dialog {
    private final EditorActivity act;
    private final Library lib;
    private final Note note;
    private final TreeSet<Integer> picked = new TreeSet<>();
    private boolean picking;
    private final LinearLayout bar;
    private final Adapter adapter = new Adapter();

    PagesDialog(EditorActivity a, Library lib, Note note, int current) {
        super(a, R.style.App);
        act = a;
        this.lib = lib;
        this.note = note;
        LinearLayout root = Ui.column(a);
        root.setBackgroundColor(Color.WHITE);
        bar = Ui.row(a);
        bar.setPadding(Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8));
        root.addView(bar);
        GridView g = new GridView(a);
        g.setNumColumns(4);
        g.setVerticalSpacing(Ui.dp(a, 14));
        g.setHorizontalSpacing(Ui.dp(a, 14));
        g.setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 16));
        g.setSelector(android.R.color.transparent);
        g.setAdapter(adapter);
        g.setSelection(current);
        g.setOnItemClickListener((p, v, i, id) -> {
            if (!picking) {
                dismiss();
                act.openPage(i);
                return;
            }
            if (!picked.remove(i)) picked.add(i);
            adapter.notifyDataSetChanged();
        });
        g.setOnItemLongClickListener((p, v, i, id) -> {
            picking = true;
            picked.add(i);
            buildBar();
            adapter.notifyDataSetChanged();
            return true;
        });
        root.addView(g, Ui.lp(Ui.FILL, 0, 1, 0));
        setContentView(root);
        buildBar();
        setOnDismissListener(d -> act.pagesChanged());
    }

    private void add(String s, View.OnClickListener l) { bar.addView(Ui.button(act, s, l), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(act, 3))); }

    private void buildBar() {
        bar.removeAllViews();
        if (!picking) {
            bar.addView(Ui.icon(act, R.drawable.ic_back, T.s("返回"), v -> dismiss()), Ui.lp(Ui.dp(act, 48), Ui.dp(act, 48), 0, 0));
            bar.addView(Ui.text(act, T.s("{0} · 共 {1} 页", note.title, note.pages.size()), 18), Ui.lp(0, Ui.WRAP, 1, Ui.dp(act, 6)));
            add(T.s("多选"), v -> { picking = true; buildBar(); });
            return;
        }
        add(T.s("取消"), v -> { picking = false; picked.clear(); buildBar(); adapter.notifyDataSetChanged(); });
        add(T.s("全选"), v -> { for (int i = 0; i < note.pages.size(); i++) picked.add(i); adapter.notifyDataSetChanged(); });
        add(T.s("前移"), v -> shift(-1));
        add(T.s("后移"), v -> shift(1));
        add(T.s("复制"), v -> { if (some()) act.copyPages(pages(), note, last() + 1, this::reset); });
        add(T.s("复制到…"), v -> { if (some()) act.pickNote(T.s("复制到哪本笔记？"), n -> act.copyPages(pages(), n, n.pages.size(), this::reset)); });
        add(T.s("删除"), v -> {
            if (!some()) return;
            if (picked.size() == note.pages.size()) {
                Ui.toast(act, T.s("至少保留一页"));
                return;
            }
            Ui.confirm(act, T.s("删除 {0} 页？", picked.size()), T.s("页面上的笔迹会一起删除，不能撤销。"), T.s("删除"), () -> {
                act.deletePages(pages());
                reset();
            });
        });
    }

    private boolean some() {
        if (picked.isEmpty()) Ui.toast(act, T.s("先勾选页面"));
        return !picked.isEmpty();
    }

    private int last() { return picked.last(); }

    private List<Note.Page> pages() {
        List<Note.Page> r = new ArrayList<>();
        for (int i : picked) r.add(note.pages.get(i));
        return r;
    }

    private void reset() {
        picked.clear();
        picking = false;
        buildBar();
        adapter.notifyDataSetChanged();
    }

    private void shift(int d) {
        if (!some() || (d < 0 ? picked.first() == 0 : picked.last() == note.pages.size() - 1)) return;
        for (int i : d < 0 ? picked : picked.descendingSet()) note.pages.add(i + d, note.pages.remove(i));
        TreeSet<Integer> moved = new TreeSet<>();
        for (int i : picked) moved.add(i + d);
        picked.clear();
        picked.addAll(moved);
        lib.save(note);
        adapter.notifyDataSetChanged();
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return note.pages.size(); }
        @Override public Object getItem(int i) { return note.pages.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            LinearLayout v = (LinearLayout) old;
            if (v == null) {
                v = Ui.column(act);
                ImageView im = new ImageView(act);
                im.setScaleType(ImageView.ScaleType.FIT_CENTER);
                im.setPadding(4, 4, 4, 4);
                v.addView(im, new LinearLayout.LayoutParams(Ui.FILL, Ui.dp(act, 270)));
                TextView t = Ui.text(act, "", 14);
                t.setGravity(Gravity.CENTER);
                v.addView(t);
            }
            ImageView im = (ImageView) v.getChildAt(0);
            im.setBackground(Ui.box(act, Color.WHITE, picked.contains(i) ? 4 : 0.7f, 2));
            Thumbs.into(im, lib, note, note.pages.get(i));
            ((TextView) v.getChildAt(1)).setText((picked.contains(i) ? "✓ " : "") + (i + 1));
            return v;
        }
    }
}
