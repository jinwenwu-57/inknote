package com.inkdesk.note.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.R;
import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.io.Exporter;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.rec.Recorder;
import com.inkdesk.note.rec.Recording;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Finds recordings. For one note also everything that was written during each of them; for the shelf those of all notes. */
final class SoundNav extends Dialog {
    private static final int PICTURE_W = 760, PICTURE_H = 130, MOST_PICTURES = 200;

    private static final class Row {
        Note note;
        Recording rec;
        /** Null for the row of the recording itself. */
        Recording.Spot spot;
        String title, text;
        Bitmap picture;
    }

    private final Activity a;
    private final Library lib;
    /** Null on the shelf. */
    private final Note only;
    private final TextView info;
    private List<Row> rows = new ArrayList<>();
    private final Adapter adapter = new Adapter();

    SoundNav(Activity a, Library lib, Note only) {
        super(a, R.style.App);
        this.a = a;
        this.lib = lib;
        this.only = only;
        LinearLayout root = Ui.column(a);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout bar = Ui.row(a);
        bar.setPadding(Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8));
        bar.addView(Ui.icon(a, R.drawable.ic_back, T.s("返回"), v -> dismiss()), Ui.lp(Ui.dp(a, 48), Ui.dp(a, 48), 0, 0));
        TextView title = Ui.text(a, only == null ? T.s("全部录音") : T.s("录音导航　{0}", only.title), 20);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(title, Ui.lp(0, Ui.WRAP, 1, Ui.dp(a, 6)));
        if (only != null) bar.addView(Ui.button(a, T.s("文字稿和提纲"), v -> {
            dismiss();
            RecordingsActivity.open(a, only, null, -1, null);
        }), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(a, 3)));
        root.addView(bar);
        info = Ui.text(a, T.s("正在读取…"), 14);
        info.setPadding(Ui.dp(a, 20), 0, Ui.dp(a, 20), Ui.dp(a, 8));
        root.addView(info);
        ListView list = new ListView(a);
        list.setAdapter(adapter);
        list.setSelector(android.R.color.transparent);
        list.setOnItemClickListener((p, v, i, id) -> tap(rows.get(i)));
        root.addView(list, Ui.lp(Ui.FILL, 0, 1, 0));
        setContentView(root);
        Ui.BG.execute(() -> {
            List<Row> r = only == null ? all() : one(only);
            Ui.MAIN.post(() -> {
                if (!isShowing()) return;
                rows = r;
                info.setText(r.isEmpty() ? T.s("还没有录音。打开一本笔记，点「插入 → 开始录音」。")
                        : only == null ? T.s("点一段录音，打开它所在的笔记和页面。") : T.s("点录音找到它的卡片；点下面的笔迹，跳到写字的地方，录音也会停在那一刻。"));
                adapter.notifyDataSetChanged();
            });
        });
    }

    private void tap(Row r) {
        dismiss();
        if (only == null) EditorActivity.open(a, r.note, r.rec);
        else if (r.spot == null) ((EditorActivity) a).toRecording(r.rec);
        else ((EditorActivity) a).toSpot(r.rec, r.spot);
    }

    private static Row row(Note n, Recording r) {
        Row x = new Row();
        x.note = n;
        x.rec = r;
        x.title = T.s("{0}　{1}", r.name, Recording.clock(r.ms));
        return x;
    }

    private List<Row> all() {
        List<Row> l = new ArrayList<>();
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
        for (Note n : lib.all(false)) for (Recording r : n.recordings) {
            Row x = row(n, r);
            x.text = T.s("《{0}》{1}　{2}", n.title, (n.folder.isEmpty() ? "" : T.s("　{0}", n.folder)), day.format(new Date(r.start)));
            l.add(x);
        }
        l.sort((x, y) -> Long.compare(y.rec.start, x.rec.start));
        return l;
    }

    private List<Row> one(Note n) {
        List<Row> l = new ArrayList<>();
        Map<String, Integer> pages = new HashMap<>();
        for (int i = 0; i < n.pages.size(); i++) pages.put(n.pages.get(i).id, i);
        Map<String, Map<Long, Element>> read = new HashMap<>();
        List<Recording> rs = new ArrayList<>(n.recordings);
        rs.sort((x, y) -> Long.compare(y.start, x.start));
        int pictures = 0;
        for (Recording r : rs) {
            Recording.Data d = Recorder.data(lib, n, r);
            List<Recording.Spot> spots = d.spots();
            Row head = row(n, r);
            head.text = spots.isEmpty() ? T.s("录音时没有写字") : T.s("录音时写了 {0} 处", spots.size());
            l.add(head);
            for (Recording.Spot s : spots) {
                Row x = new Row();
                x.note = n;
                x.rec = r;
                x.spot = s;
                Integer at = pages.get(s.page);
                x.title = Recording.clock(s.t) + "\n" + (at == null ? T.s("页面已删除") : T.s("第 {0} 页", (at + 1)));
                x.text = d.around(s);
                l.add(x);
                if (at == null || pictures++ >= MOST_PICTURES) continue;
                Map<Long, Element> els = read.computeIfAbsent(s.page, k -> elements(n, n.pages.get(at)));
                x.picture = picture(n, s, els);
                if (x.picture == null) x.text = T.s("（找不到当时的笔迹，可能已擦除）{0}", x.text);
            }
        }
        return l;
    }

    private Map<Long, Element> elements(Note n, Note.Page p) {
        Map<Long, Element> r = new java.util.LinkedHashMap<>();
        try {
            for (Element e : Exporter.elements(lib, n, p)) r.put(e.id, e);
        } catch (IOException e) {
            android.util.Log.w("Mohen", "recordings: " + e);
        }
        return r;
    }

    /** What was written there, or null when nothing of it is left. */
    private Bitmap picture(Note n, Recording.Spot s, Map<Long, Element> els) {
        RectF b = new RectF();
        List<Element> l = new ArrayList<>();
        for (Element e : els.values()) {
            if (!s.has(e.id)) continue;
            l.add(e);
            b.union(e.l, e.t, e.r, e.b);
        }
        if (l.isEmpty()) return null;
        b.inset(-10, -10);
        float k = Math.min(1, Math.min(PICTURE_W / b.width(), PICTURE_H / b.height()));
        Bitmap m = Bitmap.createBitmap(Math.max(1, Math.round(b.width() * k)), Math.max(1, Math.round(b.height() * k)), Bitmap.Config.RGB_565);
        Canvas c = new Canvas(m);
        c.drawColor(Color.WHITE);
        c.scale(k, k);
        c.translate(-b.left, -b.top);
        InkPaint.draw(c, l, lib, n, null);
        return m;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            LinearLayout v = (LinearLayout) old;
            if (v == null) {
                v = Ui.row(a);
                v.setGravity(Gravity.CENTER_VERTICAL);
                v.setPadding(Ui.dp(a, 20), Ui.dp(a, 10), Ui.dp(a, 20), Ui.dp(a, 10));
                v.addView(Ui.text(a, "", 16));
                LinearLayout right = Ui.column(a);
                ImageView im = new ImageView(a);
                im.setScaleType(ImageView.ScaleType.FIT_START);
                im.setAdjustViewBounds(true);
                right.addView(im, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
                TextView t = Ui.text(a, "", 14);
                t.setMaxLines(2);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                right.addView(t);
                v.addView(right, new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
            }
            Row r = rows.get(i);
            boolean head = r.spot == null;
            TextView title = (TextView) v.getChildAt(0);
            LinearLayout right = (LinearLayout) v.getChildAt(1);
            ImageView im = (ImageView) right.getChildAt(0);
            TextView t = (TextView) right.getChildAt(1);
            title.setLayoutParams(new LinearLayout.LayoutParams(head ? Ui.WRAP : Ui.dp(a, 120), Ui.WRAP));
            title.setPadding(head ? 0 : Ui.dp(a, 24), 0, Ui.dp(a, 16), 0);
            title.setText(head ? "▶ " + r.title : r.title);
            title.setTypeface(null, head ? Typeface.BOLD : Typeface.NORMAL);
            im.setImageBitmap(r.picture);
            im.setVisibility(r.picture == null ? View.GONE : View.VISIBLE);
            t.setText(r.text);
            t.setVisibility(r.text.isEmpty() ? View.GONE : View.VISIBLE);
            return v;
        }
    }
}
