package com.inkdesk.note.ui;

import android.graphics.Color;
import android.graphics.Rect;
import android.media.MediaPlayer;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.rec.Recorder;
import com.inkdesk.note.rec.Recording;
import com.inkdesk.note.rec.Speech;

import java.io.IOException;
import java.util.function.BiConsumer;

/** A small player at the bottom of the page, opened from a recording's card. One can go on writing while it plays. */
final class SoundBar {
    private final EditorActivity a;
    private final FrameLayout stage;
    private final Library lib;
    private final Note note;
    /** Tells the ink view what floats over the page and where; null when it closes. */
    private final BiConsumer<View, Rect> area;
    private LinearLayout view;
    private TextView title, play, text;
    private Scrubber line;
    private Recording rec;
    private MediaPlayer player;
    private long at;
    private Recording.Data data = new Recording.Data();
    private boolean transcribed, asked;
    private String shown;

    SoundBar(EditorActivity a, FrameLayout stage, Library lib, Note note, BiConsumer<View, Rect> area) {
        this.a = a;
        this.stage = stage;
        this.lib = lib;
        this.note = note;
        this.area = area;
    }

    void close() {
        Ui.MAIN.removeCallbacks(tick);
        silence();
        if (view != null) stage.removeView(view);
        view = null;
        rec = null;
        area.accept(null, null);
    }

    void open(Recording r, boolean start) {
        if (rec != r) {
            close();
            rec = r;
            at = 0;
            data = new Recording.Data();
            transcribed = asked = false;
            build();
            look();
            tick.run();
        }
        if (start) toggle();
    }

    /** Opens it at a time. */
    void open(Recording r, long ms, boolean start) {
        open(r, false);
        at = Math.max(0, Math.min(r.ms - 500, ms));
        if (start || player != null && player.isPlaying()) go(at);
        show();
    }

    /** Goes to what was written at the time being played. */
    private void place() {
        Recording.Spot s = data.spotAt(player != null && player.isPlaying() ? player.getCurrentPosition() : at);
        if (s == null) Ui.toast(a, T.s("这段录音里没有写字"));
        else a.toPlace(s);
    }

    private void build() {
        view = Ui.column(a);
        view.setBackground(Ui.box(a, Color.WHITE, 1.5f, 6));
        view.setPadding(px(24), px(14), px(24), px(10));
        view.setClickable(true);
        title = Ui.text(a, "", 15);
        title.setSingleLine();
        title.setPadding(px(20), px(6), px(20), 0);
        view.addView(title, new LinearLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        line = new Scrubber(a, this::scrub);
        line.length(rec.ms);
        view.addView(line, new LinearLayout.LayoutParams(Ui.FILL, px(84)));
        LinearLayout row = Ui.row(a);
        button(row, T.s("−15 秒"), () -> skip(-15_000));
        play = button(row, T.s("播放"), this::toggle);
        button(row, T.s("+15 秒"), () -> skip(15_000));
        button(row, T.s("书写位置"), this::place);
        text = button(row, T.s("转文字"), this::text);
        button(row, T.s("更多"), () -> RecordingsActivity.open(a, note, rec.id, -1, null));
        button(row, T.s("关闭"), this::close);
        view.addView(row, new LinearLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        int w = Math.min(stage.getWidth() - px(80), px(1240)), W = stage.getWidth(), H = stage.getHeight();
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.AT_MOST));
        int h = view.getMeasuredHeight(), x = (W - w) / 2, y = H - h - px(24);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = x;
        lp.topMargin = y;
        stage.addView(view, lp);
        area.accept(view, new Rect(x, y, x + w, y + h));
    }

