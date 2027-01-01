package com.inkdesk.note.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.text.StaticLayout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.R;
import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.io.Exporter;
import com.inkdesk.note.io.Importer;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.model.PageLog;
import com.inkdesk.note.model.TextEl;
import com.inkdesk.note.rec.Outline;
import com.inkdesk.note.rec.Recorder;
import com.inkdesk.note.rec.Recording;
import com.inkdesk.note.rec.Speech;
import com.inkdesk.note.search.SearchText;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** The recordings of one note: listen, read the transcript, see its outline, and take either into the note. */
public class RecordingsActivity extends Activity {
    private static final int PICK_SOUND = 1;

    /** One row: a heading, or something said at a time. */
    private static final class Row {
        long t = -1;
        String text;
        boolean head;
    }

    private Library lib;
    private Note note;
    private Recording rec;
    private Recording.Data data = new Recording.Data();
    private Outline outline;
    private boolean showOutline;
    private List<Row> rows = new ArrayList<>();
    private int playing = -1;

    private MediaPlayer player;
    private long resumeAt;
    private TextView which, state, record, play, clock, tabText, tabOutline, act;
    private Scrubber seek;
    private ListView list;
    private final Adapter adapter = new Adapter();
    private int turn;
    private final Runnable watcher = this::reload;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            follow();
            // Slow on purpose: every change costs a refresh of the panel.
            Ui.MAIN.postDelayed(this, 1000);
        }
    };
    private String lastStatus;

    static void open(Context c, Note n, String recording, long at, String query) {
        c.startActivity(new Intent(c, RecordingsActivity.class).putExtra("uuid", n.uuid).putExtra("rec", recording).putExtra("at", at).putExtra("query", query));
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        lib = Library.get(this);
        note = lib.find(getIntent().getStringExtra("uuid"));
        if (note == null) {
            finish();
            return;
        }
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.WHITE);
        int m = Ui.dp(this, 5);
        LinearLayout bar = Ui.row(this);
        bar.addView(Ui.icon(this, R.drawable.ic_back, T.s("返回"), v -> finish()), Ui.lp(Ui.dp(this, 50), Ui.dp(this, 50), 0, Ui.dp(this, 4)));
        TextView title = Ui.text(this, T.s("录音　{0}", note.title), 20);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(title, Ui.lp(0, Ui.WRAP, 1, m));
        bar.addView(Ui.button(this, T.s("导入声音文件"), v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), PICK_SOUND)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        bar.addView(record = Ui.button(this, "", v -> toggleRecord()), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        root.addView(bar);

        which = Ui.button(this, "", v -> choose());
        which.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout second = Ui.row(this);
        second.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        second.addView(which, Ui.lp(0, Ui.WRAP, 1, m));
        second.addView(tabText = Ui.button(this, T.s("文字稿"), v -> tab(false)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        second.addView(tabOutline = Ui.button(this, T.s("提纲"), v -> tab(true)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        second.addView(Ui.button(this, T.s("更多"), v -> more()), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        root.addView(second);

        LinearLayout sound = Ui.row(this);
        sound.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        sound.addView(Ui.button(this, T.s("−15 秒"), v -> skip(-15_000)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        sound.addView(play = Ui.button(this, T.s("播放"), v -> toggle()), Ui.lp(Ui.dp(this, 76), Ui.WRAP, 0, m));
        sound.addView(Ui.button(this, T.s("+15 秒"), v -> skip(15_000)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        seek = new Scrubber(this, (ms, done) -> {
            if (rec == null) return;
            if (done) go(Math.max(0, Math.min(rec.ms - 500, ms)), player != null && player.isPlaying());
            else clock.setText(Recording.clock(ms) + " / " + Recording.clock(rec.ms));
        });
        sound.addView(seek, Ui.lp(0, Ui.dp(this, 52), 1, 0));
        sound.addView(clock = Ui.text(this, "", 14), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        root.addView(sound);

        LinearLayout info = Ui.row(this);
        info.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 12), Ui.dp(this, 4));
        info.addView(state = Ui.text(this, "", 14), Ui.lp(0, Ui.WRAP, 1, 0));
        info.addView(act = Ui.button(this, "", null), Ui.lp(Ui.WRAP, Ui.WRAP, 0, m));
        root.addView(info);
        View line = new View(this);
        line.setBackgroundColor(Color.BLACK);
        root.addView(line, new LinearLayout.LayoutParams(Ui.FILL, 2));
        list = new ListView(this);
        list.setAdapter(adapter);
        list.setSelector(android.R.color.transparent);
        list.setDividerHeight(0);
        list.setOnItemClickListener((p, v, i, id) -> { if (rows.get(i).t >= 0) go(rows.get(i).t, true); });
        list.setOnItemLongClickListener((p, v, i, id) -> { rowMenu(rows.get(i)); return true; });
        root.addView(list, new LinearLayout.LayoutParams(Ui.FILL, 0, 1));
        setContentView(root);

        String want = getIntent().getStringExtra("rec");
        for (Recording r : note.recordings) if (rec == null || r.id.equals(want) || want == null && r.start >= rec.start) rec = r;
        long at = getIntent().getLongExtra("at", -1);
        load(() -> {
            String q = getIntent().getStringExtra("query");
            if (q != null) show(q);
            else if (at >= 0) go(at, true);
        });
    }

    @Override protected void onResume() {
        super.onResume();
        if (note == null) return;
        Recorder.watchers.add(watcher);
        Ui.MAIN.post(tick);
        reload();
    }

    @Override protected void onPause() {
        super.onPause();
        Recorder.watchers.remove(watcher);
        Ui.MAIN.removeCallbacks(tick);
        stopPlayer();
    }

    // ---- what is shown ----

    private void reload() {
        if (rec != null && !note.recordings.contains(rec) || rec == null) {
            rec = note.recordings.isEmpty() ? null : note.recordings.get(note.recordings.size() - 1);
            stopPlayer();
            resumeAt = 0;
        }
        load(null);
        if (Recorder.problem != null) {
            Ui.toast(this, Recorder.problem);
            Recorder.problem = null;
        }
    }

    /** What to do once the data is there. Survives when another load overtakes the one it came with. */
    private Runnable afterLoad;

    private void load(Runnable then) {
        if (then != null) afterLoad = then;
        int me = ++turn;
        Recording r = rec;
        header();
        if (r == null) {
            data = new Recording.Data();
            fill();
            return;
        }
        Ui.BG.execute(() -> {
            Recording.Data d = Recorder.data(lib, note, r);
            boolean half = !d.transcribed && Speech.waiting(this, r);
            if (half) d.lines.addAll(Speech.partial(this, r).lines);
            Outline o = d.transcribed ? Outline.of(d.lines) : null;
            runOnUiThread(() -> {
                if (me != turn || isDestroyed()) return;
                data = d;
                outline = o;
                header();
                fill();
                Runnable next = afterLoad;
                afterLoad = null;
                if (next != null) next.run();
            });
        });
    }

    private void header() {
        boolean here = Recorder.current() != null && Recorder.current().note.equals(note.uuid);
        record.setText(here ? T.s("■ 停止录音") : T.s("● 开始录音"));
        which.setText(rec == null ? T.s("还没有录音") : T.s("{0}　{1}{2}", rec.name, Recording.clock(rec.ms), (note.recordings.size() > 1 ? T.s("　▾ 共 {0} 段", note.recordings.size()) : "")));
        Ui.selected(tabText, !showOutline);
        Ui.selected(tabOutline, showOutline);
        seek.length(rec == null ? 1 : rec.ms);
        seek.marks(data.spots());
        status();
        clock();
    }

    private void status() {
        String s;
        String button = null;
        Runnable r = null;
        Recorder now = Recorder.current();
        if (now != null && now.note.equals(note.uuid)) {
            s = T.s("● 正在录音，已录 {0} 分钟。{1}", now.elapsed() / 60_000, (now.silent() ? T.s("　没有收到声音，请检查麦克风。") : T.s("　可以回到笔记继续写字，也可以锁屏。")));
        } else if (rec == null) {
            s = T.s("点右上角「开始录音」。录音时写下的字会记住时间，以后选中这些字就能听到当时在讲什么。");
        } else if (Speech.waiting(this, rec)) {
            s = Speech.status(this, rec);
            button = T.s("取消");
            r = () -> { Speech.drop(this, rec); reload(); };
        } else if (data.transcribed) {
            s = data.lines.isEmpty() ? T.s("这段录音里没有听到说话。") : showOutline ? T.s("提纲由平板从原话里挑选整理，点一句就从那里播放。需要归纳可用「更多 → 发给 Claude」。") : T.s("点一句就从那里播放，长按可复制或跳到当时的页面。");
        } else if (!Speech.ready(this)) {
            s = Speech.error(this, null) != null ? T.s("语音包下载失败：{0}", Speech.error(this, null)) : T.s("转文字需要先下载一次离线语音包（176 MB）。之后不用联网，录音不会上传。");
            button = T.s("下载并转文字");
            r = this::transcribe;
        } else {
            String e = Speech.error(this, rec);
            s = e == null ? T.s("还没有转成文字。") : T.s("转文字没有完成：{0}", e);
            button = T.s("转文字");
            r = this::transcribe;
        }
        lastStatus = s;
        if (!s.contentEquals(state.getText())) state.setText(s);
        act.setVisibility(button == null ? View.GONE : View.VISIBLE);
        if (button != null && !button.contentEquals(act.getText())) act.setText(button);
        Runnable run = r;
        act.setOnClickListener(v -> { if (run != null) run.run(); });
    }

    private void transcribe() {
        try {
            Speech.request(this, note, rec);
        } catch (IOException e) {
            Ui.toast(this, e.getMessage());
        }
        reload();
    }

    private void tab(boolean o) {
        showOutline = o;
        header();
        fill();
    }

    private void fill() {
        List<Row> r = new ArrayList<>();
        if (!showOutline) {
            for (Recording.Line l : data.lines) r.add(row(l.t, l.text, false));
        } else if (outline != null && !outline.sections.isEmpty()) {
            if (!outline.keywords.isEmpty()) r.add(row(-1, T.s("关键词：{0}", String.join(T.s("、"), outline.keywords)), false));
            int k = 1;
            for (Outline.Section s : outline.sections) {
                r.add(row(s.t, k++ + ". " + s.title, true));
                for (Outline.Point p : s.points) r.add(row(p.t, "• " + p.text, false));
            }
            points(r, T.s("要做的事和考试提示"), outline.todo);
            points(r, T.s("提到的问题"), outline.questions);
        }
        rows = r;
        playing = -1;
        adapter.notifyDataSetChanged();
    }

    private void points(List<Row> r, String title, List<Outline.Point> ps) {
        if (ps.isEmpty()) return;
        r.add(row(-1, title, true));
        for (Outline.Point p : ps) r.add(row(p.t, "• " + p.text, false));
    }

    private static Row row(long t, String s, boolean head) {
        Row r = new Row();
        r.t = t;
        r.text = s;
        r.head = head;
        return r;
    }

    /** Goes to the first line with a word of the search. */
    private void show(String query) {
        List<String> words = SearchText.words(query);
        for (int i = 0; i < rows.size(); i++) {
            if (words.isEmpty() || !SearchText.of(rows.get(i).text).text.contains(words.get(0))) continue;
            list.setSelection(Math.max(0, i - 2));
            resumeAt = Math.max(0, rows.get(i).t);
            clock();
            return;
        }
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            RecordingsActivity a = RecordingsActivity.this;
            LinearLayout v = (LinearLayout) old;
            if (v == null) {
                v = Ui.row(a);
                v.setGravity(Gravity.TOP);
                v.setPadding(Ui.dp(a, 16), Ui.dp(a, 7), Ui.dp(a, 20), Ui.dp(a, 7));
                v.addView(Ui.text(a, "", 13), new LinearLayout.LayoutParams(Ui.dp(a, 74), Ui.WRAP));
                v.addView(Ui.text(a, "", 18), new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
            }
            Row r = rows.get(i);
            TextView t = (TextView) v.getChildAt(0), s = (TextView) v.getChildAt(1);
            t.setText((i == playing ? "▶ " : "") + (r.t < 0 ? "" : Recording.clock(r.t)));
            s.setText(r.text);
            s.setTypeface(null, r.head || i == playing ? Typeface.BOLD : Typeface.NORMAL);
            return v;
        }
    }

    // ---- sound ----

    private void toggle() {
        if (rec == null) return;
        if (player != null && player.isPlaying()) {
            resumeAt = player.getCurrentPosition();
            player.pause();
            header();
            play.setText(T.s("播放"));
        } else go(resumeAt >= rec.ms - 500 ? 0 : resumeAt, true);
    }

    private void skip(long d) {
        if (rec == null) return;
        boolean on = player != null && player.isPlaying();
        go(Math.max(0, Math.min(rec.ms - 1000, (on ? player.getCurrentPosition() : resumeAt) + d)), on);
    }

    private void go(long ms, boolean start) {
        if (rec == null) return;
        resumeAt = ms;
        if (start) {
            if (Recorder.current() != null) {
                Ui.toast(this, T.s("正在录音，停止后才能播放"));
                return;
            }
            try {
                if (player == null) {
                    player = new MediaPlayer();
                    player.setDataSource(lib.asset(note, rec.audio).getPath());
                    player.prepare();
                    player.setOnCompletionListener(p -> {
                        resumeAt = 0;
                        play.setText(T.s("播放"));
                        follow();
                    });
                }
                player.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
                player.start();
                play.setText(T.s("暂停"));
            } catch (IOException | IllegalStateException e) {
                stopPlayer();
                Ui.toast(this, T.s("无法播放：{0}", e.getMessage()));
            }
        } else if (player != null) player.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
        follow();
    }

    private void stopPlayer() {
        if (player == null) return;
        if (player.isPlaying()) resumeAt = player.getCurrentPosition();
        player.release();
        player = null;
        play.setText(T.s("播放"));
    }

    private void clock() {
        if (rec == null) {
            clock.setText("");
            seek.at(0);
            return;
        }
        long t = player != null && player.isPlaying() ? player.getCurrentPosition() : resumeAt;
        if (seek.dragging()) return;
        clock.setText(Recording.clock(t) + " / " + Recording.clock(rec.ms));
        seek.at(t);
    }

    /** Moves the marker to what is being said, and shows progress of work in the background. */
    private void follow() {
        boolean on = player != null && player.isPlaying();
        if (on) {
            long t = player.getCurrentPosition();
            int at = -1;
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).t >= 0 && rows.get(i).t <= t + 300 && (at < 0 || rows.get(i).t >= rows.get(at).t) && !rows.get(i).head) at = i;
            // In the outline, the lists at the end repeat times; only the transcript is followed.
            if (!showOutline && at != playing) {
                playing = at;
                adapter.notifyDataSetChanged();
                if (at >= 0 && (at < list.getFirstVisiblePosition() || at >= list.getLastVisiblePosition())) list.setSelection(Math.max(0, at - 1));
            }
            // The clock every five seconds is enough.
            if (t / 5000 != shownClock) {
                shownClock = t / 5000;
                clock();
            }
            return;
        }
        if (shownClock != resumeAt) {
            shownClock = resumeAt;
            clock();
        }
        if (rec != null && Speech.waiting(this, rec) && !String.valueOf(Speech.status(this, rec)).equals(lastStatus)) load(null);
        else if (Recorder.current() != null) status();
    }

    private long shownClock = -1;

    // ---- actions ----

    private void toggleRecord() {
        if (Recorder.current() != null && Recorder.current().note.equals(note.uuid)) {
            com.inkdesk.note.rec.RecordService.stop();
            Ui.toast(this, T.s("正在保存录音…"));
            return;
        }
        begin(this, note);
    }

    /** Starts recording after making sure the microphone may be used. */
    static void begin(Activity a, Note n) {
        Recorder now = Recorder.current();
        if (now != null) {
            Note other = Library.get(a).find(now.note);
            Ui.toast(a, T.s("已经在录音了{0}", (other == null || other == n ? "" : T.s("：《{0}》", other.title))));
            return;
        }
        if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 77);
            return;
        }
        com.inkdesk.note.rec.RecordService.start(a, n.uuid);
    }

    static void permission(Activity a, Note n, int code, int[] result) {
        if (code != 77) return;
        if (result.length > 0 && result[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) begin(a, n);
        else Ui.toast(a, T.s("没有麦克风权限，不能录音"));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] result) { permission(this, note, code, result); }

    private void choose() {
        if (note.recordings.size() < 2) return;
        List<Recording> l = new ArrayList<>(note.recordings);
        java.util.Collections.reverse(l);
        String[] names = new String[l.size()];
        for (int i = 0; i < names.length; i++) names[i] = T.s("{0}　{1}", l.get(i).name, Recording.clock(l.get(i).ms));
        Ui.menu(this, T.s("选择录音"), names, i -> {
            stopPlayer();
            rec = l.get(i);
            resumeAt = 0;
            load(null);
        });
    }

    private void rowMenu(Row r) {
        String page = r.t < 0 ? null : data.pageAt(r.t);
        int at = -1;
        for (int i = 0; page != null && i < note.pages.size(); i++) if (note.pages.get(i).id.equals(page)) at = i;
        int k = at;
        List<String> names = new ArrayList<>();
        names.add(T.s("复制这一句"));
        if (k >= 0) names.add(T.s("到当时的页面（第 {0} 页）", (k + 1)));
        Ui.menu(this, Recording.clock(Math.max(0, r.t)), names.toArray(new String[0]), i -> {
            if (i == 0) copy(r.text);
            else EditorActivity.open(this, note, k, null, null);
        });
    }

    private void copy(String s) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Mohen", s));
        Ui.toast(this, T.s("已复制"));
    }

    private String heading() {
        return T.s("{0}（{1}，{2}）", rec.name, new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(rec.start)), Recording.clock(rec.ms));
    }

    private void more() {
        if (rec == null) return;
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (data.transcribed && !data.lines.isEmpty()) {
            names.add(T.s("把提纲放进笔记（新页面）"));
            acts.add(() -> insert(T.s("提纲　{0}\n\n{1}", heading(), outline.text(true))));
            names.add(T.s("把文字稿放进笔记（新页面）"));
            acts.add(() -> insert(T.s("文字稿　{0}\n\n{1}", heading(), data.text(false))));
            names.add(T.s("发给 Claude 深入归纳"));
            acts.add(this::claude);
            names.add(showOutline ? T.s("复制提纲") : T.s("复制文字稿"));
            acts.add(() -> copy(showOutline ? outline.text(true) : data.text(false)));
            names.add(T.s("导出文字稿和提纲（.txt）"));
            acts.add(() -> Ui.work(this, T.s("导出"), p -> {
                File f = Exporter.target(note.title + " " + rec.name, ".txt");
                Files.writeAtomic(f, (T.s("{0}\n\n{1}\n\n———— 文字稿 ————\n\n{2}\n", heading(), outline.text(true), data.text(true))).getBytes(StandardCharsets.UTF_8));
                return f;
            }, f -> Ui.toast(this, T.s("已导出到 {0}", EditorActivity.shortPath(f)))));
        }
        names.add(T.s("放到页面上（录音卡片）"));
        acts.add(() -> {
            rec.card = false;
            lib.save(note);
            EditorActivity.open(this, note);
        });
        names.add(T.s("导出录音"));
        acts.add(() -> Ui.work(this, T.s("导出"), p -> {
            File f = Exporter.target(note.title + " " + rec.name, rec.audio.substring(rec.audio.lastIndexOf('.')));
            Files.copy(lib.asset(note, rec.audio), f);
            return f;
        }, f -> Ui.toast(this, T.s("已导出到 {0}", EditorActivity.shortPath(f)))));
        names.add(T.s("改名"));
        acts.add(() -> Ui.input(this, T.s("录音名称"), rec.name, false, s -> {
            if (s.isEmpty()) return;
            rec.name = s;
            lib.save(note);
            header();
        }));
        if (data.transcribed) {
            names.add(T.s("重新转文字"));
            acts.add(this::transcribe);
        }
        names.add(T.s("删除这段录音"));
        acts.add(() -> Ui.confirm(this, T.s("删除这段录音？"), T.s("录音和文字稿会从笔记里删除，不能撤销。已经放进笔记的文字会保留。"), T.s("删除"), () -> {
            stopPlayer();
            Speech.drop(this, rec);
            Recorder.delete(lib, note, rec);
            reload();
        }));
        Ui.menu(this, rec.name, names.toArray(new String[0]), i -> acts.get(i).run());
    }

    /** The text goes into the message box of the user's own Claude; nothing is sent before the user presses send there. */
    private void claude() {
        String s = Speech.prompt(note.title, data, outline.text(true));
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s);
        try {
            startActivity(new Intent(i).setPackage("com.inkdesk.claudeweb"));
        } catch (android.content.ActivityNotFoundException e) {
            startActivity(Intent.createChooser(i, T.s("发送到")));
        }
    }

    /** New pages with this text, after the page the note is open at. */
    private void insert(String text) {
        Ui.work(this, T.s("放进笔记"), p -> {
            List<Note.Page> fresh = new ArrayList<>();
            float size = 42;
            int width = Note.PAGE_W - 240, height = Note.PAGE_H - 240;
            StaticLayout all = InkPaint.layout(text, Color.BLACK, size, width);
            for (int line = 0; line < all.getLineCount(); ) {
                int to = line;
                while (to < all.getLineCount() && all.getLineBottom(to) - all.getLineTop(line) <= height) to++;
                String part = text.substring(all.getLineStart(line), all.getLineEnd(to - 1)).replaceAll("\\s+$", "");
                line = to;
                if (part.trim().isEmpty()) continue;
                Note.Page q = new Note.Page();
                TextEl t = new TextEl(part, Color.BLACK, size, width, InkPaint.layout(part, Color.BLACK, size, width).getHeight(), new float[]{1, 0, 0, 1, 120, 120});
                t.id = Element.newId();
                List<Element> els = new ArrayList<>();
                els.add(t);
                lib.io.submit(() -> { PageLog.compact(lib.pageFile(note, q), els); return null; }).get();
                fresh.add(q);
            }
            return fresh;
        }, fresh -> {
            int at = Math.min(note.lastPage + 1, note.pages.size());
            note.pages.addAll(at, fresh);
            lib.save(note);
            EditorActivity.open(this, note, at, null, null);
        });
    }

    private static final String SOUNDS = "m4a|mp3|wav|aac|amr|ogg|oga|opus|flac|3gp|wma";

    static boolean isSound(Context c, Uri u) {
        String type = String.valueOf(c.getContentResolver().getType(u));
        return type.startsWith("audio/") || Importer.displayName(c, u).toLowerCase(Locale.ROOT).matches(".*\\.(" + SOUNDS + ")");
    }

    /** Copies a sound file into a note. */
    static Recording take(Context c, Note n, Uri u) throws IOException {
        String name = Importer.displayName(c, u);
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (!ext.matches("[a-z0-9]{3,4}")) ext = "m4a";
        File tmp = File.createTempFile("sound", "." + ext, c.getCacheDir());
        try {
            try (InputStream in = c.getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(tmp)) {
                if (in == null) throw new IOException(T.s("无法读取这个文件"));
                Files.pump(in, out);
            }
            Recording r = Recorder.bring(Library.get(c), n, tmp, dot > 0 ? name.substring(0, dot) : name, ext);
            if (Speech.auto(c)) Speech.request(c, n, r);
            return r;
        } finally {
            tmp.delete();
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent i) {
        if (result != RESULT_OK || i == null || i.getData() == null) return;
        Uri u = i.getData();
        Ui.work(this, T.s("导入声音"), p -> take(this, note, u), r -> {
            stopPlayer();
            rec = r;
            resumeAt = 0;
            load(null);
        });
    }
}
