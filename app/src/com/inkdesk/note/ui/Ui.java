package com.inkdesk.note.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.inkdesk.note.T;
import com.inkdesk.note.R;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Small building blocks: black on white, no animation, large targets. */
final class Ui {
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final ExecutorService BG = Executors.newFixedThreadPool(2);

    private Ui() {}

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    /**
     * Sizes of the editor were drawn for a 10.3 inch page 1860 pixels wide at 300 dpi. Elsewhere they keep their
     * physical size, down to three quarters of it where the screen is narrower.
     */
    static int px(Context c, float v) {
        android.util.DisplayMetrics d = c.getResources().getDisplayMetrics();
        float same = d.density / 1.875f;
        return Math.round(v * Math.min(same, Math.max(0.75f * same, d.widthPixels / 1860f)));
    }

    static GradientDrawable box(Context c, int fill, float strokeDp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        if (strokeDp > 0) g.setStroke(Math.max(1, dp(c, strokeDp)), Color.BLACK);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static ImageView icon(Context c, int res, String label, View.OnClickListener l) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int p = dp(c, 9);
        v.setPadding(p, p, p, p);
        v.setContentDescription(label);
        v.setOnClickListener(l);
        return v;
    }

    static TextView text(Context c, String s, float sp) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        return t;
    }

    static TextView button(Context c, String s, View.OnClickListener l) {
        TextView t = text(c, s, 15);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 14), dp(c, 9), dp(c, 14), dp(c, 9));
        t.setBackground(box(c, Color.WHITE, 1, 6));
        t.setOnClickListener(l);
        return t;
    }

    static void selected(TextView t, boolean on) {
        t.setBackground(box(t.getContext(), on ? Color.BLACK : Color.WHITE, 1, 6));
        t.setTextColor(on ? Color.WHITE : Color.BLACK);
    }

    static LinearLayout row(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    static LinearLayout column(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.VERTICAL);
        return r;
    }

    static LinearLayout.LayoutParams lp(int w, int h, float weight, int margin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(margin, margin, margin, margin);
        return p;
    }

    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT, FILL = ViewGroup.LayoutParams.MATCH_PARENT;

    static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }

    static void menu(Context c, String title, String[] items, Consumer<Integer> pick) {
        new AlertDialog.Builder(c).setTitle(title).setItems(items, (d, i) -> pick.accept(i)).show();
    }

    static void confirm(Context c, String title, String text, String yes, Runnable r) {
        new AlertDialog.Builder(c).setTitle(title).setMessage(text).setPositiveButton(yes, (d, i) -> r.run())
                .setNegativeButton(T.s("取消"), null).show();
    }

    static void input(Context c, String title, String value, boolean multiline, Consumer<String> done) {
        EditText e = new EditText(c);
        e.setText(value);
        e.setSelectAllOnFocus(!multiline);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        if (multiline) e.setMinLines(4);
        else e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        Runnable forget = () -> { if (multiline) com.inkdesk.note.Prefs.get(c).edit().remove("draft").apply(); };
        if (multiline) e.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int n) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int n) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                com.inkdesk.note.Prefs.get(c).edit().putString("draft", s.toString()).apply();
            }
        });
        FrameLayout f = new FrameLayout(c);
        f.setPadding(dp(c, 20), dp(c, 8), dp(c, 20), 0);
        f.addView(e);
        AlertDialog d = new AlertDialog.Builder(c).setTitle(title).setView(f)
                .setPositiveButton(T.s("确定"), (x, i) -> {
                    done.accept(e.getText().toString().trim());
                    forget.run();
                }).setNegativeButton(T.s("取消"), (x, i) -> forget.run()).create();
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        e.requestFocus();
    }

    interface Job<T> { T run(Consumer<String> progress) throws Exception; }

    /** Runs slow work behind a modal message. Errors are shown, never swallowed. */
    static <R> void work(Activity a, String title, Job<R> job, Consumer<R> done) {
        TextView t = text(a, T.s("请稍候…"), 16);
        t.setPadding(dp(a, 24), dp(a, 16), dp(a, 24), dp(a, 24));
        AlertDialog d = new AlertDialog.Builder(a).setTitle(title).setView(t).setCancelable(false).show();
        new Thread(() -> {
            R r = null;
            Throwable err = null;
            try {
                r = job.run(s -> MAIN.post(() -> t.setText(s)));
            } catch (Exception | OutOfMemoryError e) {
                Log.e("Mohen", title, e);
                err = e;
            }
            R result = r;
            Throwable error = err;
            MAIN.post(() -> {
                if (a.isDestroyed()) return;
                d.dismiss();
                if (error == null) done.accept(result);
                else new AlertDialog.Builder(a).setTitle(T.s("{0}失败", title))
                        .setMessage(error.getMessage() == null ? error.toString() : error.getMessage()).setPositiveButton(T.s("知道了"), null).show();
            });
        }, "work").start();
    }

    static void addAll(ViewGroup g, List<? extends View> vs) { for (View v : vs) g.addView(v); }

    static int cloudIcon(int state) { return state == 1 ? R.drawable.ic_cloud_ok : state == 3 ? R.drawable.ic_cloud_bad : R.drawable.ic_cloud; }
}