    private Rect at() {
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) view.getLayoutParams();
        return new Rect(p.leftMargin, p.topMargin, p.leftMargin + p.width, p.topMargin + p.height);
    }

    private TextView button(LinearLayout row, String s, Runnable r) {
        TextView t = Ui.text(a, s, 16);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(10), px(22), px(10), px(22));
        t.setSingleLine();
        t.setOnClickListener(v -> r.run());
        row.addView(t, new LinearLayout.LayoutParams(0, Ui.WRAP, s.equals(T.s("转文字")) ? 1.6f : s.equals(T.s("书写位置")) ? 1.35f : 1));
        return t;
    }

    /** Whether there is a transcript is in a file, so it is looked up in the background. */
    private void look() {
        Recording r = rec;
        Ui.BG.execute(() -> {
            Recording.Data d = Recorder.data(lib, note, r);
            Ui.MAIN.post(() -> {
                if (rec != r) return;
                data = d;
                transcribed = d.transcribed;
                line.marks(d.spots());
                show();
            });
        });
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Ui.MAIN.removeCallbacks(this);
            if (rec == null) return;
            show();
            // Slow on purpose: every change costs a refresh of the panel.
            Ui.MAIN.postDelayed(this, 1000);
        }
    };

    private void show() {
        if (rec == null || line.dragging()) return;
        if (!note.recordings.contains(rec)) {
            close();
            return;
        }
        boolean on = player != null && player.isPlaying(), waiting = Speech.waiting(a, rec);
        long t = on ? player.getCurrentPosition() / 5000 * 5000 : at;
        line.at(t);
        String work = waiting ? Speech.status(a, rec) : null, bad = waiting || transcribed ? null : Speech.error(a, rec);
        if (asked && !waiting) {
            asked = false;
            look();
        }
        asked |= waiting;
        String s = head(t) + (work != null ? T.s("　{0}", work) : bad != null ? T.s("　转文字没有完成：{0}", bad) : "");
        String b = waiting ? T.s("取消转文字") : transcribed ? T.s("文字稿和提纲") : T.s("转文字"), p = on ? T.s("暂停") : T.s("播放");
        if ((s + b + p).equals(shown) && s.contentEquals(title.getText())) return;
        shown = s + b + p;
        title.setText(s);
        text.setText(b);
        play.setText(p);
        area.accept(view, at());
    }

    private String head(long t) { return T.s("{0}　{1} / {2}", rec.name, Recording.clock(t), Recording.clock(rec.ms)); }
    private int px(float v) { return Ui.px(a, v); }

    /** The line is being dragged: the sound follows once it is let go. */
    private void scrub(long ms, boolean done) {
        if (rec == null) return;
        if (!done) {
            title.setText(head(ms));
            return;
        }
        at = Math.max(0, Math.min(rec.ms - 500, ms));
        if (player != null && player.isPlaying()) go(at);
        shown = null;
        show();
    }

    private void text() {
        if (Speech.waiting(a, rec)) Speech.drop(a, rec);
        else if (transcribed) RecordingsActivity.open(a, note, rec.id, -1, null);
        else if (Speech.ready(a)) request();
        else Ui.confirm(a, T.s("转文字"), T.s("需要先下载一次离线语音包（176 MB）。之后不用联网，录音不会上传。"), T.s("下载并转文字"), this::request);
        show();
    }

    private void request() {
        if (rec == null) return;
        try {
            Speech.request(a, note, rec);
        } catch (IOException e) {
            Ui.toast(a, e.getMessage());
        }
        show();
    }

    private void toggle() {
        if (player != null && player.isPlaying()) {
            at = player.getCurrentPosition();
            player.pause();
        } else go(at >= rec.ms - 500 ? 0 : at);
        show();
    }

    private void skip(long d) {
        boolean on = player != null && player.isPlaying();
        at = Math.max(0, Math.min(rec.ms - 1000, (on ? player.getCurrentPosition() : at) + d));
        if (on) go(at);
        show();
    }

    private void go(long ms) {
        if (Recorder.current() != null) {
            Ui.toast(a, T.s("正在录音，停止后才能播放"));
            return;
        }
        try {
            if (player == null) {
                player = new MediaPlayer();
                player.setDataSource(lib.asset(note, rec.audio).getPath());
                player.prepare();
                player.setOnCompletionListener(p -> {
                    at = 0;
                    show();
                });
            }
            player.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
            player.start();
        } catch (IOException | IllegalStateException e) {
            silence();
            Ui.toast(a, T.s("无法播放：{0}", e.getMessage()));
        }
    }

    /** Stops the sound and remembers where. */
    void silence() {
        if (player == null) return;
        if (player.isPlaying()) at = player.getCurrentPosition();
        player.release();
        player = null;
    }
}
