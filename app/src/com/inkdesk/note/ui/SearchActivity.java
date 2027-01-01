package com.inkdesk.note.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.R;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.search.Index;
import com.inkdesk.note.search.SearchText;

import java.util.ArrayList;
import java.util.List;

/** Searches titles, PDF text, text boxes, handwriting and what was said in recordings, in all notes or in one. */
public class SearchActivity extends Activity {
    private static final int LIMIT = 300;
    private static final String[] KINDS = {"PDF", "文字", "手写", "录音"};
    /** Last query per scope, so returning from a result keeps the list. */
    private static String lastQuery = "", lastScope = "";

    private Index index;
    private Note only;
    private EditText box;
    private TextView info;
    private List<Index.Hit> hits = new ArrayList<>();
    private List<String> words = new ArrayList<>();
    private int turn;
    private final Adapter adapter = new Adapter();
    private final Runnable go = this::search;
    private int seen;
    /** Results that turn up while pages are still being read appear by themselves. */
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (seen != index.changes) search();
            Ui.MAIN.postDelayed(this, 1500);
        }
    };

    static void open(Context c, Note in) {
        c.startActivity(new Intent(c, SearchActivity.class).putExtra("uuid", in == null ? "" : in.uuid));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        index = Index.get(this);
        String scope = String.valueOf(getIntent().getStringExtra("uuid"));
        only = Library.get(this).find(scope);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout bar = Ui.row(this);
        bar.addView(Ui.icon(this, R.drawable.ic_back, T.s("返回"), v -> finish()), Ui.lp(Ui.dp(this, 50), Ui.dp(this, 50), 0, Ui.dp(this, 4)));
        box = new EditText(this);
        box.setHint(only == null ? T.s("搜索书名、PDF 正文、文字、手写和录音") : T.s("在《{0}》里搜索", only.title));
        box.setTextSize(19);
        box.setTextColor(Color.BLACK);
        box.setInputType(InputType.TYPE_CLASS_TEXT);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        bar.addView(box, Ui.lp(0, Ui.WRAP, 1, Ui.dp(this, 6)));
        bar.addView(Ui.button(this, T.s("清除"), v -> box.setText("")), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 10)));
        root.addView(bar);
        info = Ui.text(this, "", 14);
        info.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), Ui.dp(this, 8));
        root.addView(info);
        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setSelector(android.R.color.transparent);
        list.setOnItemClickListener((p, v, i, id) -> open(hits.get(i)));
        root.addView(list, new LinearLayout.LayoutParams(Ui.FILL, 0, 1));
        setContentView(root);
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            // One panel refresh after typing pauses instead of one per letter.
            @Override public void afterTextChanged(Editable e) { Ui.MAIN.removeCallbacks(go); Ui.MAIN.postDelayed(go, 450); }
        });
        box.setOnEditorActionListener((v, a, e) -> {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(box.getWindowToken(), 0);
            search();
            return true;
        });
        // Text selected in another app, or a query from outside.
        CharSequence given = getIntent().getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        if (given == null) given = getIntent().getStringExtra(android.app.SearchManager.QUERY);
        if (given != null) box.setText(given);
        else if (scope.equals(lastScope) && !lastQuery.isEmpty()) box.setText(lastQuery);
        else getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        box.requestFocus();
        box.setSelection(box.length());
        lastScope = scope;
        index.refresh(0);
        search();
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.MAIN.postDelayed(watch, 1500);
    }

    @Override protected void onPause() {
        super.onPause();
        Ui.MAIN.removeCallbacks(watch);
    }

    private void open(Index.Hit h) {
        if (h.recording != null) {
            RecordingsActivity.open(this, h.note, h.recording, -1, box.getText().toString());
            return;
        }
        EditorActivity.open(this, h.note, h.page, h.page < 0 ? null : box.getText().toString(), h.box);
    }

    private void search() {
        Ui.MAIN.removeCallbacks(go);
        String q = lastQuery = box.getText().toString().trim();
        int me = ++turn;
        seen = index.changes;
        Ui.BG.execute(() -> {
            List<Index.Hit> r = index.search(q, only, LIMIT);
            List<String> w = SearchText.words(q);
            runOnUiThread(() -> {
                if (me != turn) return;
                hits = r;
                words = w;
                adapter.notifyDataSetChanged();
                String s = q.isEmpty() ? T.s("多个词用空格分开，会找同时包含它们的页面。") : r.isEmpty() ? T.s("没有找到") : T.s("{0}{1} 处", (r.size() >= LIMIT ? T.s("前 ") : ""), r.size());
                if (index.inkProblem != null) s += T.s("　·　{0}", index.inkProblem);
                else if (index.todo > 0) s += T.s("　·　还有 {0} 页手写正在识别", index.todo);
                info.setText(s);
            });
        });
    }

    /** The part of the text around the first match, with all matches in bold. */
    private CharSequence snippet(String raw) {
        List<int[]> m = SearchText.matches(raw, words);
        int from = m.isEmpty() ? 0 : Math.max(0, m.get(0)[0] - 40), to = Math.min(raw.length(), from + 160);
        StringBuilder s = new StringBuilder(from > 0 ? "…" : "");
        int lead = s.length();
        // Same length as the source, so match positions stay valid.
        for (int i = from; i < to; i++) s.append(raw.charAt(i) < ' ' || raw.charAt(i) == 0xFFFE ? ' ' : raw.charAt(i));
        if (to < raw.length()) s.append('…');
        SpannableString r = new SpannableString(s);
        for (int[] x : m) {
            if (x[1] > to) break;
            r.setSpan(new StyleSpan(Typeface.BOLD), x[0] - from + lead, x[1] - from + lead, 0);
            r.setSpan(new UnderlineSpan(), x[0] - from + lead, x[1] - from + lead, 0);
        }
        return r;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return hits.size(); }
        @Override public Object getItem(int i) { return hits.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            LinearLayout v = (LinearLayout) old;
            if (v == null) {
                v = Ui.column(SearchActivity.this);
                v.setPadding(Ui.dp(SearchActivity.this, 20), Ui.dp(SearchActivity.this, 10), Ui.dp(SearchActivity.this, 20), Ui.dp(SearchActivity.this, 10));
                v.addView(Ui.text(SearchActivity.this, "", 14));
                v.addView(Ui.text(SearchActivity.this, "", 17));
            }
            Index.Hit h = hits.get(i);
            String where = h.note.folder.isEmpty() ? "" : h.note.folder + " / ";
            ((TextView) v.getChildAt(0)).setText(h.page < 0 ? T.s("笔记　{0}{1} 页", where, h.note.pages.size())
                    : T.s(KINDS[h.kind]) + (h.recording != null ? "" : T.s("　第 {0} 页", (h.page + 1))) + (only == null ? T.s("　{0}{1}", where, h.note.title) : ""));
            ((TextView) v.getChildAt(1)).setText(snippet(h.raw));
            return v;
        }
    }
}
