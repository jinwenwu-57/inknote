package com.inkdesk.note.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.text.StaticLayout;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.R;
import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.ink.InkView;
import com.inkdesk.note.ink.Templates;
import com.inkdesk.note.io.Exporter;
import com.inkdesk.note.io.Importer;
import com.inkdesk.note.io.NotesProvider;
import com.inkdesk.note.model.Edit;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.ImageEl;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.model.PageLog;
import com.inkdesk.note.model.PageSession;
import com.inkdesk.note.model.Stroke;
import com.inkdesk.note.model.SoundEl;
import com.inkdesk.note.model.TextEl;
import com.inkdesk.note.search.Handwriting;
import com.inkdesk.note.search.Index;
import com.inkdesk.note.search.PdfText;
import com.inkdesk.note.search.SearchText;
import com.inkdesk.note.sync.Backup;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public class EditorActivity extends Activity implements InkView.Host {
    private static final int PICK_IMAGE = 1, PICK_PDF = 2, PICK_FONT = 3;
    /** Copied elements, usable in any note. */
    private static final List<Element> CLIP = new ArrayList<>();
    private static File clipFrom;

    private Library lib;
    private Note note;
    private int pageNo;
    private PageSession session;
    private InkView ink;
    private List<Prefs.Pen> pens;
    private int pen;
    /** 0 pen, 1 eraser, 2 lasso. */
    private int tool;
    private InkView.Eraser eraserMode;
    private int eraserSize;
    private int turns;

    private LinearLayout penBar;
    private ImageView undo, redo, eraser, text, lasso, sounds;
    private TextView pageLabel, saved, warning;
    private FrameLayout stage;
    private LinearLayout selMenu;
    private TextPanel panel;
    private SoundBar bar;

    /** Split view: the note in the half that is not being worked on. The fields above belong to the other half. */
    private static final class Half {
        Note note;
        int pageNo;
        PageSession session;
        SoundBar bar;
    }
    private Half rest;
    private boolean across, first = true;
    private float share = 0.5f;

    static void open(Context c, Note n) { open(c, n, -1, null, null); }

    /** Opens at a page (-1 = where the user left off) and frames what was searched for. */
    static void open(Context c, Note n, int page, String query, float[] box) {
        c.startActivity(new Intent(c, EditorActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("uuid", n.uuid).putExtra("page", page).putExtra("query", query).putExtra("box", box));
    }

    /** Opens at the card of a recording. */
    static void open(Context c, Note n, com.inkdesk.note.rec.Recording r) {
        c.startActivity(new Intent(c, EditorActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("uuid", n.uuid).putExtra("rec", r.id));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        lib = Library.get(this);
        note = lib.find(getIntent().getStringExtra("uuid"));
        if (note == null) {
            finish();
            return;
        }
        pens = Prefs.pens(this);
        pen = Math.min(Prefs.get(this).getInt("pen", 0), pens.size() - 1);
        eraserMode = InkView.Eraser.values()[Prefs.get(this).getInt("eraserMode", 0)];
        eraserSize = Prefs.get(this).getInt("eraserSize", 18);

        // Full screen from the very first layout: the ink surface must never be resized while it is in use.
        getWindow().setDecorFitsSystemWindows(false);
        Rect screen = getWindowManager().getCurrentWindowMetrics().getBounds();
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.WHITE);
        root.addView(toolbar(), new LinearLayout.LayoutParams(Ui.FILL, px(124)));
        View line = new View(this);
        line.setBackgroundColor(Color.BLACK);
        root.addView(line, new LinearLayout.LayoutParams(Ui.FILL, 2));
        stage = new FrameLayout(this);
        try {
            // In a system split screen the window moves and changes its size, which the vendor's surface must not.
            ink = new InkView(this, Prefs.get(this).getBoolean("standardInk", false) || isInMultiWindowMode());
        } catch (Throwable t) {
            Log.e("Mohen", "ink", t);
            TextView msg = Ui.text(this, T.s("无法打开书写页面。笔记数据没有受影响，可以在书架里导出。\n\n{0}", t), 16);
            msg.setPadding(60, 60, 60, 60);
            setContentView(msg);
            ink = null;
            return;
        }
        ink.host = this;
        stage.addView(ink, new FrameLayout.LayoutParams(Ui.FILL, Ui.FILL));
        root.addView(stage, ink.direct()
                ? new LinearLayout.LayoutParams(screen.width(), screen.height() - px(124) - 2) : new LinearLayout.LayoutParams(Ui.FILL, 0, 1));
        warning = Ui.text(this, "", 16);
        warning.setBackground(Ui.box(this, Color.WHITE, 2, 4));
        warning.setPadding(24, 16, 24, 16);
        warning.setVisibility(View.GONE);
        stage.addView(warning, new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        setContentView(root);
        hideBars();
        panel = new TextPanel(this, stage, (v, r) -> ink.cover("text", v, r), s -> putText(s));
        bar = soundBar(note);
        int at = getIntent().getIntExtra("page", -1);
        openPage(at >= 0 ? at : note.lastPage);
        restoreSplit();
        if (at >= 0) showFound(getIntent().getStringExtra("query"), getIntent().getFloatArrayExtra("box"));
        String rec = getIntent().getStringExtra("rec");
        if (rec != null && note.recording(rec) != null) toRecording(note.recording(rec));
    }

    private SoundBar soundBar(Note n) { return new SoundBar(this, stage, lib, n, (v, r) -> ink.cover("sound", v, r)); }

    @Override
    public void onMultiWindowModeChanged(boolean in, android.content.res.Configuration c) {
        super.onMultiWindowModeChanged(in, c);
        if (ink == null) return;
        com.inkdesk.note.Trail.add("system split screen " + in);
        // Nothing more may be drawn with the old surface. The page is built again for the new window, where it was left.
        ink.pause();
        getIntent().removeExtra("page");
        getIntent().removeExtra("rec");
        onPaneChanged();
        getIntent().putExtra("uuid", note.uuid);
        recreate();
    }

    // ---- split view ----

    /** The user went on in the other half. */
    @Override
    public void onPaneChanged() {
        if (rest == null || session == null || ink.session() == session || ink.session() != rest.session) return;
        bar.close();
        panel.close();
        Ui.MAIN.removeCallbacks(prepare);
        Half h = new Half();
        h.note = note; h.pageNo = pageNo; h.session = session; h.bar = bar;
        note = rest.note; pageNo = rest.pageNo; session = rest.session; bar = rest.bar;
        rest = h;
        first = !first;
        before = pageNo;
        com.inkdesk.note.rec.Recorder.mark(note.uuid, session.page.id, 0);
        pagesChanged();
        refreshButtons();
        recording.run();
    }

    private void startSplit(Note n, boolean openFirst) {
        try {
            Half h = new Half();
            h.note = n;
            h.pageNo = Math.max(0, Math.min(n.lastPage, n.pages.size() - 1));
            h.session = new PageSession(lib, n, n.pages.get(h.pageNo));
            h.bar = soundBar(n);
            leaveRest();
            rest = h;
            first = openFirst;
            showSplit();
        } catch (IOException | RuntimeException e) {
            Log.e("Mohen", "split", e);
            Ui.toast(this, T.s("《{0}》打不开：{1}", n.title, e.getMessage()));
        }
    }

    private void showSplit() {
        bar.close();
        panel.close();
        Ui.MAIN.removeCallbacks(prepare);
        ink.split(rest.session, 0, across, share, first);
        recording.run();
        String a = (first ? note : rest.note).uuid, b = (first ? rest.note : note).uuid;
        Prefs.get(this).edit().putString("split", a + "|" + b + "|" + across + "|" + share).apply();
    }

    /** Puts the waiting note away. */
    private void leaveRest() {
        if (rest == null) return;
        rest.bar.close();
        synchronized (ink.lock()) { rest.session.close(); }
        rest.note.lastPage = rest.pageNo;
        lib.saveQuietly(rest.note);
        if (rest.session.changed) Backup.schedule(this, 5_000);
    }

    /** Two notes that were open together are opened together again. */
    private void restoreSplit() {
        String[] p = Prefs.get(this).getString("split", "").split("\\|");
        // Half a window is too small for two; they come back with the full screen.
        if (p.length != 4 || session == null || isInMultiWindowMode() || !note.uuid.equals(p[0]) && !note.uuid.equals(p[1])) return;
        boolean mineFirst = note.uuid.equals(p[0]);
        Note n = lib.find(mineFirst ? p[1] : p[0]);
        if (n == null || n == note || !lib.all(false).contains(n)) return;
        across = Boolean.parseBoolean(p[2]);
        share = Float.parseFloat(p[3]);
        startSplit(n, mineFirst);
    }

    private void cloudMenu() {
        if (Backup.clouds(this).isEmpty()) {
            Ui.confirm(this, T.s("还没有连接云端"), T.s("先在设置里登录 Google Drive 或 Dropbox。笔记只有在你选择时才会上传。"), T.s("去设置"), () -> startActivity(new Intent(this, SettingsActivity.class)));
            return;
        }
        Note n = note;
        boolean on = Backup.auto(this, n);
        String by = Backup.autoFolder(this, n.folder);
        Ui.menu(this, T.s("云端备份"), new String[]{T.s("现在备份这本笔记"), by != null ? T.s("✓ 文件夹「{0}」每 5 分钟自动备份", by) : on ? T.s("✓ 每 5 分钟自动备份（点一下关闭）") : T.s("打开自动备份：有改动时每 5 分钟一次")}, i -> {
            if (i == 1 && by != null) {
                Ui.toast(this, T.s("这本笔记跟着文件夹「{0}」自动备份。要关闭，请在书架里打开这个文件夹，点「自动备份」", by));
                return;
            }
            if (i == 1) {
                Backup.setAuto(this, n, !on);
                Ui.toast(this, on ? T.s("已关闭。这本笔记只在你选择时上传") : T.s("已打开：写字时每 5 分钟、离开笔记时各上传一次"));
                return;
            }
            Ui.toast(this, T.s("正在后台备份，可以继续写"));
            Context c = getApplicationContext();
            Backup.now(c, java.util.Collections.singleton(n.uuid), bad -> Ui.toast(c, bad == null ? T.s("《{0}》已备份到云端", n.title) : T.s("备份没有成功。{0}", bad)));
        });
    }

    private void splitMenu() {
        if (rest == null) {
            pickNote(T.s("分屏：再打开一本笔记"), n -> startSplit(n, !n.pages.get(0).isPdf() || session.page.isPdf()));
            return;
        }
        String[] items = {T.s("关闭分屏，只留《{0}》", note.title), T.s("另一半换一本笔记"), across ? T.s("改为上下排列") : T.s("改为左右排列"), T.s("两半交换位置"),
                T.s("当前这一半大一些"), T.s("两半一样大"), T.s("当前这一半小一些")};
        Ui.menu(this, T.s("分屏"), items, i -> {
            switch (i) {
                case 0:
                    leaveRest();
                    rest = null;
                    first = true;
                    Prefs.get(this).edit().remove("split").apply();
                    bar.close();
                    panel.close();
                    ink.unsplit();
                    recording.run();
                    return;
                case 1:
                    Note there = rest.note;
                    pickNote(T.s("另一半打开哪一本？"), n -> { if (n != there) startSplit(n, first); });
                    return;
                case 2: across = !across; break;
                case 3:
                    first = !first;
                    share = 1 - share;
                    break;
                case 4: share = first ? 0.64f : 0.36f; break;
                case 5: share = 0.5f; break;
                default: share = first ? 0.36f : 0.64f;
            }
            showSplit();
        });
    }

    private void showFound(String query, float[] box) {
        Note.Page p = session.page;
        Ui.BG.execute(() -> {
            List<RectF> r = new ArrayList<>();
            if (box != null) r.add(new RectF(box[0], box[1], box[2], box[3]));
            else if (query != null && p.isPdf()) {
                try {
                    r = PdfText.find(lib.asset(note, p.asset), p.pdfPage, p.w, p.h, SearchText.words(query));
                } catch (IOException e) {
                    Log.w("Mohen", "find: " + e);
                }
            }
            List<RectF> found = r;
            // After the page itself is on the panel.
            Ui.MAIN.postDelayed(() -> { if (session != null && session.page == p) ink.mark(found); }, 900);
        });
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) hideBars();
    }

    private void hideBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ink == null) return;
        com.inkdesk.note.Trail.add("editor resumed");
        Index.get(this).writing = true;
        ink.holdForShape = Prefs.on(this, "shape", true);
        ink.fingerTurn = Prefs.on(this, "fingerTurn", true);
        int finger = Prefs.get(this).getInt("fingerInk", 0);
        ink.setFingerInk(finger == 1 || finger == 0 && !InkView.penAvailable());
        ink.deepCleanAfterErase = Prefs.on(this, "deepErase", true);
        applyTool();
        ink.resume();
        com.inkdesk.note.rec.Recorder.watchers.add(recording);
        recording.run();
        // Pages may have been added from the recordings.
        if (session != null) pagesChanged();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (session == null || ink == null) return;
        com.inkdesk.note.rec.Recorder.watchers.remove(recording);
        Ui.MAIN.removeCallbacks(recording);
        Ui.MAIN.removeCallbacks(prepare);
        com.inkdesk.note.Trail.add("editor paused");
        Ui.MAIN.removeCallbacks(cards);
        bar.close();
        ink.pause();
        onPaneChanged(); // in case the change is still on its way
        synchronized (ink.lock()) { session.close(); }
        note.lastPage = pageNo;
        lib.saveQuietly(note);
        leaveRest();
        Prefs.get(this).edit().putInt("pen", pen).apply();
        panel.close();
        Index.get(this).writing = false;
        Index.get(this).refresh(1_500);
        // Leaving the note: back up soon instead of waiting for the idle delay.
        if (session.changed) Backup.schedule(this, 5_000);
    }

    // ---- toolbar ----

    private View toolbar() {
        LinearLayout bar = Ui.row(this);
        bar.setBackgroundColor(Color.WHITE);
        bar.addView(ic(R.drawable.ic_back, T.s("返回书架"), v -> finish()));
        bar.addView(undo = ic(R.drawable.ic_undo, T.s("撤销"), v -> ink.undo(false)));
        bar.addView(redo = ic(R.drawable.ic_redo, T.s("重做"), v -> ink.undo(true)));
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        penBar = Ui.row(this);
        scroll.addView(penBar);
        bar.addView(scroll, new LinearLayout.LayoutParams(0, Ui.FILL, 1));
        bar.addView(ic(R.drawable.ic_add, T.s("添加一支笔"), v -> {
            Prefs.Pen p = pens.get(pen);
            pens.add(new Prefs.Pen(p.tool, p.color, p.width));
            editPen(pens.size() - 1);
        }));
        bar.addView(eraser = ic(R.drawable.ic_eraser, T.s("橡皮"), v -> {
            if (tool == 1) eraserDialog();
            tool = 1;
            applyTool();
        }));
        bar.addView(text = ic(R.drawable.ic_text, T.s("文本框"), v -> {
            if (tool == 3) textDialog(null);
            tool = 3;
            applyTool();
        }));
        bar.addView(lasso = ic(R.drawable.ic_lasso, T.s("套索"), v -> {
            tool = 2;
            applyTool();
        }));
        // Only there when there is something to find.
        bar.addView(sounds = ic(R.drawable.ic_mic, T.s("录音导航"), v -> new SoundNav(this, lib, note).show()));
        sounds.setVisibility(note.recordings.isEmpty() ? View.GONE : View.VISIBLE);
        bar.addView(ic(R.drawable.ic_insert, T.s("插入"), v -> insertMenu()));
        bar.addView(ic(R.drawable.ic_prev, T.s("上一页"), v -> turn(-1)));
        pageLabel = Ui.text(this, "", 15);
        pageLabel.setGravity(Gravity.CENTER);
        pageLabel.setOnClickListener(v -> new PagesDialog(this, lib, note, pageNo).show());
        LinearLayout state = Ui.column(this);
        state.setGravity(Gravity.CENTER);
        saved = Ui.text(this, T.s("自动保存"), 10);
        saved.setGravity(Gravity.CENTER);
        saved.setOnClickListener(v -> {
            if (recordingHere()) recordMenu();
            else Ui.toast(this, T.s("每写完一笔就会立即保存，不用手动存。离开笔记后还会在本机自动备份一份。"));
        });
        state.addView(pageLabel, new LinearLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        state.addView(saved, new LinearLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        bar.addView(state, new LinearLayout.LayoutParams(px(140), Ui.FILL));
        bar.addView(ic(R.drawable.ic_next, T.s("下一页"), v -> turn(1)));
        bar.addView(ic(R.drawable.ic_more, T.s("更多"), v -> moreMenu()));
        fillPens();
        int buttons = 13 * px(100) + px(140), pensAtLeast = 3 * px(104);
        if (getResources().getDisplayMetrics().widthPixels >= buttons + px(104)) return bar;
        // A narrow screen: the whole bar scrolls.
        scroll.getLayoutParams().width = pensAtLeast;
        ((LinearLayout.LayoutParams) scroll.getLayoutParams()).weight = 0;
        HorizontalScrollView all = new HorizontalScrollView(this);
        all.setHorizontalScrollBarEnabled(false);
        all.setOverScrollMode(View.OVER_SCROLL_NEVER);
        all.setBackgroundColor(Color.WHITE);
        all.addView(bar, new FrameLayout.LayoutParams(Ui.WRAP, Ui.FILL));
        return all;
    }

    private int px(float v) { return Ui.px(this, v); }

    private boolean recordingHere() {
        com.inkdesk.note.rec.Recorder r = com.inkdesk.note.rec.Recorder.current();
        return r != null && r.note.equals(note.uuid);
    }

    /** The recording state replaces the line under the page number; it changes once a minute, away from the ink. */
    private final Runnable recording = new Runnable() {
        private boolean was;
        @Override public void run() {
            Ui.MAIN.removeCallbacks(this);
            com.inkdesk.note.rec.Recorder r = com.inkdesk.note.rec.Recorder.current();
            boolean on = recordingHere();
            if (on) {
                saved.setText(r.silent() ? T.s("● 没有声音") : T.s("● 录音 {0} 分", r.elapsed() / 60_000));
                if (!was) com.inkdesk.note.rec.Recorder.mark(note.uuid, session.page.id, 0);
                Ui.MAIN.postDelayed(this, r.elapsed() < 6000 ? 6000 : 60_000 - r.elapsed() % 60_000 + 50);
            } else if (was) saved.setText(T.s("自动保存"));
            was = on;
            // In split view its place stays, so that the buttons do not move when the other half is used.
            int see = !note.recordings.isEmpty() ? View.VISIBLE : rest != null && !rest.note.recordings.isEmpty() ? View.INVISIBLE : View.GONE;
            if (sounds.getVisibility() != see) sounds.setVisibility(see);
            cards.run();
            String p = com.inkdesk.note.rec.Recorder.problem;
            if (p != null) {
                com.inkdesk.note.rec.Recorder.problem = null;
                Ui.toast(EditorActivity.this, p);
            }
        }
    };

    /** Puts the card of every recording that has none yet on the page that is open. */
    private final Runnable cards = new Runnable() {
        @Override public void run() {
            Ui.MAIN.removeCallbacks(this);
            boolean any = false;
            for (com.inkdesk.note.rec.Recording r : note.recordings) any |= !r.card;
            if (!any || session == null) return;
            if (!ink.isReady()) {
                Ui.MAIN.postDelayed(this, 700);
                return;
            }
            com.inkdesk.note.rec.Recording last = null;
            for (com.inkdesk.note.rec.Recording r : note.recordings) {
                if (r.card) continue;
                float[] at = ink.freeSpot(SoundEl.W, SoundEl.H);
                List<Element> l = new ArrayList<>();
                synchronized (ink.lock()) { l.add(session.place(new SoundEl(r.id, r.name, r.ms, new float[]{1, 0, 0, 1, at[0], at[1]}), ink.activeLayer)); }
                ink.commit(new Edit(new ArrayList<>(), l), false);
                r.card = true;
                last = r;
            }
            lib.save(note);
            // Right after recording: listen, turn it into text, or just go on writing.
            if (!recordingHere()) bar.open(last, false);
        }
    };

    /** Turns to the page with the card of a recording and opens the player. */
    void toRecording(com.inkdesk.note.rec.Recording r) {
        Note.Page here = session.page;
        Ui.BG.execute(() -> {
            // The open page first: a card may be on several.
            List<Note.Page> order = new ArrayList<>(note.pages);
            order.remove(here);
            order.add(0, here);
            for (Note.Page p : order) {
                List<Element> els;
                try {
                    els = Exporter.elements(lib, note, p);
                } catch (IOException e) {
                    continue;
                }
                for (Element e : els) if (e instanceof SoundEl && ((SoundEl) e).rec.equals(r.id)) {
                    whenShown(() -> {
                        if (toPage(p)) frame(p, new RectF(e.l, e.t, e.r, e.b));
                        bar.open(r, false);
                    });
                    return;
                }
            }
            whenShown(() -> { if (r.card) bar.open(r, false); });
        });
    }

    /** Runs it once the page is on the screen: before that nothing has a size. */
    private void whenShown(Runnable r) {
        Ui.MAIN.post(() -> {
            if (isDestroyed()) return;
            if (stage.getWidth() > 0 && ink.isReady()) r.run();
            else Ui.MAIN.postDelayed(() -> whenShown(r), 200);
        });
    }

    /** Turns to what was written at that time; the recording waits a few seconds before it. */
    void toSpot(com.inkdesk.note.rec.Recording r, com.inkdesk.note.rec.Recording.Spot s) {
        toPlace(s);
        // One hears first and writes then.
        bar.open(r, s.t - 5000, false);
    }

    void toPlace(com.inkdesk.note.rec.Recording.Spot s) {
        Note.Page p = null;
        for (Note.Page q : note.pages) if (q.id.equals(s.page)) p = q;
        if (p == null || !toPage(p)) {
            Ui.toast(this, T.s("当时写字的那一页已经删除了"));
            return;
        }
        RectF b = new RectF();
        synchronized (ink.lock()) { for (Element e : session.els) if (s.has(e.id)) b.union(e.l, e.t, e.r, e.b); }
        if (b.isEmpty()) Ui.toast(this, T.s("找不到当时的笔迹，可能已擦除。这是它原来的那一页"));
        else frame(p, b);
    }

    private boolean toPage(Note.Page p) {
        int i = note.pages.indexOf(p);
        if (i < 0) return false;
        if (session.page != p) openPage(i);
        return session.page == p;
    }

    /** Frames an area until the pen touches the page. */
    private void frame(Note.Page p, RectF b) {
        // After the page itself is on the panel.
        Ui.MAIN.postDelayed(() -> { if (session != null && session.page == p) ink.mark(java.util.Collections.singletonList(b)); }, 900);
    }

    @Override
    public void onSound(SoundEl s) {
        com.inkdesk.note.rec.Recording r = note.recording(s.rec);
        if (r == null) Ui.toast(this, T.s("这段录音已经删除了"));
        else bar.open(r, true);
    }

    private void stopRecording() {
        com.inkdesk.note.rec.RecordService.stop();
        Ui.toast(this, T.s("正在保存录音，马上会放到这一页上"));
    }

    private void recordMenu() {
        boolean on = recordingHere();
        Ui.menu(this, T.s("录音"), new String[]{on ? T.s("停止录音") : T.s("开始录音"), T.s("录音、文字稿和提纲")}, i -> {
            if (i == 1) RecordingsActivity.open(this, note, null, -1, null);
            else if (on) stopRecording();
            else RecordingsActivity.begin(this, note);
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] result) { RecordingsActivity.permission(this, note, code, result); }

    /** Plays what was being said while these strokes were written. */
    private void listen(List<Element> sel) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (Element e : sel) ids.add(e.id);
        Ui.BG.execute(() -> {
            List<com.inkdesk.note.rec.Recording> rs = new ArrayList<>();
            List<Long> ts = new ArrayList<>();
            for (com.inkdesk.note.rec.Recording r : note.recordings) {
                long t = com.inkdesk.note.rec.Recorder.data(lib, note, r).timeOf(ids);
                if (t < 0) continue;
                rs.add(r);
                ts.add(t);
            }
            // A little earlier: one hears first and writes then.
            java.util.function.Consumer<Integer> play = i -> {
                ink.clearSelection();
                bar.open(rs.get(i), ts.get(i) - 5000, true);
            };
            String[] names = new String[rs.size()];
            for (int i = 0; i < names.length; i++) names[i] = T.s("{0}　{1}", rs.get(i).name, com.inkdesk.note.rec.Recording.clock(ts.get(i)));
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (names.length == 0) Ui.toast(this, T.s("写这些字的时候没有录音"));
                else if (names.length == 1) play.accept(0);
                else Ui.menu(this, T.s("这些字写于 {0} 段录音，听哪一段？", names.length), names, play);
            });
        });
    }

    private ImageView ic(int res, String label, View.OnClickListener l) {
        ImageView v = Ui.icon(this, res, label, l);
        v.setPadding(px(20), px(20), px(20), px(20));
        v.setLayoutParams(new LinearLayout.LayoutParams(px(100), Ui.FILL));
        return v;
    }

    private void fillPens() {
        penBar.removeAllViews();
        for (int i = 0; i < pens.size(); i++) {
            int k = i;
            PenChip chip = new PenChip(this, pens.get(i));
            chip.setOnClickListener(v -> {
                if (tool == 0 && pen == k) {
                    editPen(k);
                    return;
                }
                pen = k;
                tool = 0;
                applyTool();
            });
            chip.setOnLongClickListener(v -> {
                editPen(k);
                return true;
            });
            penBar.addView(chip, new LinearLayout.LayoutParams(px(104), px(116)));
        }
    }

    private void editPen(int k) {
        PenDialog.show(this, pens, k, this::eyedropper, at -> {
            pen = Math.min(at, pens.size() - 1);
            tool = 0;
            fillPens();
            applyTool();
        });
    }

    private void eyedropper(java.util.function.IntConsumer done) {
        Ui.toast(this, T.s("点一下页面上想要的颜色"));
        ink.pickColor(done);
    }

    private void applyTool() {
        if (ink == null) return;
        // Eraser first: it also defines what the pen tail does.
        ink.configureEraser(eraserMode, eraserSize);
        if (tool == 0) {
            Prefs.Pen p = pens.get(pen);
            ink.setPen(p.tool, p.color, p.width);
        } else if (tool == 1) {
            ink.setEraser(eraserMode, eraserSize);
        } else if (tool == 3) {
            ink.setText();
        } else {
            ink.setLasso();
        }
        for (int i = 0; i < penBar.getChildCount(); i++) {
            View v = penBar.getChildAt(i);
            boolean on = tool == 0 && i == pen;
            if (v.isSelected() != on) {
                v.setSelected(on);
                v.invalidate();
            }
        }
        eraser.setBackground(tool == 1 ? Ui.box(this, Color.WHITE, 2, 2) : null);
        text.setBackground(tool == 3 ? Ui.box(this, Color.WHITE, 2, 2) : null);
        lasso.setBackground(tool == 2 ? Ui.box(this, Color.WHITE, 2, 2) : null);
    }

    private void eraserDialog() {
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 16);
        box.setPadding(pad, pad, pad, 0);
        String[] names = {T.s("擦到哪删到哪"), T.s("整笔删除"), T.s("圈选擦除")};
        LinearLayout modes = Ui.row(this);
        TextView[] b = new TextView[3];
        for (int i = 0; i < 3; i++) {
            int k = i;
            b[i] = Ui.button(this, names[i], v -> {
                eraserMode = InkView.Eraser.values()[k];
                for (int j = 0; j < 3; j++) Ui.selected(b[j], j == k);
            });
            Ui.selected(b[i], eraserMode.ordinal() == i);
            modes.addView(b[i], Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        }
        box.addView(modes);
        TextView t = Ui.text(this, T.s("橡皮大小 {0}", eraserSize), 15);
        box.addView(t);
        SeekBar s = new SeekBar(this);
        s.setMax(74);
        s.setProgress(eraserSize - 6);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar x, int v, boolean user) {
                eraserSize = v + 6;
                t.setText(T.s("橡皮大小 {0}", eraserSize));
            }
            @Override public void onStartTrackingTouch(SeekBar x) {}
            @Override public void onStopTrackingTouch(SeekBar x) {}
        });
        box.addView(s, Ui.lp(Ui.FILL, Ui.dp(this, 48), 0, 0));
        box.addView(Ui.text(this, T.s("笔尾橡皮使用同样的方式和大小。"), 13));
        AlertDialog d = new AlertDialog.Builder(this).setTitle(T.s("橡皮")).setView(box).setPositiveButton(T.s("完成"), null)
                .setNeutralButton(T.s("清空本页"), (x, i) -> Ui.confirm(this, T.s("清空本页？"), T.s("清空后可以撤销。"), T.s("清空"), this::clearPage)).create();
        d.setOnDismissListener(x -> {
            Prefs.get(this).edit().putInt("eraserMode", eraserMode.ordinal()).putInt("eraserSize", eraserSize).apply();
            applyTool();
        });
        d.show();
    }

    private void clearPage() {
        List<Element> all;
        synchronized (ink.lock()) { all = new ArrayList<>(session.els); }
        ink.commit(new Edit(all, new ArrayList<>()), false);
    }

    // ---- pages ----

    void openPage(int i) {
        onPaneChanged();
        if (session != null) synchronized (ink.lock()) { session.close(); }
        pageNo = Math.max(0, Math.min(i, note.pages.size() - 1));
        try {
            session = new PageSession(lib, note, note.pages.get(pageNo));
        } catch (IOException e) {
            Log.e("Mohen", "open page", e);
            new AlertDialog.Builder(this).setTitle(T.s("这一页打不开")).setMessage(T.s("{0}\n\n文件没有被改动。", e.getMessage()))
                    .setPositiveButton(T.s("返回书架"), (d, x) -> finish()).setCancelable(false).show();
            return;
        }
        panel.close();
        int every = Prefs.get(this).getInt("deepEvery", 6);
        ink.setSession(session, every > 0 && turns++ % every == every - 1);
        // The page after this one in the direction of reading is probably next.
        int next = pageNo + (pageNo < before ? -1 : 1);
        before = pageNo;
        Ui.MAIN.removeCallbacks(prepare);
        if (next >= 0 && next < note.pages.size()) {
            Note.Page p = note.pages.get(next);
            prepare = () -> ink.prepare(lib, note, p);
            Ui.MAIN.postDelayed(prepare, 600);
        }
        note.lastPage = pageNo;
        com.inkdesk.note.rec.Recorder.mark(note.uuid, session.page.id, 0);
        pageLabel.setText((pageNo + 1) + "/" + note.pages.size());
        refreshButtons();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // The page bitmaps are some 80 MB outside the Java heap, so Java sees no reason to tidy up soon. The tablet does.
        Ui.MAIN.postDelayed(() -> new Thread(() -> Runtime.getRuntime().gc(), "tidy").start(), 3000);
    }

    private int before;
    private Runnable prepare = () -> {};

    /** Past the last page a new one with the same template is added, unless the last one is still empty. */
    private void turn(int d) {
        onPaneChanged();
        if (pageNo + d < 0) return;
        if (pageNo + d >= note.pages.size()) {
            boolean empty;
            synchronized (ink.lock()) { empty = session.els.isEmpty() && session.page.asset == null; }
            if (empty) {
                Ui.toast(this, T.s("已经是最后一页"));
                return;
            }
            addPage(note.pages.size());
            return;
        }
        openPage(pageNo + d);
    }

    private void addPage(int at) {
        Note.Page p = new Note.Page();
        p.template = session.page.template;
        note.pages.add(at, p);
        lib.save(note);
        openPage(at);
    }

    void pagesChanged() {
        int i = note.pages.indexOf(session.page);
        if (i < 0) openPage(Math.min(pageNo, note.pages.size() - 1));
        else {
            pageNo = i;
            pageLabel.setText((pageNo + 1) + "/" + note.pages.size());
        }
        lib.saveQuietly(note);
    }

    void deletePages(List<Note.Page> ps) {
        note.pages.removeAll(ps);
        lib.save(note);
        lib.write(() -> { for (Note.Page p : ps) {
            lib.pages.forget(lib.pageFile(note, p));
            lib.pageFile(note, p).delete();
        } });
    }

    void copyPages(List<Note.Page> ps, Note to, int at, Runnable done) {
        Ui.work(this, T.s("复制页面"), progress -> {
            List<Note.Page> fresh = new ArrayList<>();
            for (Note.Page p : ps) {
                Note.Page q = p.copyAs(UUID.randomUUID().toString());
                List<Element> els = Exporter.elements(lib, note, p), copies = new ArrayList<>();
                for (Element e : els) {
                    Element c = e.transformed(new float[]{1, 0, 0, 1, 0, 0});
                    c.layer = Math.min(e.layer, to.layers.size() - 1);
                    copies.add(c);
                }
                if (to != note) {
                    lib.copyAssets(lib.dir(note), to, els);
                    if (p.asset != null && !lib.asset(to, p.asset).exists()) Files.copy(lib.asset(note, p.asset), lib.asset(to, p.asset));
                }
                PageLog.compact(lib.pageFile(to, q), copies);
                fresh.add(q);
            }
            return fresh;
        }, fresh -> {
            to.pages.addAll(at, fresh);
            lib.save(to);
            done.run();
            if (to != note) Ui.toast(this, T.s("已复制到《{0}》", to.title));
        });
    }

    void pickNote(String title, Consumer<Note> done) {
        List<Note> all = lib.all(false);
        all.remove(note);
        all.removeIf(n -> n.pages.isEmpty());
        all.sort((a, b) -> Long.compare(b.modified, a.modified));
        if (all.isEmpty()) {
            Ui.toast(this, T.s("没有其他笔记"));
            return;
        }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) names[i] = all.get(i).folder.isEmpty() ? all.get(i).title : all.get(i).folder + " / " + all.get(i).title;
        Ui.menu(this, title, names, i -> done.accept(all.get(i)));
    }

    // ---- menus ----

    private void insertMenu() {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (!CLIP.isEmpty()) {
            names.add(T.s("粘贴（{0} 个对象）", CLIP.size()));
            acts.add(this::paste);
        }
        boolean on = recordingHere();
        names.add(on ? T.s("■ 停止录音") : T.s("● 开始录音"));
        acts.add(() -> { if (on) stopRecording(); else RecordingsActivity.begin(this, note); });
        names.add(T.s("图片或截图"));
        acts.add(() -> pick("image/*", PICK_IMAGE));
        names.add(T.s("在后面加一页"));
        acts.add(() -> addPage(pageNo + 1));
        names.add(T.s("PDF（作为后续页面）"));
        acts.add(() -> pick("application/pdf", PICK_PDF));
        Ui.menu(this, T.s("插入"), names.toArray(new String[0]), i -> acts.get(i).run());
    }

    private void moreMenu() {
        String[] items = {rest == null ? T.s("分屏：再打开一本笔记") : T.s("分屏设置和关闭"),
                Backup.auto(this, note) ? T.s("云端备份：每 5 分钟自动") : T.s("云端备份：手动"), T.s("在本笔记中搜索"), T.s("目录和页面"), T.s("把本页手写转成文字"), T.s("全屏刷新（清残影）"), T.s("图层"), T.s("更换本页模板"), T.s("重命名笔记"), T.s("导出 PDF"), T.s("导出本页图片"), T.s("把本页发给 Claude"), T.s("把整本发给 Claude（PDF）"), T.s("录音、文字稿和提纲"), T.s("设置")};
        Ui.menu(this, note.title, items, n -> {
            if (n == 0) {
                splitMenu();
                return;
            }
            if (n == 1) {
                cloudMenu();
                return;
            }
            int i = n - 2;
            if (i == 2) {
                List<Element> page;
                synchronized (ink.lock()) { page = new ArrayList<>(session.els); }
                textFrom = null;
                panel.show(new RectF(0, 0, stage.getWidth(), 0), false, false, () -> {
                    if (!Handwriting.ready()) Handwriting.download();
                    StringBuilder s = new StringBuilder();
                    for (Element e : page) if (e instanceof TextEl) s.append(((TextEl) e).text).append('\n');
                    for (Handwriting.Line l : Handwriting.read(page)) s.append(l.best).append('\n');
                    return s.toString();
                });
                return;
            }
            switch (i > 2 ? i - 1 : i) {
                case 0: SearchActivity.open(this, note); break;
                case 1: contents(); break;
                case 2: ink.refresh(true); break;
                case 3: layersDialog(); break;
                case 4:
                    Ui.menu(this, T.s("本页模板"), T.all(Templates.NAMES), k -> {
                        session.page.template = Templates.IDS[k];
                        session.changed = true;
                        lib.save(note);
                        ink.refresh(false);
                    });
                    break;
                case 5:
                    Ui.input(this, T.s("笔记名称"), note.title, false, s -> { if (!s.isEmpty()) { lib.rename(note, s); Backup.soon(this); } });
                    break;
                case 6: Ui.work(this, T.s("导出 PDF"), p -> Exporter.exportPdf(this, lib, note), f -> Ui.toast(this, T.s("已导出到 {0}", shortPath(f)))); break;
                case 7:
                    List<Element> els;
                    synchronized (ink.lock()) { els = new ArrayList<>(session.els); }
                    Note.Page page = session.page;
                    Ui.work(this, T.s("导出图片"), p -> Exporter.exportPng(lib, note, page, els), f -> Ui.toast(this, T.s("已导出到 {0}", shortPath(f))));
                    break;
                case 8:
                    List<Element> now;
                    synchronized (ink.lock()) { now = new ArrayList<>(session.els); }
                    Note.Page shown = session.page;
                    send(T.s("{0} 第{1}页", note.title, (pageNo + 1)), ".png", f -> {
                        Bitmap b = InkPaint.thumbnail(lib, note, shown, now, shown.w);
                        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
                    });
                    break;
                case 9:
                    send(note.title, ".pdf", f -> {
                        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { Exporter.pdf(this, lib, note, o); }
                    });
                    break;
                case 10: RecordingsActivity.open(this, note, null, -1, null); break;
                default: startActivity(new Intent(this, SettingsActivity.class));
            }
        });
    }

    /** The PDF's own table of contents; without one, the page overview. */
    private void contents() {
        Runnable pages = () -> new PagesDialog(this, lib, note, pageNo).show();
        Note.Page here = session.page;
        if (!here.isPdf()) {
            pages.run();
            return;
        }
        Ui.work(this, T.s("读取目录"), p -> PdfText.outline(lib.asset(note, here.asset)), o -> {
            if (o.isEmpty()) {
                pages.run();
                return;
            }
            String[] names = new String[o.size() + 1];
            names[0] = T.s("▦ 页面缩略图和管理…");
            for (int i = 1; i < names.length; i++) {
                Object[] x = o.get(i - 1);
                StringBuilder s = new StringBuilder();
                for (int k = 0; k < (int) x[0]; k++) s.append(T.s("　"));
                names[i] = T.s("{0}{1}　{2}", s, String.valueOf(x[1]), ((int) x[2] + 1));
            }
            Ui.menu(this, T.s("目录"), names, i -> {
                if (i == 0) {
                    pages.run();
                    return;
                }
                // Pages may have been moved or added since the import.
                for (int k = 0; k < note.pages.size(); k++) {
                    Note.Page q = note.pages.get(k);
                    if (here.asset.equals(q.asset) && q.pdfPage == (int) o.get(i - 1)[2]) {
                        openPage(k);
                        return;
                    }
                }
                Ui.toast(this, T.s("这一页已不在笔记里"));
            });
        });
    }

    private interface Maker { void write(File f) throws IOException; }

    /** Hands a file to claude.ai in the browser, or to an app of the user's choice. There the user still has to press send. */
    private void send(String name, String ext, Maker m) {
        Ui.work(this, T.s("准备发送"), p -> {
            File f = NotesProvider.newShare(this, name, ext);
            m.write(f);
            return f;
        }, f -> {
            Uri u = NotesProvider.share(f);
            Intent i = new Intent(Intent.ACTION_SEND).setType(ext.equals(".pdf") ? "application/pdf" : "image/png")
                    .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri(f.getName(), u));
            try {
                startActivity(new Intent(i).setPackage("com.inkdesk.claudeweb"));
            } catch (android.content.ActivityNotFoundException e) {
                startActivity(Intent.createChooser(i, T.s("发送到")));
            }
        });
    }

    private void sendSelection(List<Element> sel) {
        RectF a = new RectF(sel.get(0).l, sel.get(0).t, sel.get(0).r, sel.get(0).b);
        for (Element e : sel) a.union(e.l, e.t, e.r, e.b);
        a.inset(-30, -30);
        send(T.s("{0} 选中内容", note.title), ".png", f -> {
            float s = Math.min(1.5f, 2400 / Math.max(a.width(), a.height()));
            Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(a.width() * s)), Math.max(1, Math.round(a.height() * s)), Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.scale(s, s);
            c.translate(-a.left, -a.top);
            InkPaint.draw(c, sel, lib, note, null);
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
        });
    }

    static String shortPath(File f) { return f.getPath().replaceFirst("^/storage/emulated/0/", ""); }

    private void layersDialog() {
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 16);
        box.setPadding(pad, pad, pad, 0);
        AlertDialog[] d = new AlertDialog[1];
        Runnable changed = () -> {
            session.changed = true;
            lib.save(note);
            ink.refresh(false);
            d[0].dismiss();
            layersDialog();
        };
        for (int i = note.layers.size() - 1; i >= 0; i--) {
            int k = i;
            Note.Layer l = note.layers.get(i);
            LinearLayout r = Ui.row(this);
            TextView name = Ui.button(this, l.name, v -> {
                ink.clearSelection();
                synchronized (ink.lock()) { ink.activeLayer = k; }
                d[0].dismiss();
            });
            Ui.selected(name, ink.activeLayer == i);
            r.addView(name, Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
            r.addView(Ui.button(this, l.visible ? T.s("显示中") : T.s("已隐藏"), v -> {
                l.visible = !l.visible;
                changed.run();
            }), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3)));
            r.addView(Ui.button(this, T.s("改名"), v -> Ui.input(this, T.s("图层名称"), l.name, false, s -> {
                if (s.isEmpty()) return;
                l.name = s;
                changed.run();
            })), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3)));
            box.addView(r);
        }
        box.addView(Ui.text(this, T.s("写字、擦除和套索只作用于黑底的当前图层。图层对整本笔记生效。"), 13));
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(T.s("图层")).setView(box).setPositiveButton(T.s("关闭"), null);
        if (note.layers.size() < 6) b.setNeutralButton(T.s("新建图层"), (x, i) -> {
            note.layers.add(new Note.Layer(T.s("图层 {0}", (note.layers.size() + 1))));
            synchronized (ink.lock()) { ink.activeLayer = note.layers.size() - 1; }
            session.changed = true;
            lib.save(note);
            layersDialog();
        });
        if (note.layers.size() > 1) b.setNegativeButton(T.s("合并最上层"), (x, i) -> Ui.confirm(this, T.s("合并图层？"),
                T.s("把最上面的「{0}」并入下面一层，不能撤销。", note.layers.get(note.layers.size() - 1).name), T.s("合并"), this::mergeTopLayer));
        d[0] = b.show();
    }

    private void mergeTopLayer() {
        int top = note.layers.size() - 1;
        synchronized (ink.lock()) { session.close(); }
        Ui.work(this, T.s("合并图层"), p -> {
            for (Note.Page q : note.pages) {
                List<Element> els = Exporter.elements(lib, note, q);
                long z = 0;
                boolean any = false;
                for (Element e : els) if (e.layer == top - 1) z = Math.max(z, e.z + 1);
                for (Element e : els) {
                    if (e.layer != top) continue;
                    e.layer = top - 1;
                    e.z += z;
                    any = true;
                }
                if (any) lib.io.submit(() -> { PageLog.compact(lib.pageFile(note, q), els); return null; }).get();
            }
            return true;
        }, ok -> {
            note.layers.remove(top);
            lib.save(note);
            session = null;
            openPage(pageNo);
        });
    }

    // ---- insert ----

    private void pick(String type, int code) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type), code);
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (code == PICK_FONT) {
            addFont(u);
            return;
        }
        float[] at = ink.visibleCenter();
        if (code == PICK_IMAGE) {
            Ui.work(this, T.s("插入图片"), p -> Importer.image(this, lib, note, u, at), this::addAndSelect);
        } else {
            Ui.work(this, T.s("导入 PDF"), p -> Importer.pdfPages(this, lib, note, u), ps -> {
                note.pages.addAll(pageNo + 1, ps);
                lib.save(note);
                openPage(pageNo + 1);
            });
        }
    }

    private void addAndSelect(Element e) {
        List<Element> l = new ArrayList<>();
        synchronized (ink.lock()) { l.add(session.place(e, ink.activeLayer)); }
        replace(new ArrayList<>(), l);
    }

    private void replace(List<Element> old, List<Element> now) {
        if (tool != 3) tool = 2;
        applyTool();
        ink.commit(new Edit(old, now), true);
    }

    // ---- text boxes ----

    @Override
    public void onText(TextEl at, RectF box) {
        // Not over another window, and not for a page that is being left.
        if (isFinishing() || !hasWindowFocus() || session == null) return;
        editText(at, box);
    }

    private static float widest(String s, String font, float size, float limit) {
        StaticLayout l = InkPaint.layout(s, Color.BLACK, size, (int) limit, font);
        float w = 1;
        for (int i = 0; i < l.getLineCount(); i++) w = Math.max(w, l.getLineWidth(i));
        return (float) Math.ceil(w) + 4;
    }

    private static TextEl text(String s, String font, int color, float size, float w, float[] m) {
        return new TextEl(s, color, size, w, InkPaint.layout(s, color, size, (int) w, font).getHeight(), m, font);
    }

    /** The same box with other words, another font or size. A width that was drawn stays; otherwise the box fits its text. */
    private TextEl refit(TextEl old, String s, String font, float size) {
        float k = (float) Math.hypot(old.m[0], old.m[1]), room = old.m[1] == 0 ? (session.page.w - 20 - old.l) / Math.max(0.05f, k) : 1500;
        boolean drawn = Math.abs(widest(old.text, old.font, old.size, 20_000) - old.w) > 6;
        float w = drawn ? old.w : widest(s, font, size, Math.max(old.w, room));
        return old.like(text(s, font, old.color, size, w, old.m));
    }

    private void editText(TextEl old, RectF box) {
        // What is being typed survives a crash and is offered again.
        Ui.input(this, old == null ? T.s("文本框") : T.s("修改文字"), old == null ? Prefs.get(this).getString("draft", "") : old.text, true, s -> {
            if (s.isEmpty() || session == null) return;
            if (old != null) {
                replace(one(old), one(refit(old, s, old.font, old.size)));
                return;
            }
            String font = Prefs.get(this).getString("textFont", "");
            float size = Prefs.get(this).getInt("textSize", 52), pw = session.page.w, x = box.left, y = box.top;
            float w = box.width() > 0 ? Math.max(box.width(), size * 1.5f) : widest(s, font, size, Math.max(Math.min(400, pw - 20), pw - x - 20));
            TextEl t = text(s, font, Prefs.get(this).getInt("textColor", Color.BLACK), size, w, new float[]{1, 0, 0, 1, 0, 0});
            // The first line is where the page was tapped.
            if (box.width() == 0) y -= size * 0.6f;
            x = Math.max(10, Math.min(pw - w - 10, x));
            y = Math.max(10, Math.min(session.page.h - t.h - 10, y));
            addAndSelect(text(s, font, t.color, size, w, new float[]{1, 0, 0, 1, x, y}));
        });
    }

    /** What a font chosen from the files is for; null when its dialog is gone. */
    private java.util.function.Consumer<String> fontAdded;

    private void addFont(Uri u) {
        Ui.work(this, T.s("导入字体"), p -> {
            String name = Importer.displayName(this, u).replaceAll("[\\\\/:*?\"<>|]", "_");
            java.io.File dir = InkPaint.fontDir, tmp = new java.io.File(dir, ".new");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(T.s("存不下字体"));
            try (java.io.InputStream in = getContentResolver().openInputStream(u); java.io.OutputStream out = new java.io.FileOutputStream(tmp)) {
                byte[] b = new byte[65536];
                long all = 0;
                for (int n; (n = in.read(b)) > 0; out.write(b, 0, n)) if ((all += n) > 80_000_000) throw new IOException(T.s("字体文件太大"));
            } catch (IOException e) {
                tmp.delete();
                throw e;
            }
            if (InkPaint.fontFile(tmp) == null || !name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(ttf|otf|ttc)")) {
                tmp.delete();
                throw new IOException(T.s("这不是能用的字体文件。请选 .ttf 或 .otf"));
            }
            java.io.File f = new java.io.File(dir, name);
            if (!f.exists() && !tmp.renameTo(f)) throw new IOException(T.s("存不下字体"));
            tmp.delete();
            return "file:" + name;
        }, font -> {
            if (fontAdded != null) fontAdded.accept(font);
            else Ui.toast(this, T.s("字体已导入"));
        });
    }

    /** Font, size and colour: of the next text boxes, or of one that is there. */
    private void textDialog(TextEl old) {
        android.content.SharedPreferences prefs = Prefs.get(this);
        String fontWas = old == null ? prefs.getString("textFont", "") : old.font;
        int sizeWas = old == null ? prefs.getInt("textSize", 52) : Math.round(old.size), colorWas = old == null ? prefs.getInt("textColor", Color.BLACK) : old.color;
        String[] font = {fontWas.replace("*", "")};
        boolean[] bold = {fontWas.endsWith("*")};
        int[] size = {sizeWas}, color = {colorWas};
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 16);
        box.setPadding(pad, pad, pad, 0);

        TextView sample = Ui.text(this, T.s("文字 Text 123"), 20);
        sample.setGravity(Gravity.CENTER);
        sample.setSingleLine(true);
        box.addView(sample, Ui.lp(Ui.FILL, Ui.dp(this, 76), 0, 0));
        LinearLayout fonts = Ui.row(this);
        HorizontalScrollView all = new HorizontalScrollView(this);
        all.setHorizontalScrollBarEnabled(false);
        all.addView(fonts);
        box.addView(all);
        LinearLayout steps = Ui.row(this);
        String[] names = {T.s("小"), T.s("中"), T.s("大"), T.s("特大")};
        int[] sizes = {36, 52, 76, 110};
        TextView[] b = new TextView[4];
        TextView t = Ui.text(this, "", 15);
        SeekBar s = new SeekBar(this);
        List<String> keys = new ArrayList<>();
        List<TextView> chips = new ArrayList<>();
        TextView heavy = Ui.button(this, T.s("粗体"), null);
        Runnable show = () -> {
            for (int i = 0; i < chips.size(); i++) Ui.selected(chips.get(i), keys.get(i).equals(font[0]));
            Ui.selected(heavy, bold[0]);
            for (int i = 0; i < 4; i++) Ui.selected(b[i], sizes[i] == size[0]);
            t.setText(T.s("字号 {0}", size[0]));
            sample.setTypeface(InkPaint.typeface(font[0] + (bold[0] ? "*" : "")));
            sample.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Math.min(size[0], 120));
            sample.setTextColor(color[0]);
        };
        heavy.setOnClickListener(v -> {
            bold[0] = !bold[0];
            show.run();
        });
        Runnable list = () -> {
            fonts.removeAllViews();
            keys.clear();
            chips.clear();
            keys.addAll(java.util.Arrays.asList("", "serif", "mono"));
            String[] own = InkPaint.fontDir.list((d, n) -> !n.startsWith("."));
            if (own != null) {
                java.util.Arrays.sort(own);
                for (String n : own) keys.add("file:" + n);
            }
            for (String k : keys) {
                TextView v = Ui.button(this, k.isEmpty() ? T.s("黑体") : k.equals("serif") ? T.s("宋体") : k.equals("mono") ? T.s("等宽") : k.substring(5).replaceAll("\\.[^.]*$", ""), x -> {
                    font[0] = k;
                    show.run();
                });
                v.setTypeface(InkPaint.typeface(k));
                chips.add(v);
                fonts.addView(v, Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3)));
            }
            fonts.addView(Ui.button(this, T.s("＋ 导入字体"), v -> pick("*/*", PICK_FONT)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3)));
        };
        for (int i = 0; i < 4; i++) {
            int k = i;
            b[i] = Ui.button(this, names[i], v -> s.setProgress(sizes[k] - 20));
            steps.addView(b[i], Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        }
        steps.addView(heavy, Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        box.addView(steps);
        box.addView(t);
        s.setMax(180);
        s.setProgress(size[0] - 20);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar x, int v, boolean user) {
                size[0] = v + 20;
                show.run();
            }
            @Override public void onStartTrackingTouch(SeekBar x) {}
            @Override public void onStopTrackingTouch(SeekBar x) {}
        });
        box.addView(s, Ui.lp(Ui.FILL, Ui.dp(this, 48), 0, 0));
        List<TextView> cells = new ArrayList<>();
        for (int r = 0; r < Prefs.INK.length / 6; r++) {
            LinearLayout row = Ui.row(this);
            for (int i = 0; i < 6; i++) {
                int c = Prefs.INK[r * 6 + i];
                TextView v = Ui.text(this, (c & 0xFFFFFF) == (color[0] & 0xFFFFFF) ? "✓" : "", 20);
                v.setTextColor(Color.WHITE);
                v.setGravity(Gravity.CENTER);
                v.setBackground(Ui.box(this, c, 0.7f, 6));
                v.setOnClickListener(x -> {
                    color[0] = Prefs.sameOpacity(c, color[0]);
                    for (int q = 0; q < cells.size(); q++) cells.get(q).setText(Prefs.INK[q] == c ? "✓" : "");
                    show.run();
                });
                cells.add(v);
                row.addView(v, Ui.lp(0, Ui.dp(this, 46), 1, Ui.dp(this, 4)));
            }
            box.addView(row);
        }
        TextView clear = Ui.text(this, T.s("不透明度 {0}%", Prefs.opacity(color[0])), 15);
        clear.setPadding(0, Ui.dp(this, 8), 0, 0);
        box.addView(clear);
        SeekBar fade = new SeekBar(this);
        opacityBar(fade, Prefs.opacity(color[0]), v -> {
            color[0] = Prefs.withOpacity(color[0], v);
            clear.setText(T.s("不透明度 {0}%", v));
            show.run();
        });
        box.addView(fade, Ui.lp(Ui.FILL, Ui.dp(this, 48), 0, 0));
        if (old == null) box.addView(Ui.text(this, T.s("点一下页面开始打字，或拖出一个框。点已有的文字可以修改。"), 13));
        list.run();
        show.run();
        fontAdded = f -> {
            font[0] = f;
            list.run();
            show.run();
        };
        android.widget.ScrollView page = new android.widget.ScrollView(this);
        page.addView(box);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(old == null ? T.s("文本框") : T.s("字体和字号")).setView(page).setPositiveButton(T.s("完成"), null).create();
        d.setOnDismissListener(x -> {
            fontAdded = null;
            String f = font[0] + (bold[0] ? "*" : "");
            if (old == null) {
                prefs.edit().putString("textFont", f).putInt("textSize", size[0]).putInt("textColor", color[0]).apply();
            } else if ((size[0] != sizeWas || color[0] != colorWas || !f.equals(fontWas)) && session != null && session.els.contains(old)) {
                TextEl n = refit(old, old.text, f, size[0]);
                replace(one(old), one(old.like(new TextEl(n.text, color[0], n.size, n.w, n.h, n.m, f))));
            }
        });
        d.show();
    }

    /** Puts text on the page as a movable text box, below what it came from. */
    private void putText(String s) {
        float size = 40, w = Math.min(session.page.w * 0.8f, 1200);
        StaticLayout l = InkPaint.layout(s, Color.BLACK, size, (int) w);
        float used = 1;
        for (int i = 0; i < l.getLineCount(); i++) used = Math.max(used, l.getLineWidth(i));
        used = (float) Math.ceil(used) + 4;
        float h = InkPaint.layout(s, Color.BLACK, size, (int) used).getHeight();
        RectF a = textFrom;
        float x = a == null ? ink.visibleCenter()[0] - used / 2 : a.left, y = a == null ? ink.visibleCenter()[1] - h / 2 : a.bottom + 24;
        x = Math.max(10, Math.min(session.page.w - used - 10, x));
        y = Math.max(10, Math.min(session.page.h - h - 10, y));
        addAndSelect(new TextEl(s, Color.BLACK, size, used, h, new float[]{1, 0, 0, 1, x, y}));
    }

    /** Page area the text in the panel came from. */
    private RectF textFrom;

    private String read(List<Element> sel) throws IOException {
        StringBuilder s = new StringBuilder();
        for (Element e : sel) if (e instanceof TextEl) s.append(((TextEl) e).text).append('\n');
        for (Handwriting.Line l : Handwriting.read(sel)) s.append(l.best).append('\n');
        return SearchText.flow(s.toString());
    }

    private void readSelection(List<Element> sel, boolean translate) {
        RectF f = ink.selectionFrame();
        textFrom = new RectF(Float.MAX_VALUE, Float.MAX_VALUE, 0, 0);
        for (Element e : sel) {
            textFrom.left = Math.min(textFrom.left, e.l);
            textFrom.top = Math.min(textFrom.top, e.t);
            textFrom.right = Math.max(textFrom.right, e.r);
            textFrom.bottom = Math.max(textFrom.bottom, e.b);
        }
        ink.clearSelection();
        Ui.MAIN.post(() -> panel.show(f == null ? new RectF() : f, translate, false, () -> {
            if (!Handwriting.ready()) Handwriting.download();
            return read(sel);
        }));
    }

    @Override
    public void onMarked(Stroke s) {
        Note.Page p = session.page;
        if (!p.isPdf() || !Prefs.on(this, "markTranslate", T.lang().equals("zh"))) return;
        textFrom = new RectF(s.l, s.t, s.r, s.b);
        panel.show(ink.toView(textFrom), true, true, () -> PdfText.under(lib.asset(note, p.asset), p.pdfPage, p.w, p.h, s));
    }

    @Override
    public void onLassoEmpty(float[] poly) {
        Note.Page p = session.page;
        if (!p.isPdf()) return;
        textFrom = new RectF(poly[0], poly[1], poly[0], poly[1]);
        for (int i = 3; i < poly.length; i += 3) textFrom.union(poly[i], poly[i + 1]);
        panel.show(ink.toView(textFrom), false, true, () -> PdfText.inside(lib.asset(note, p.asset), p.pdfPage, p.w, p.h, poly));
    }

    // ---- selection ----

    @Override
    public void onSelectionChanged() {
        if (selMenu != null) stage.removeView(selMenu);
        selMenu = null;
        panel.close();
        RectF f = ink.selectionFrame();
        List<Element> sel = ink.selection();
        if (f == null || sel.isEmpty()) {
            ink.cover("selection", null, null);
            return;
        }
        LinearLayout m = Ui.row(this);
        item(m, T.s("复制"), () -> { copySelection(sel); ink.clearSelection(); });
        item(m, T.s("剪切"), () -> { copySelection(sel); ink.commit(new Edit(sel, new ArrayList<>()), false); });
        item(m, T.s("删除"), () -> ink.commit(new Edit(sel, new ArrayList<>()), false));
        item(m, T.s("再来一份"), () -> {
            List<Element> l = new ArrayList<>();
            synchronized (ink.lock()) {
                for (Element e : sel) l.add(session.place(e.transformed(new float[]{1, 0, 0, 1, 50, 50}), ink.activeLayer));
            }
            replace(new ArrayList<>(), l);
        });
        boolean strokes = false;
        for (Element e : sel) strokes |= e instanceof Stroke || e instanceof TextEl;
        TextEl one = sel.size() == 1 && sel.get(0) instanceof TextEl ? (TextEl) sel.get(0) : null;
        if (one != null) {
            item(m, T.s("改字"), () -> editText(one, null));
            item(m, T.s("字体字号"), () -> textDialog(one));
            item(m, T.s("颜色"), () -> colorMenu(sel));
            item(m, T.s("翻译"), () -> readSelection(sel, true));
        } else if (strokes) {
            item(m, T.s("转文字"), () -> readSelection(sel, false));
            item(m, T.s("翻译"), () -> readSelection(sel, true));
            item(m, T.s("颜色"), () -> colorMenu(sel));
            item(m, T.s("变细"), () -> restyle(sel, null, 0.8f));
            item(m, T.s("变粗"), () -> restyle(sel, null, 1.25f));
        }
        boolean fades = false;
        for (Element e : sel) fades |= e instanceof ImageEl || e instanceof TextEl;
        if (fades) item(m, T.s("透明度"), () -> opacityDialog(sel));
        if (sel.size() == 1 && sel.get(0) instanceof SoundEl) item(m, T.s("播放"), () -> { ink.clearSelection(); onSound((SoundEl) sel.get(0)); });
        else if (!note.recordings.isEmpty()) item(m, T.s("听录音"), () -> listen(sel));
        item(m, T.s("发给 Claude"), () -> sendSelection(sel));
        if (sel.size() == 1 && sel.get(0) instanceof ImageEl) item(m, T.s("裁剪"), () -> crop((ImageEl) sel.get(0)));

        if (note.layers.size() > 1) item(m, T.s("移到图层"), () -> {
            String[] names = new String[note.layers.size()];
            for (int i = 0; i < names.length; i++) names[i] = note.layers.get(i).name;
            Ui.menu(this, T.s("移到哪个图层？"), names, k -> {
                List<Element> l = new ArrayList<>();
                synchronized (ink.lock()) {
                    for (Element e : sel) l.add(session.place(e.transformed(new float[]{1, 0, 0, 1, 0, 0}), k));
                    ink.activeLayer = k;
                }
                replace(sel, l);
            });
        });
        showMenu(m, f);
    }

    /** Floats the entries next to the selection, in as many rows as the screen needs. */
    private void showMenu(LinearLayout entries, RectF f) {
        int W = stage.getWidth(), H = stage.getHeight(), most = W - 16 - 2 * px(6), used = 0;
        LinearLayout m = Ui.column(this), row = null;
        m.setBackground(Ui.box(this, Color.WHITE, 1.5f, 6));
        m.setPadding(px(6), px(6), px(6), px(6));
        while (entries.getChildCount() > 0) {
            View v = entries.getChildAt(0);
            entries.removeViewAt(0);
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            if (row == null || used + v.getMeasuredWidth() > most) {
                m.addView(row = Ui.row(this));
                used = 0;
            }
            used += v.getMeasuredWidth();
            row.addView(v);
        }
        m.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int w = m.getMeasuredWidth(), h = m.getMeasuredHeight();
        int x = Math.round(Math.max(8, Math.min(W - w - 8, f.centerX() - w / 2f)));
        int y = Math.round(f.top - h - 50 > 0 ? f.top - h - 50 : f.bottom + 50 + h < H ? f.bottom + 50 : 8);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = x;
        lp.topMargin = y;
        stage.addView(m, lp);
        selMenu = m;
        ink.cover("selection", m, new Rect(x, y, x + w, y + h));
    }

    private void item(LinearLayout m, String s, Runnable r) {
        TextView t = Ui.text(this, s, 15);
        t.setPadding(px(24), px(20), px(24), px(20));
        t.setSingleLine();
        t.setOnClickListener(v -> r.run());
        m.addView(t);
    }

    private void copySelection(List<Element> sel) {
        CLIP.clear();
        CLIP.addAll(sel);
        clipFrom = lib.dir(note);
        Ui.toast(this, T.s("已复制，可在任何笔记里从“插入”粘贴"));
    }

    private void paste() {
        List<Element> src = new ArrayList<>(CLIP);
        File from = clipFrom;
        float[] c = ink.visibleCenter();
        Ui.work(this, T.s("粘贴"), p -> {
            lib.copyAssets(from, note, src);
            return true;
        }, ok -> {
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
            for (Element e : src) {
                x0 = Math.min(x0, e.l); y0 = Math.min(y0, e.t); x1 = Math.max(x1, e.r); y1 = Math.max(y1, e.b);
            }
            float[] m = {1, 0, 0, 1, c[0] - (x0 + x1) / 2, c[1] - (y0 + y1) / 2};
            List<Element> l = new ArrayList<>();
            synchronized (ink.lock()) { for (Element e : src) l.add(session.place(e.transformed(m), ink.activeLayer)); }
            replace(new ArrayList<>(), l);
        });
    }

    private void colorMenu(List<Element> sel) {
        boolean marker = true;
        for (Element e : sel) if (e instanceof Stroke) marker &= ((Stroke) e).tool == Stroke.MARKER; else marker = false;
        int[] palette = marker ? Prefs.MARK : Prefs.INK;
        LinearLayout box = Ui.column(this);
        box.setPadding(24, 24, 24, 24);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(T.s("颜色")).setView(box).setNegativeButton(T.s("取消"), null).create();
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(this);
            for (int i = 0; i < 6; i++) {
                int color = palette[r * 6 + i];
                View v = new View(this);
                v.setBackground(Ui.box(this, color, 0.7f, 6));
                v.setOnClickListener(x -> {
                    d.dismiss();
                    restyle(sel, color, 1);
                });
                row.addView(v, Ui.lp(0, Ui.dp(this, 46), 1, Ui.dp(this, 4)));
            }
            box.addView(row);
        }
        LinearLayout more = Ui.row(this);
        int first = sel.get(0) instanceof Stroke ? ((Stroke) sel.get(0)).color : sel.get(0) instanceof TextEl ? ((TextEl) sel.get(0)).color : Color.BLACK;
        more.addView(Ui.button(this, T.s("调色盘…"), v -> {
            d.dismiss();
            ColorPicker.show(this, first, this::eyedropper, null, k -> restyle(sel, k, 1));
        }), Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        more.addView(Ui.button(this, T.s("从页面吸取"), v -> {
            d.dismiss();
            eyedropper(k -> restyle(sel, k, 1));
        }), Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        box.addView(more);
        TextView t = Ui.text(this, T.s("不透明度"), 15);
        t.setPadding(0, 20, 0, 0);
        box.addView(t);
        LinearLayout steps = Ui.row(this);
        for (int a : new int[]{100, 80, 60, 40, 20}) steps.addView(Ui.button(this, a + "%", v -> {
            d.dismiss();
            fade(sel, a);
        }), Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        box.addView(steps);
        d.show();
    }

    private static int opacity(Element e) {
        return e instanceof ImageEl ? Math.round(((ImageEl) e).alpha / 2.55f) : e instanceof TextEl ? Prefs.opacity(((TextEl) e).color) : e instanceof Stroke ? Prefs.opacity(((Stroke) e).color) : 100;
    }

    /** Pictures and text boxes, and the strokes selected with them. The page changes once, when the dialog is closed. */
    private void opacityDialog(List<Element> sel) {
        int was = 100;
        for (Element e : sel) if (e instanceof ImageEl || e instanceof TextEl) was = opacity(e);
        int start = was;
        int[] now = {was};
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 16);
        box.setPadding(pad, pad, pad, 0);

        // What was selected, over a few words, so that it shows what comes through.
        List<Element> solid = new ArrayList<>();
        faded(sel, 100, new ArrayList<>(), solid);
        RectF r = new RectF(solid.get(0).l, solid.get(0).t, solid.get(0).r, solid.get(0).b);
        for (Element e : solid) r.union(e.l, e.t, e.r, e.b);
        float k = Math.min(1, Math.min(px(900) / Math.max(1, r.width()), px(420) / Math.max(1, r.height())));
        Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(r.width() * k)), Math.max(1, Math.round(r.height() * k)), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        c.scale(k, k);
        c.translate(-r.left, -r.top);
        InkPaint.draw(c, solid, lib, note, null);
        FrameLayout stack = new FrameLayout(this);
        TextView behind = Ui.text(this, T.s("下面的字迹 abc 123"), 24);
        behind.setGravity(Gravity.CENTER);
        behind.setSingleLine(true);
        stack.addView(behind, new FrameLayout.LayoutParams(Ui.FILL, Ui.FILL));
        android.widget.ImageView top = new android.widget.ImageView(this);
        top.setImageBitmap(b);
        top.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        stack.addView(top, new FrameLayout.LayoutParams(Ui.FILL, Ui.FILL));
        box.addView(stack, Ui.lp(Ui.FILL, Math.max(px(140), b.getHeight() + px(20)), 0, 0));

        TextView t = Ui.text(this, "", 15);
        SeekBar s = new SeekBar(this);
        int[] steps = {100, 80, 60, 40, 20};
        TextView[] chips = new TextView[steps.length];
        Runnable show = () -> {
            t.setText(T.s("不透明度 {0}%", now[0]));
            top.setImageAlpha(Math.round(now[0] * 2.55f));
            for (int i = 0; i < chips.length; i++) Ui.selected(chips[i], steps[i] == now[0]);
        };
        LinearLayout row = Ui.row(this);
        for (int i = 0; i < steps.length; i++) {
            int v = steps[i];
            chips[i] = Ui.button(this, v + "%", x -> s.setProgress(v / 5 - 1));
            row.addView(chips[i], Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 3)));
        }
        box.addView(row);
        box.addView(t);
        opacityBar(s, now[0], v -> {
            now[0] = v;
            show.run();
        });
        box.addView(s, Ui.lp(Ui.FILL, Ui.dp(this, 48), 0, 0));
        show.run();
        new AlertDialog.Builder(this).setTitle(T.s("透明度")).setView(box).setNegativeButton(T.s("取消"), null)
                .setPositiveButton(T.s("完成"), (d, i) -> {
                    if (now[0] != start && session != null && session.els.containsAll(sel)) fade(sel, now[0]);
                }).show();
    }

    /** 5% to 100%, in steps of 5 like the pens: nothing on the page can become invisible. */
    private static void opacityBar(SeekBar s, int percent, java.util.function.IntConsumer changed) {
        s.setMax(19);
        s.setProgress(Math.max(0, Math.round(percent / 5f) - 1));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar x, int v, boolean user) { changed.accept((v + 1) * 5); }
            @Override public void onStartTrackingTouch(SeekBar x) {}
            @Override public void onStopTrackingTouch(SeekBar x) {}
        });
    }

    private void fade(List<Element> sel, int percent) {
        List<Element> old = new ArrayList<>(), now = new ArrayList<>();
        faded(sel, percent, old, now);
        replace(old, now);
    }

    private static void faded(List<Element> sel, int percent, List<Element> old, List<Element> now) {
        for (Element e : sel) {
            if (e instanceof Stroke) now.add(((Stroke) e).with(Prefs.withOpacity(((Stroke) e).color, percent), 1));
            else if (e instanceof TextEl) {
                TextEl t = (TextEl) e;
                now.add(t.like(new TextEl(t.text, Prefs.withOpacity(t.color, percent), t.size, t.w, t.h, t.m, t.font)));
            } else if (e instanceof ImageEl) now.add(((ImageEl) e).faded(Math.round(percent * 2.55f)));
            else continue;
            old.add(e);
        }
    }

    private void restyle(List<Element> sel, Integer color, float width) {
        List<Element> old = new ArrayList<>(), now = new ArrayList<>(), keep = new ArrayList<>();
        for (Element e : sel) {
            if (e instanceof Stroke) {
                Stroke s = (Stroke) e;
                now.add(s.with(color == null ? s.color : Prefs.sameOpacity(color, s.color), width));
            } else if (e instanceof TextEl && color != null) {
                TextEl t = (TextEl) e;
                now.add(t.like(new TextEl(t.text, Prefs.sameOpacity(color, t.color), t.size, t.w, t.h, t.m, t.font)));
            } else {
                keep.add(e);
                continue;
            }
            old.add(e);
        }
        replace(old, now);
    }

    private void crop(ImageEl im) {
        Bitmap b = InkPaint.image(lib.asset(note, im.asset));
        if (b == null) return;
        CropView v = new CropView(this, b, new RectF(im.cl, im.ct, im.cr, im.cb));
        FrameLayout f = new FrameLayout(this);
        f.addView(v, new FrameLayout.LayoutParams(Ui.FILL, Math.min(px(1300), getResources().getDisplayMetrics().heightPixels / 2)));
        new AlertDialog.Builder(this).setTitle(T.s("裁剪（拖动边和角）")).setView(f)
                .setPositiveButton(T.s("完成"), (d, i) -> {
                    RectF c = v.crop;
                    replace(one(im), one(im.cropped(Math.round(c.left), Math.round(c.top), Math.round(c.right), Math.round(c.bottom))));
                })
                .setNeutralButton(T.s("恢复原图"), (d, i) -> replace(one(im), one(im.cropped(0, 0, b.getWidth(), b.getHeight()))))
                .setNegativeButton(T.s("取消"), null).show();
    }

    private static List<Element> one(Element e) {
        List<Element> l = new ArrayList<>();
        l.add(e);
        return l;
    }

    // ---- InkView.Host ----

    @Override public void onSwipe(int d) { turn(d); }
    @Override public void onTapGesture(boolean isRedo) { ink.undo(isRedo); }

    @Override
    public void onInkChanged() {
        refreshButtons();
        panel.close();
        Ui.MAIN.removeCallbacks(showSaved);
        Ui.MAIN.postDelayed(showSaved, 1200);
    }

    private void showWarning(String err) {
        boolean show = err != null;
        if (show) warning.setText(T.s("保存失败：{0}。请检查存储空间，不要继续书写。没存上的笔迹会自动重试。", err));
        if (show != (warning.getVisibility() == View.VISIBLE)) {
            warning.setVisibility(show ? View.VISIBLE : View.GONE);
            // Where it ends up is known after the next layout.
            Ui.MAIN.postDelayed(() -> {
                boolean on = warning.getVisibility() == View.VISIBLE && warning.getWidth() > 0;
                ink.cover("warning", on ? warning : null, on ? new Rect(warning.getLeft(), warning.getTop(), warning.getRight(), warning.getBottom()) : null);
            }, 200);
        }
    }

    /** Confirms the save once the pen rests. The text only changes with the minute, which spares the panel. */
    private final Runnable showSaved = () -> lib.io.execute(() -> {
        // Runs after every write queued so far, so the time shown is the truth.
        String err = lib.saveError;
        String s = err == null ? T.s("已保存 {0}", new java.text.SimpleDateFormat("HH:mm", T.locale()).format(new java.util.Date())) : T.s("未保存！");
        Ui.MAIN.post(() -> {
            // While recording, the line shows that instead; a failure is always shown.
            if ((err != null || !recordingHere()) && !s.contentEquals(saved.getText())) saved.setText(s);
            showWarning(err);
            if (err != null) Ui.MAIN.postDelayed(this.showSaved, 4000);
        });
    });

    private void refreshButtons() {
        boolean u, r;
        synchronized (ink.lock()) {
            u = session.canUndo();
            r = session.canRedo();
        }
        // Only touch the views on a real change: every toolbar redraw costs a panel update.
        if (undo.isEnabled() != u) { undo.setEnabled(u); undo.setImageAlpha(u ? 255 : 80); }
        if (redo.isEnabled() != r) { redo.setEnabled(r); redo.setImageAlpha(r ? 255 : 80); }
    }
}
