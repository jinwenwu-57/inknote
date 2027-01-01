package com.inkdesk.note.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.R;
import com.inkdesk.note.ink.Templates;
import com.inkdesk.note.io.Exporter;
import com.inkdesk.note.io.Folders;
import com.inkdesk.note.io.Importer;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.search.Index;
import com.inkdesk.note.sync.Backup;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** The bookshelf: folders like on a disk, all notes in one list, search, batch actions, import, cloud backup and trash. */
public class LibraryActivity extends Activity {
    private static final int PICK_FILE = 1, PICK_FOLDER = 71;
    private static final String[] VIEWS = {"书架", "全部笔记", "回收站"};
    private static final int SHELF = 0, ALL = 1, TRASH = 2;
    private static final String[] SORTS = {"最近修改", "创建时间", "名称"};

    private Library lib;
    private final List<Note> shown = new ArrayList<>();
    /** Folders in the current one, by full name; they come before the notes. */
    private final List<String> dirs = new ArrayList<>();
    private final Set<String> picked = new LinkedHashSet<>();
    private boolean picking;
    private static final String[] CLOUD = {"", " · 云端是旧版", " · 已云备份"};
    private int view = SHELF;
    /** The open folder, "" for the shelf itself. */
    private String at = "";
    private LinearLayout bar, tabs, head;
    private GridView grid;
    private TextView status, empty;
    private java.util.Map<String, Integer> inCloud = new java.util.HashMap<>();
    private final Adapter adapter = new Adapter();
    /** Updates the cloud line when a backup ends. A field, because the preferences keep only a weak reference. */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener watch = (p, key) -> {
        if (key != null && (key.startsWith("ok ") || key.startsWith("error ") || key.startsWith("mirrorE"))) runOnUiThread(() -> {
            inCloud = Backup.states(this);
            showStatus();
            buildHead();
            adapter.notifyDataSetChanged();
        });
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        lib = Library.get(this);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.WHITE);
        bar = Ui.row(this);
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        root.addView(bar, new LinearLayout.LayoutParams(Ui.FILL, Ui.dp(this, 64)));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        tabs = Ui.row(this);
        tabs.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 6));
        hs.addView(tabs);
        root.addView(hs);
        head = Ui.column(this);
        head.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 8));
        root.addView(head);
        empty = Ui.text(this, "", 17);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, Ui.dp(this, 120), 0, 0);
        root.addView(empty);
        GridView g = grid = new GridView(this);
        g.setNumColumns(4);
        g.setVerticalSpacing(Ui.dp(this, 16));
        g.setHorizontalSpacing(Ui.dp(this, 16));
        g.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 16));
        g.setSelector(android.R.color.transparent);
        g.setAdapter(adapter);
        g.setOnItemClickListener((p, v, i, id) -> {
            if (i < dirs.size()) tap(dirs.get(i)); else tap(shown.get(i - dirs.size()));
        });
        g.setOnItemLongClickListener((p, v, i, id) -> {
            if (picking) return false;
            if (i < dirs.size()) folderMenu(dirs.get(i)); else noteMenu(shown.get(i - dirs.size()));
            return true;
        });
        root.addView(g, new LinearLayout.LayoutParams(Ui.FILL, 0, 1));
        status = Ui.text(this, "", 14);
        status.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        status.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        root.addView(status);
        setContentView(root);
        incoming(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        incoming(i);
    }

    private void incoming(Intent i) {
        List<Uri> us = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(i.getAction())) us.add(i.getParcelableExtra(Intent.EXTRA_STREAM));
        else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            List<Uri> many = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) us.addAll(many);
        } else if (Intent.ACTION_VIEW.equals(i.getAction())) us.add(i.getData());
        us.removeIf(java.util.Objects::isNull);
        List<Uri> sounds = new ArrayList<>();
        for (Uri u : us) if (RecordingsActivity.isSound(this, u)) sounds.add(u);
        us.removeAll(sounds);
        if (!us.isEmpty()) importFiles(us);
        if (!sounds.isEmpty()) importSounds(sounds);
        setIntent(new Intent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        Index.get(this).refresh(2_000);
        refresh();
        Prefs.get(this).registerOnSharedPreferenceChangeListener(watch);
        Backup.catchUp(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(watch);
    }

    @Override
    public void onBackPressed() {
        if (picking) stopPicking();
        else if (view != SHELF) go(SHELF, "");
        else if (!at.isEmpty()) go(SHELF, parent(at));
        else super.onBackPressed();
    }

    private void go(int view, String folder) {
        this.view = view;
        at = folder;
        picking = false;
        picked.clear();
        refresh();
        grid.setSelection(0);
    }

    private static String parent(String f) { return f.contains("/") ? f.substring(0, f.lastIndexOf('/')) : ""; }
    private static String last(String f) { return f.substring(f.lastIndexOf('/') + 1); }
    private static String pretty(String f) { return f.replace("/", " / "); }

    /** Where new and imported notes go. */
    private String folder() { return view == SHELF ? at : ""; }

    private void refresh() {
        shown.clear();
        dirs.clear();
        Set<String> all = lib.folders();
        if (view == SHELF && !at.isEmpty() && !all.contains(at)) at = "";
        for (Note n : lib.all(view == TRASH)) if (view != SHELF || n.folder.equals(at)) shown.add(n);
        if (view == SHELF) for (String f : all) if (parent(f).equals(at)) dirs.add(f);
        dirs.sort(java.text.Collator.getInstance(Locale.CHINA));
        int sort = Prefs.get(this).getInt("sort", 0);
        shown.sort((a, b) -> sort == 2 ? java.text.Collator.getInstance(Locale.CHINA).compare(a.title, b.title)
                : sort == 1 ? Long.compare(b.created, a.created) : Long.compare(b.modified, a.modified));
        inCloud = Backup.states(this);
        tabs.removeAllViews();
        for (int i = 0; i < VIEWS.length; i++) {
            int to = i;
            TextView t = Ui.button(this, T.s(VIEWS[i]), v -> go(to, ""));
            Ui.selected(t, i == view);
            tabs.addView(t, Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 4)));
        }
        if (view == SHELF) tabs.addView(Ui.button(this, T.s("＋ 新建文件夹"), v -> newFolder(f -> {
            lib.keepFolder(f);
            refresh();
        })), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 4)));
        buildHead();
        empty.setVisibility(shown.isEmpty() && dirs.isEmpty() ? View.VISIBLE : View.GONE);
        empty.setText(view == TRASH ? T.s("回收站是空的") : at.isEmpty() ? T.s("点右上角 + 新建笔记") : T.s("这个文件夹是空的\n\n点右上角 + 在这里新建笔记，或者长按别处的笔记 → 移动到文件夹"));
        showStatus();
        buildBar();
        adapter.notifyDataSetChanged();
    }

    /** Inside a folder: where it is, where its copy goes, and backup of the whole folder. */
    private void buildHead() {
        head.removeAllViews();
        head.setVisibility(view == SHELF && !at.isEmpty() ? View.VISIBLE : View.GONE);
        if (head.getVisibility() == View.GONE) return;
        LinearLayout r = Ui.row(this);
        String up = parent(at), f = at;
        r.addView(Ui.button(this, "‹ " + (up.isEmpty() ? T.s("书架") : last(up)), v -> go(SHELF, up)));
        TextView t = Ui.text(this, pretty(at), 20);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.START);
        t.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 10), 0);
        // The name only as wide as it is, and the menu next to it: at the right edge the tablet's floating ball covers it.
        LinearLayout name = Ui.row(this);
        name.addView(t, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
        name.addView(Ui.icon(this, R.drawable.ic_more, T.s("文件夹操作"), v -> folderMenu(f)), Ui.lp(Ui.dp(this, 46), Ui.dp(this, 46), 0, 0));
        t.setMaxWidth(getResources().getDisplayMetrics().widthPixels / 3);
        r.addView(name, Ui.lp(0, Ui.WRAP, 1, 0));
        boolean on = Backup.autoFolder(this, at) != null;
        r.addView(Ui.button(this, T.s("备份整个文件夹"), v -> cloudFolder(f)), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3)));
        TextView a = Ui.button(this, on ? T.s("✓ 自动备份：开") : T.s("自动备份：关"), v -> autoFolder(f));
        Ui.selected(a, on);
        r.addView(a, Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3)));
        head.addView(r);
        TextView s = Ui.text(this, count(at) + cloudLine(at) + where(at), 13);
        s.setPadding(0, Ui.dp(this, 6), 0, 0);
        head.addView(s);
    }

    private String count(String f) {
        int subs = 0;
        for (String x : lib.folders()) if (parent(x).equals(f)) subs++;
        int k = lib.in(f).size();
        return (k == 0 && subs == 0 ? T.s("空文件夹") : T.s("{0} 本笔记", k)) + (subs > 0 ? T.s(" · {0} 个子文件夹", subs) : "");
    }

    private String cloudLine(String f) {
        List<Note> in = lib.in(f);
        boolean auto = Backup.autoFolder(this, f) != null;
        int ok = 0, old = 0;
        for (Note n : in) {
            int s = inCloud.getOrDefault(n.uuid, 0);
            if (s == 2) ok++;
            else if (s == 1) old++;
        }
        String s = auto ? T.s(" · 自动备份") : "";
        if (in.isEmpty() || inCloud.isEmpty()) return s;
        return s + (ok == in.size() ? T.s(" · 已全部云备份") : ok + old == 0 ? T.s(" · 未云备份") : T.s(" · 云端最新 {0}/{1}", ok, in.size()));
    }

    private String where(String f) {
        List<com.inkdesk.note.sync.Cloud> cs = Backup.clouds(this);
        if (cs.isEmpty()) return T.s(" · 还没有连接云端");
        StringBuilder s = new StringBuilder();
        for (com.inkdesk.note.sync.Cloud c : cs) s.append(s.length() == 0 ? T.s("\n云端位置：") : T.s("，")).append(c.name());
        return s + " → e-tablet" + pretty(com.inkdesk.note.sync.SyncEngine.place(f)).replace(" / ", " → ");
    }

    private void folderMenu(String f) {
        boolean on = Backup.autoFolder(this, f) != null;
        Ui.menu(this, pretty(f), new String[]{T.s("打开"), T.s("备份整个文件夹到云端"), on ? T.s("✓ 自动备份（点一下关闭）") : T.s("打开自动备份"), T.s("重命名"), T.s("移动到…"), T.s("删除文件夹")}, i -> {
            switch (i) {
                case 0: go(SHELF, f); break;
                case 1: cloudFolder(f); break;
                case 2: autoFolder(f); break;
                case 3: Ui.input(this, T.s("文件夹名称"), last(f), false, s -> {
                    String name = Note.cleanFolder(s.replace('/', ' '));
                    if (!name.isEmpty()) moveFolder(f, parent(f).isEmpty() ? name : parent(f) + "/" + name);
                }); break;
                case 4: pickFolder(f, to -> moveFolder(f, to.isEmpty() ? last(f) : to + "/" + last(f))); break;
                default: deleteFolder(f);
            }
        });
    }

    private void cloudFolder(String f) {
        List<Note> in = lib.in(f);
        if (in.isEmpty()) Ui.toast(this, T.s("这个文件夹里还没有笔记"));
        else cloud(in, T.s("「{0}」的 {1} 本笔记", last(f), in.size()));
    }

    private void autoFolder(String f) {
        if (noCloud()) return;
        String by = Backup.autoFolder(this, f);
        if (by != null && !by.equals(f)) {
            Ui.toast(this, T.s("它跟着上一级「{0}」自动备份，请在那里关闭", pretty(by)));
            return;
        }
        if (by != null) {
            Backup.setAutoFolder(this, f, false);
            Ui.toast(this, T.s("已关闭「{0}」的自动备份。云端已有的文件会保留", last(f)));
            refresh();
            return;
        }
        Ui.confirm(this, T.s("自动备份「{0}」？", last(f)), T.s("里面的 {0} 本笔记会上传，之后有改动时每 5 分钟上传一次。以后放进这个文件夹（包括子文件夹）的笔记也一样。{1}", lib.in(f).size(), where(f)), T.s("打开自动备份"), () -> {
            Backup.setAutoFolder(this, f, true);
            refresh();
        });
    }

    private void moveFolder(String from, String to) {
        if (from.equals(to)) return;
        if (Library.inside(to, from)) {
            Ui.toast(this, T.s("文件夹不能放进它自己里面"));
            return;
        }
        if (lib.folders().contains(to)) {
            Ui.toast(this, T.s("已经有同名的文件夹「{0}」", pretty(to)));
            return;
        }
        lib.moveFolder(from, to);
        Backup.folderMoved(this, from, to);
        if (Library.inside(at, from)) at = to + at.substring(from.length());
        refresh();
    }

    private void deleteFolder(String f) {
        List<Note> in = lib.in(f);
        Runnable go = () -> {
            for (Note n : in) lib.trash(n, true);
            Backup.setAutoFolder(this, f, false);
            lib.dropFolder(f);
            if (Library.inside(at, f)) at = parent(f);
            refresh();
        };
        if (in.isEmpty()) go.run();
        else Ui.confirm(this, T.s("删除文件夹「{0}」？", last(f)), T.s("里面的 {0} 本笔记会移到回收站，可以恢复。云端和本机备份里的副本都会保留。", in.size()), T.s("删除"), go);
    }

    private void newFolder(Consumer<String> done) {
        Ui.input(this, at.isEmpty() ? T.s("新文件夹的名称") : T.s("在「{0}」里新建文件夹", last(at)), "", false, s -> {
            String f = Note.cleanFolder(folder() + "/" + s);
            if (!Note.cleanFolder(s).isEmpty()) done.accept(f);
        });
    }

    /** Lets the user choose a folder; "" is the shelf itself. except and what is in it is not offered. */
    private void pickFolder(String except, Consumer<String> done) {
        List<String> fs = new ArrayList<>(lib.folders()), names = new ArrayList<>();
        if (except != null) fs.removeIf(f -> Library.inside(f, except));
        names.add(T.s("＋ 新建文件夹…"));
        names.add(T.s("书架（不放进文件夹）"));
        for (String f : fs) names.add(pretty(f));
        Ui.menu(this, T.s("移动到"), names.toArray(new String[0]), i -> {
            if (i == 0) newFolder(done);
            else done.accept(i == 1 ? "" : fs.get(i - 2));
        });
    }

    private void showStatus() {
        Object[] st = Backup.status(this);
        String err = Prefs.get(this).getString("mirrorError", null);
        status.setText((String) st[1] + (err != null ? T.s(" · 本机备份出错") : ""));
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(Ui.cloudIcon((int) st[0]), 0, 0, 0);
        status.setCompoundDrawablePadding(Ui.dp(this, 8));
        status.setGravity(Gravity.CENTER_VERTICAL);
    }

    private void buildBar() {
        bar.removeAllViews();
        if (picking) {
            bar.addView(Ui.text(this, T.s("已选 {0}", picked.size()), 18), Ui.lp(0, Ui.WRAP, 1, 0));
            add(T.s("全选"), v -> {
                for (Note n : shown) picked.add(n.uuid);
                for (String f : dirs) for (Note n : lib.in(f)) picked.add(n.uuid);
                refresh();
            });
            if (view == TRASH) {
                add(T.s("恢复"), v -> { for (Note n : chosen()) lib.trash(n, false); stopPicking(); });
                add(T.s("彻底删除"), v -> purge(chosen()));
            } else {
                add(T.s("导出"), v -> { if (some()) export(chosen()); });
                add(T.s("云备份"), v -> { if (some()) cloud(chosen(), T.s("{0} 本笔记", picked.size())); });
                add(T.s("移动"), v -> { if (some()) moveTo(chosen()); });
                add(T.s("删除"), v -> { if (some()) trash(chosen()); });
            }
            add(T.s("完成"), v -> stopPicking());
            return;
        }
        bar.addView(Ui.text(this, T.s("笔记"), 24), Ui.lp(0, Ui.WRAP, 1, 0));
        icon(R.drawable.ic_search, T.s("搜索"), v -> SearchActivity.open(this, null));
        icon(R.drawable.ic_mic, T.s("全部录音"), v -> new SoundNav(this, lib, null).show());
        icon(R.drawable.ic_select, T.s("多选"), v -> { picking = true; refresh(); });
        icon(R.drawable.ic_import, T.s("导入"), v -> Ui.menu(this, T.s("导入"), new String[]{T.s("选文件（PDF、图片、录音、笔记、ZIP）"), T.s("整个文件夹（官方笔记导出的内容）")}, i -> {
            if (i == 0) {
                Intent t = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                // The first time Android would show "Recent", which is usually empty. Later it remembers the last folder.
                if (!Prefs.on(this, "picked", false)) t.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                        android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"));
                startActivityForResult(t, PICK_FILE);
            } else Ui.confirm(this, T.s("导入整个文件夹"), T.s("先在平板自带的笔记里把笔记导出（PDF 或图片），再在下一步选中存放它们的文件夹，通常叫 Note。\n\n子文件夹也会保留；以前导入过、没有变化的文件会跳过。原来的文件不会改动。\n\n导入的内容是页面背景：可以在上面书写、批注，但原来的笔迹不能逐笔修改。"), T.s("选择文件夹"), () -> {
                Intent t = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                t.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                        android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Note"));
                startActivityForResult(t, PICK_FOLDER);
            });
        }));
        icon(R.drawable.ic_settings, T.s("排序和设置"), v -> Ui.menu(this, T.s("排序和设置"),
                new String[]{T.s("按最近修改"), T.s("按创建时间"), T.s("按名称"), T.s("设置与备份…")}, i -> {
                    if (i < SORTS.length) {
                        Prefs.get(this).edit().putInt("sort", i).apply();
                        refresh();
                    } else startActivity(new Intent(this, SettingsActivity.class));
                }));
        icon(R.drawable.ic_add, T.s("新建笔记"), v -> create());
    }

    private void add(String s, View.OnClickListener l) { bar.addView(Ui.button(this, s, l), Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(this, 3))); }
    private void icon(int res, String s, View.OnClickListener l) { bar.addView(Ui.icon(this, res, s, l), Ui.lp(Ui.dp(this, 50), Ui.dp(this, 50), 0, 0)); }

    private boolean noCloud() {
        if (!Backup.clouds(this).isEmpty()) return false;
        Ui.confirm(this, T.s("还没有连接云端"), T.s("先在设置里登录 Google Drive 或 Dropbox，再回来备份。"), T.s("去设置"), () -> startActivity(new Intent(this, SettingsActivity.class)));
        return true;
    }

    private void cloud(List<Note> ns, String what) {
        if (noCloud()) return;
        Set<String> ids = new java.util.HashSet<>();
        for (Note n : ns) ids.add(n.uuid);
        Ui.work(this, T.s("正在备份{0}", what), p -> Backup.runCloud(getApplicationContext(), ids), ok -> {
            String bad = Backup.problem(this);
            if (bad == null) stopPicking(); else refresh();
            Ui.toast(this, bad == null ? T.s("{0}已备份到云端", what) : T.s("没有全部成功。{0}", bad));
        });
    }

    private boolean some() {
        if (picked.isEmpty()) Ui.toast(this, T.s("先勾选笔记"));
        return !picked.isEmpty();
    }

    private List<Note> chosen() {
        List<Note> r = new ArrayList<>();
        // Not only the shown ones: a ticked folder stands for the notes in it.
        for (Note n : lib.all(view == TRASH)) if (picked.contains(n.uuid)) r.add(n);
        return r;
    }

    private void stopPicking() {
        picking = false;
        picked.clear();
        refresh();
    }

    private boolean full(String f) {
        List<Note> in = lib.in(f);
        for (Note n : in) if (!picked.contains(n.uuid)) return false;
        return !in.isEmpty();
    }

    private void tap(String f) {
        if (!picking) {
            go(SHELF, f);
            return;
        }
        List<Note> in = lib.in(f);
        if (in.isEmpty()) Ui.toast(this, T.s("这个文件夹里还没有笔记"));
        boolean on = !full(f);
        for (Note n : in) if (on) picked.add(n.uuid); else picked.remove(n.uuid);
        buildBar();
        adapter.notifyDataSetChanged();
    }

    private void tap(Note n) {
        if (picking) {
            if (!picked.remove(n.uuid)) picked.add(n.uuid);
            buildBar();
            adapter.notifyDataSetChanged();
        } else if (n.trashed != 0) {
            Ui.menu(this, n.title, new String[]{T.s("恢复"), T.s("彻底删除")}, i -> {
                if (i == 0) {
                    lib.trash(n, false);
                    refresh();
                } else purge(java.util.Collections.singletonList(n));
            });
        } else {
            EditorActivity.open(this, n);
        }
    }

    private void create() {
        Ui.menu(this, T.s("新笔记的模板"), T.all(Templates.NAMES), i -> {
            String day = new SimpleDateFormat(T.s("M月d日 HH.mm"), T.locale()).format(new Date());
            EditorActivity.open(this, lib.create(T.s("{0} 笔记", day), folder(), Templates.IDS[i]));
        });
    }

    private void noteMenu(Note n) {
        List<Note> one = java.util.Collections.singletonList(n);
        if (n.trashed != 0) {
            tap(n);
            return;
        }
        Ui.menu(this, n.title, new String[]{T.s("重命名"), T.s("移动到文件夹"), T.s("复制一份"), T.s("导出"), T.s("信息"), T.s("删除")}, i -> {
            switch (i) {
                case 0: Ui.input(this, T.s("笔记名称"), n.title, false, s -> { if (!s.isEmpty()) lib.rename(n, s); Backup.soon(this); refresh(); }); break;
                case 1: moveTo(one); break;
                case 2: Ui.work(this, T.s("复制笔记"), p -> lib.duplicate(n), c -> refresh()); break;
                case 3: export(one); break;
                case 4: info(n); break;
                default: trash(one);
            }
        });
    }

    private void info(Note n) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
        StringBuilder s = new StringBuilder(T.s("页数：{0}\n创建：{1}\n修改：{2}", n.pages.size(), f.format(new Date(n.created)), f.format(new Date(n.modified))));
        for (int i = n.previousNames.length() - 1; i >= 0; i--) {
            org.json.JSONObject o = n.previousNames.optJSONObject(i);
            s.append(i == n.previousNames.length() - 1 ? T.s("\n\n曾用名：") : "").append("\n").append(T.s("{0}（到 {1}）", o.optString("name"), f.format(new Date(o.optLong("until")))));
        }
        s.append(T.s("\n\n文件夹：")).append(n.folder.isEmpty() ? T.s("无") : pretty(n.folder));
        s.append(T.s("\n\n永久编号（改名、移动都不变，云端靠它认出同一本笔记）：\n")).append(n.uuid);
        String in = Backup.places(this, n);
        if (!in.isEmpty()) s.append(T.s("\n\n云端位置：")).append(in);
        new AlertDialog.Builder(this).setTitle(n.title).setMessage(s).setPositiveButton(T.s("关闭"), null).show();
    }

    private void moveTo(List<Note> ns) {
        String from = at;
        boolean tree = view == SHELF;
        pickFolder(null, to -> {
            for (Note n : ns) {
                // Notes of a ticked folder keep their place below it.
                String below = !tree || n.folder.equals(from) ? "" : from.isEmpty() ? n.folder : n.folder.substring(from.length() + 1);
                lib.place(n, n.title, to + "/" + below);
            }
            Backup.soon(this);
            stopPicking();
        });
    }

    private void trash(List<Note> ns) {
        Ui.confirm(this, T.s("删除 {0} 本笔记？", ns.size()), T.s("会先移到回收站，可以恢复。云端和本机备份里的副本都会保留。"), T.s("删除"), () -> {
            for (Note n : ns) lib.trash(n, true);
            stopPicking();
        });
    }

    private void purge(List<Note> ns) {
        if (ns.isEmpty()) return;
        Ui.confirm(this, T.s("彻底删除 {0} 本笔记？", ns.size()), T.s("应用内的内容不能再恢复。云端和 {0} 里的副本会保留。", EditorActivity.shortPath(Exporter.folder("备份", "Backups"))), T.s("彻底删除"), () -> {
            for (Note n : ns) lib.purge(n);
            stopPicking();
        });
    }

    private void export(List<Note> ns) {
        Ui.menu(this, T.s("导出 {0} 本", ns.size()), new String[]{"PDF", T.s("可编辑原件（.mohen）"), T.s("两种都要"), T.s("打包成一个 ZIP（PDF，保留文件夹）"), T.s("打包成一个 ZIP（原件，保留文件夹）")}, i ->
                Ui.work(this, T.s("导出"), p -> {
                    List<String> bad = new ArrayList<>();
                    int k = 0;
                    if (i >= 3) {
                        Exporter.exportZip(this, lib, ns, i == 4, p, bad);
                        return bad;
                    }
                    for (Note n : ns) {
                        p.accept(T.s("{0} / {1}　{2}", ++k, ns.size(), n.title));
                        try {
                            if (i != 1) Exporter.exportPdf(this, lib, n);
                            if (i != 0) Exporter.exportContainer(lib, n);
                        } catch (java.io.IOException | RuntimeException e) {
                            android.util.Log.e("Mohen", "export", e);
                            bad.add(T.s("{0}：{1}", n.title, e.getMessage()));
                        }
                    }
                    return bad;
                }, bad -> {
                    stopPicking();
                    new AlertDialog.Builder(this).setTitle(bad.isEmpty() ? T.s("导出完成") : T.s("{0} 本没有导出成功", bad.size()))
                            .setMessage((bad.isEmpty() ? T.s("{0} 本笔记已保存到：\n", ns.size()) : T.s("{0}\n\n其余已保存到：\n", String.join("\n", bad)))
                                    + EditorActivity.shortPath(Exporter.folder("导出", "Exports"))).setPositiveButton(T.s("好"), null).show();
                }));
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == PICK_FOLDER && result == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            Ui.work(this, T.s("导入文件夹"), p -> Folders.take(this, lib, tree, p), r -> {
                refresh();
                Index.get(this).refresh(0);
                new AlertDialog.Builder(this).setTitle(r.made > 0 ? T.s("导入了 {0} 本笔记", r.made) : r.bad.isEmpty() ? T.s("没有新的内容") : T.s("没有导入成功")).setMessage(r.text()).setPositiveButton(T.s("好"), null).show();
            });
            return;
        }
        if (code != PICK_FILE || result != RESULT_OK || data == null) return;
        Prefs.get(this).edit().putBoolean("picked", true).apply();
        List<Uri> us = new ArrayList<>();
        if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) us.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) us.add(data.getData());
        if (!us.isEmpty()) importFiles(us);
    }

    /** A sound file belongs to a note: one of the latest ones, or a new one. */
    private void importSounds(List<Uri> us) {
        List<Note> all = lib.all(false);
        all.sort((a, b) -> Long.compare(b.modified, a.modified));
        String[] names = new String[Math.min(all.size(), 30) + 1];
        names[0] = T.s("＋ 新建一本笔记");
        for (int i = 1; i < names.length; i++) names[i] = (all.get(i - 1).folder.isEmpty() ? "" : all.get(i - 1).folder + " / ") + all.get(i - 1).title;
        Ui.menu(this, T.s("把录音放进哪本笔记？"), names, i -> Ui.work(this, T.s("导入声音"), p -> {
            Note n = i > 0 ? all.get(i - 1) : lib.create(Importer.displayName(this, us.get(0)).replaceFirst("\\.[A-Za-z0-9]{3,4}$", ""), folder(), "blank");
            for (Uri u : us) RecordingsActivity.take(this, n, u);
            return n;
        }, n -> {
            refresh();
            RecordingsActivity.open(this, n, null, -1, null);
        }));
    }

    private void importFiles(List<Uri> us) {
        Ui.work(this, T.s("导入"), p -> {
            List<Note> made = new ArrayList<>();
            List<String> bad = new ArrayList<>();
            for (Uri u : us) {
                String name = Importer.displayName(this, u);
                p.accept(name);
                try {
                    made.addAll(Importer.importFile(this, lib, u, folder(), p));
                } catch (java.io.IOException e) {
                    bad.add(T.s("{0}：{1}", name, e.getMessage()));
                }
            }
            if (!bad.isEmpty()) throw new java.io.IOException(String.join("\n", bad));
            return made;
        }, made -> {
            refresh();
            Index.get(this).refresh(0);
            if (made.size() == 1) EditorActivity.open(this, made.get(0));
        });
        Ui.MAIN.postDelayed(this::refresh, 1500);
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return dirs.size() + shown.size(); }
        @Override public Object getItem(int i) { return i; }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            LinearLayout v = (LinearLayout) old;
            if (v == null) {
                v = Ui.column(LibraryActivity.this);
                ImageView im = new ImageView(LibraryActivity.this);
                im.setScaleType(ImageView.ScaleType.FIT_CENTER);
                im.setPadding(4, 4, 4, 4);
                v.addView(im, new LinearLayout.LayoutParams(Ui.FILL, Ui.dp(LibraryActivity.this, 270)));
                TextView t = Ui.text(LibraryActivity.this, "", 15);
                t.setMaxLines(2);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                v.addView(t);
                v.addView(Ui.text(LibraryActivity.this, "", 12));
            }
            ImageView im = (ImageView) v.getChildAt(0);
            TextView name = (TextView) v.getChildAt(1), line = (TextView) v.getChildAt(2);
            name.setTypeface(i < dirs.size() ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            if (i < dirs.size()) {
                String f = dirs.get(i);
                boolean on = picking && full(f);
                im.setTag(null);
                im.setImageResource(R.drawable.ic_folder);
                im.setBackground(on ? Ui.box(LibraryActivity.this, Color.WHITE, 4, 2) : null);
                name.setText((on ? "✓ " : "") + last(f));
                line.setText(count(f) + cloudLine(f));
                return v;
            }
            Note n = shown.get(i - dirs.size());
            boolean on = picked.contains(n.uuid);
            im.setBackground(Ui.box(LibraryActivity.this, Color.WHITE, on ? 4 : 0.7f, 2));
            Thumbs.into(im, lib, n, n.pages.get(0));
            name.setText((on ? "✓ " : "") + n.title);
            line.setText(T.s("{0}{1} · {2} 页{3}", (view != SHELF && !n.folder.isEmpty() ? pretty(n.folder) + " · " : ""), new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(n.modified)), n.pages.size(), T.s(CLOUD[inCloud.getOrDefault(n.uuid, 0)])));
            return v;
        }
    }
}
