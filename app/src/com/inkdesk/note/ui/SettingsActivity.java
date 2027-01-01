package com.inkdesk.note.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.inkdesk.note.T;
import com.inkdesk.note.Prefs;
import com.inkdesk.note.R;
import com.inkdesk.note.ink.StrokeBuilder;
import com.inkdesk.note.rec.Speech;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.search.Handwriting;
import com.inkdesk.note.search.Index;
import com.inkdesk.note.search.Translate;
import com.inkdesk.note.sync.Backup;
import com.inkdesk.note.sync.Cloud;
import com.inkdesk.note.sync.Dropbox;
import com.inkdesk.note.sync.GoogleDrive;
import com.inkdesk.note.sync.Secrets;
import com.inkdesk.note.sync.SyncEngine;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Writing preferences, cloud accounts, backup now, restore. */
public class SettingsActivity extends Activity {
    private LinearLayout list;
    private volatile boolean polling;
    private final Runnable redraw = this::build;
    private TextView pack;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            String s = Speech.status(SettingsActivity.this, null);
            if (s != null && !s.contentEquals(pack.getText())) pack.setText(s);
            Ui.MAIN.postDelayed(this, 3000);
        }
    };
    /** Shows the result as soon as a backup in the background ends. A field, because the preferences keep only a weak reference. */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener watch = (p, key) -> {
        if (key != null && (key.startsWith("ok ") || key.startsWith("error ") || key.startsWith("mirror"))) runOnUiThread(this::build);
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout bar = Ui.row(this);
        bar.addView(Ui.icon(this, R.drawable.ic_back, T.s("返回"), v -> finish()), Ui.lp(Ui.dp(this, 50), Ui.dp(this, 50), 0, Ui.dp(this, 4)));
        bar.addView(Ui.text(this, T.s("设置与备份"), 22));
        root.addView(bar);
        ScrollView sv = new ScrollView(this);
        list = Ui.column(this);
        list.setPadding(Ui.dp(this, 24), 0, Ui.dp(this, 24), Ui.dp(this, 40));
        sv.addView(list);
        root.addView(sv);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        build();
        Ui.MAIN.postDelayed(poll, 3000);
        com.inkdesk.note.rec.Recorder.watchers.add(redraw);
        Prefs.get(this).registerOnSharedPreferenceChangeListener(watch);
    }

    @Override
    protected void onPause() {
        super.onPause();
        com.inkdesk.note.rec.Recorder.watchers.remove(redraw);
        Ui.MAIN.removeCallbacks(poll);
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(watch);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        polling = false;
    }

    // ---- list ----

    private void head(String s) {
        TextView t = Ui.text(this, s, 18);
        t.setPadding(0, Ui.dp(this, 22), 0, Ui.dp(this, 4));
        t.getPaint().setFakeBoldText(true);
        list.addView(t);
    }

    private void languages() {
        Ui.work(this, T.s("下载语言包"), p -> {
            p.accept(T.s("手写识别（中文、英文）…"));
            Handwriting.download();
            p.accept(T.s("翻译（中文 ⇄ 英文）…"));
            Translate.download();
            return true;
        }, ok -> {
            Index.get(this).refresh(0);
            build();
        });
    }

    private TextView item(String title, String value, Runnable r) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        row.addView(Ui.text(this, title, 16), Ui.lp(0, Ui.WRAP, 1, 0));
        TextView v = Ui.text(this, value, 15);
        v.setMaxWidth(Ui.dp(this, 330));
        row.addView(v);
        if (r != null) row.setOnClickListener(x -> r.run());
        list.addView(row);
        View line = new View(this);
        line.setBackgroundColor(0xFFBBBBBB);
        list.addView(line, new LinearLayout.LayoutParams(Ui.FILL, 1));
        return v;
    }

    private void toggle(String title, String key, boolean def) {
        boolean on = Prefs.on(this, key, def);
        item(title, on ? T.s("开") : T.s("关"), () -> {
            Prefs.get(this).edit().putBoolean(key, !on).apply();
            build();
        });
    }

    private String when(String key) {
        long t = Prefs.get(this).getLong(key, 0);
        return t == 0 ? T.s("还没有备份过") : T.s("最近一次 {0}", new SimpleDateFormat(T.s("M月d日 HH:mm"), T.locale()).format(new Date(t)));
    }

    private void build() {
        list.removeAllViews();
        head(T.s("书写"));
        int p = Prefs.get(this).getInt("pressure", 1);
        item(T.s("笔压手感"), new String[]{T.s("轻（轻轻写就粗）"), T.s("适中"), T.s("重（用力才粗）")}[p], () -> {
            Prefs.get(this).edit().putInt("pressure", (p + 1) % 3).apply();
            StrokeBuilder.pressureGamma = Prefs.gamma(this);
            build();
        });
        boolean standard = Prefs.on(this, "standardInk", false), vendor = com.inkdesk.note.ink.InkView.vendorAvailable();
        item(T.s("书写方式"), !vendor ? T.s("通用（这台平板没有可用的厂商接口）") : standard ? T.s("通用") : T.s("厂商低延迟接口"), !vendor ? null : () -> {
            Prefs.get(this).edit().putBoolean("standardInk", !standard).apply();
            Ui.toast(this, T.s("下次打开笔记时生效"));
            build();
        });
        if (!vendor || standard) {
            int f = Prefs.get(this).getInt("fingerInk", 0);
            item(T.s("用手指写字（两指缩放）"), new String[]{T.s("自动：没有手写笔时可以"), T.s("可以"), T.s("不可以")}[f], () -> {
                Prefs.get(this).edit().putInt("fingerInk", (f + 1) % 3).apply();
                build();
            });
        }
        toggle(T.s("画完停住不抬笔，自动变规整图形"), "shape", true);
        toggle(T.s("手指左右滑动翻页"), "fingerTurn", true);
        toggle(T.s("擦除后深度清残影（擦过的地方会闪一下）"), "deepErase", true);
        int every = Prefs.get(this).getInt("deepEvery", 6);
        item(T.s("翻页时全屏清残影"), every == 0 ? T.s("从不") : T.s("每 {0} 页", every), () -> {
            Prefs.get(this).edit().putInt("deepEvery", every == 0 ? 1 : every == 1 ? 6 : every == 6 ? 12 : 0).apply();
            build();
        });

        item("语言 / Language", new String[]{T.s("跟随系统"), "中文", "English"}[Math.max(0, java.util.Arrays.asList("", "zh", "en").indexOf(Prefs.get(this).getString("lang", "")))], () ->
                Ui.menu(this, "语言 / Language", new String[]{T.s("跟随系统"), "中文", "English"}, i -> {
                    Prefs.get(this).edit().putString("lang", new String[]{"", "zh", "en"}[i]).apply();
                    com.inkdesk.note.App.language(this);
                    // Every open page was drawn in the old language.
                    startActivities(new Intent[]{new Intent(this, LibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK),
                            new Intent(this, SettingsActivity.class)});
                }));

        head(T.s("搜索和翻译"));
        toggle(T.s("荧光笔划过 PDF 文字时自动翻译"), "markTranslate", T.lang().equals("zh"));
        TextView langs = item(T.s("离线语言包（中英手写识别、中英翻译）"), T.s("正在检查…"), this::languages);
        TextView found = item(T.s("可搜索的页面"), T.s("正在统计…"), () -> SearchActivity.open(this, null));
        Ui.BG.execute(() -> {
            boolean ink = Handwriting.ready(), tr = Translate.ready();
            int[] c = Index.get(this).counts();
            runOnUiThread(() -> {
                langs.setText(ink && tr ? T.s("已下载") : ink ? T.s("缺翻译包，点按下载") : tr ? T.s("缺识别包，点按下载") : T.s("点按下载（约 70 MB）"));
                found.setText(T.s("文字 {0} 页，手写 {1} 页", c[0], c[1]));
            });
        });

        head(T.s("录音和转文字"));
        String doing = Speech.status(this, null), bad = Speech.error(this, null);
        pack = item(T.s("离线语音包（中文、英文，176 MB）"), doing != null ? doing : Speech.ready(this) ? T.s("已下载") : bad != null ? T.s("出错：{0}，点按重试", bad) : T.s("点按下载"), () -> {
            if (Speech.status(this, null) != null) build();
            else if (!Speech.ready(this)) {
                try {
                    Speech.download(this);
                } catch (IOException e) {
                    Ui.toast(this, e.getMessage());
                }
                Ui.toast(this, T.s("正在后台下载，可以继续用平板"));
                build();
            } else Ui.confirm(this, T.s("删除语音包？"), T.s("已有的文字稿不受影响，以后转文字要重新下载。"), T.s("删除"), () -> { Speech.removeModel(this); build(); });
        });
        toggle(T.s("录完自动转文字"), "autoStt", false);

        head(T.s("本机备份"));
        String err = Prefs.get(this).getString("mirrorError", null);
        item(T.s("自动保存一份到 {0}", EditorActivity.shortPath(com.inkdesk.note.io.Exporter.folder("备份", "Backups"))), err == null ? when("mirrorOk") : T.s("出错：{0}", err), null);

        head(T.s("云端备份"));
        account("Dropbox", "dropbox", this::dropboxLogin);
        account("Google Drive", "google", this::googleLogin);
        toggle(T.s("云端 e-tablet 文件夹里放 PDF"), "cloudPdf", true);
        toggle(T.s("自动备份只用 Wi-Fi"), "wifiOnly", false);
        item(T.s("备份全部笔记到云端"), T.s("只上传有改动的"), this::syncNow);
        int autos = Backup.autoCount(this);
        item(T.s("自动备份的笔记"), autos == 0 ? T.s("没有。在书架打开一个文件夹，点「自动备份」；单本笔记在笔记里：更多 → 云端备份") : T.s("{0} 本，有改动时每 5 分钟一次。开关在文件夹里，或者笔记里：更多 → 云端备份", autos), null);
        item(T.s("从云端恢复笔记"), "", this::restore);
        TextView t = Ui.text(this, T.s("笔记不会自己上传。在书架打开一个文件夹，点「备份整个文件夹」或「自动备份」；也可以用「多选」勾选几本，再点「云备份」。\n云端 e-tablet 文件夹里是 PDF，书架上的每个文件夹在那里都是同名的子文件夹。可以继续编辑的原件收在其中的 .inkdesk 文件夹，恢复笔记要用，请不要删。\n备份是单向的：在这里删除笔记，云端文件会保留。每本笔记有一个永久编号：备份过的笔记改名或移动后，云端的同一个文件会自动跟着改，不会多出副本。"), 13);
        t.setPadding(0, Ui.dp(this, 12), 0, 0);
        list.addView(t);
    }

    private void account(String name, String secret, Runnable login) {
        if (Secrets.get(this, secret) == null) {
            item(name, T.s("未连接，点这里登录"), login);
            return;
        }
        String err = Prefs.get(this).getString("error " + name, null);
        item(name, err == null ? T.s("已连接，{0}", when("ok " + name)) : T.s("出错：{0}", err), () ->
                Ui.menu(this, name, new String[]{T.s("重新登录"), T.s("断开连接")}, i -> {
                    if (i == 0) login.run();
                    else Ui.confirm(this, T.s("断开 {0}？", name), T.s("云端已有的文件会保留，之后不再上传。"), T.s("断开"), () -> {
                        try {
                            Secrets.put(this, secret, null);
                        } catch (IOException e) {
                            Ui.toast(this, e.getMessage());
                        }
                        Backup.forget(this, name);
                        build();
                    });
                }));
    }

    // ---- login ----

    private void dropboxLogin() {
        Ui.input(this, "Dropbox App key", Prefs.get(this).getString("dropboxKey", ""), false, key -> {
            if (key.isEmpty()) return;
            Prefs.get(this).edit().putString("dropboxKey", key).apply();
            String verifier = Dropbox.newVerifier(), url = Dropbox.loginUrl(key, verifier);
            openBrowser(url);
            Ui.input(this, T.s("在浏览器里登录并允许后，把显示的授权码粘贴到这里"), "", false, code -> {
                if (code.isEmpty()) return;
                Ui.work(this, T.s("连接 Dropbox"), p -> {
                    Secrets.put(this, "dropbox", Dropbox.exchange("https://api.dropboxapi.com", key, verifier, code));
                    return true;
                }, ok -> connected("Dropbox"));
            });
        });
    }

    private void googleLogin() {
        Ui.input(this, "Google Client ID", Prefs.get(this).getString("googleId", ""), false, id -> {
            if (id.isEmpty()) return;
            Prefs.get(this).edit().putString("googleId", id).apply();
            Ui.input(this, "Google Client secret", "", false, secret -> Ui.work(this, T.s("连接 Google"), p -> {
                if (!secret.isEmpty()) Secrets.put(this, "googleSecret", secret);
                return GoogleDrive.startLogin("https://oauth2.googleapis.com", id);
            }, o -> waitForGoogle(id, o)));
        });
    }

    private void waitForGoogle(String id, JSONObject o) {
        String code = o.optString("user_code"), url = o.optString("verification_url", "https://www.google.com/device");
        polling = true;
        AlertDialog d = new AlertDialog.Builder(this).setTitle(T.s("在手机或电脑上打开\n{0}", url))
                .setMessage(T.s("输入这个代码并允许访问：\n\n{0}\n\n完成后这里会自动继续。", code))
                .setNegativeButton(T.s("取消"), null).setNeutralButton(T.s("用平板浏览器打开"), (x, i) -> openBrowser(url)).create();
        d.show();
        // The browser button must not close the dialog, or the login would stop being watched.
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> openBrowser(url));
        d.setOnDismissListener(x -> polling = false);
        String secret = Secrets.get(this, "googleSecret");
        new Thread(() -> {
            long end = System.currentTimeMillis() + o.optLong("expires_in", 1800) * 1000, wait = Math.max(5, o.optLong("interval", 5)) * 1000 + 1000;
            String fail = T.s("代码已过期，请重新登录");
            while (polling && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(wait);
                    String t = GoogleDrive.pollLogin("https://oauth2.googleapis.com", id, secret == null ? "" : secret, o.optString("device_code"));
                    if (t == null) continue;
                    Secrets.put(this, "google", t);
                    Ui.MAIN.post(() -> { d.dismiss(); connected("Google Drive"); });
                    return;
                } catch (java.net.SocketTimeoutException | java.net.ConnectException | java.net.UnknownHostException e) {
                    fail = T.s("网络连接失败");
                } catch (IOException | InterruptedException e) {
                    fail = e.getMessage();
                    break;
                }
            }
            String msg = fail;
            if (polling) Ui.MAIN.post(() -> { d.dismiss(); Ui.toast(this, msg); });
        }, "google-login").start();
    }

    private void openBrowser(String url) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(T.s("登录链接"), url));
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // The stock reader's browser shell also claims web links but is not meant for sign-in pages.
            if (getPackageManager().getLaunchIntentForPackage("com.android.chrome") != null) i.setPackage("com.android.chrome");
            startActivity(i);
        } catch (android.content.ActivityNotFoundException e) {
            Ui.toast(this, T.s("没有可用的浏览器，链接已复制"));
        }
    }

    private void connected(String name) {
        Prefs.get(this).edit().remove("error " + name).apply();
        build();
        Ui.toast(this, T.s("已连接 {0}。哪些笔记上传由你决定：书架 → 多选 → 云备份", name));
    }

    // ---- backup and restore ----

    private void syncNow() {
        if (Backup.clouds(this).isEmpty()) {
            Ui.toast(this, T.s("还没有连接云端。本机备份会自动进行"));
            Backup.schedule(this, 1000);
            return;
        }
        Ui.work(this, T.s("正在备份"), p -> Backup.runCloud(getApplicationContext(), null), ok -> {
            build();
            String bad = Backup.problem(this);
            Ui.toast(this, bad == null ? T.s("全部笔记已备份到云端") : T.s("没有全部成功。{0}", bad));
        });
    }

    private void restore() {
        List<Cloud> cs = Backup.clouds(this);
        if (cs.isEmpty()) {
            Ui.toast(this, T.s("先连接 Dropbox 或 Google Drive"));
            return;
        }
        String[] names = new String[cs.size()];
        for (int i = 0; i < names.length; i++) names[i] = cs.get(i).name();
        Ui.menu(this, T.s("从哪里恢复？"), names, i -> Ui.work(this, T.s("读取备份列表"), p -> {
            List<SyncEngine.Backup> r = new ArrayList<>();
            for (SyncEngine.Backup b : Backup.engine(this, cs.get(i)).backups()) if (Library.get(this).find(b.uuid) == null) r.add(b);
            r.sort((a, b) -> Long.compare(b.modified, a.modified));
            return r;
        }, r -> chooseRestore(cs.get(i), r)));
    }

    private void chooseRestore(Cloud c, List<SyncEngine.Backup> r) {
        if (r.isEmpty()) {
            Ui.toast(this, T.s("云端的笔记本机都有"));
            return;
        }
        String[] names = new String[r.size()];
        boolean[] on = new boolean[r.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = (r.get(i).folder == null || r.get(i).folder.isEmpty() ? "" : r.get(i).folder + " / ") + r.get(i).name + (r.get(i).deletedLocally ? T.s("（本机已删除）") : "");
            on[i] = !r.get(i).deletedLocally;
        }
        new AlertDialog.Builder(this).setTitle(T.s("恢复哪些笔记？")).setMultiChoiceItems(names, on, (d, i, v) -> on[i] = v)
                .setNegativeButton(T.s("取消"), null).setPositiveButton(T.s("恢复"), (d, x) -> Ui.work(this, T.s("恢复"), p -> {
                    Library lib = Library.get(this);
                    SyncEngine e = Backup.engine(this, c);
                    int n = 0;
                    List<String> bad = new ArrayList<>();
                    for (int i = 0; i < on.length; i++) {
                        if (!on[i]) continue;
                        p.accept(r.get(i).name);
                        File f = new File(getCacheDir(), "restore.mohen");
                        try {
                            e.fetch(r.get(i), f);
                            Note got = lib.importContainer(new FileInputStream(f), false);
                            if (!got.uuid.equals(r.get(i).uuid)) continue;
                            n++;
                            // The note may have been moved after its last upload; then only the record knows where it belongs.
                            if (r.get(i).folder != null) lib.place(got, r.get(i).name, r.get(i).folder);
                        } catch (Cloud.AuthNeeded x1) {
                            throw x1;
                        } catch (IOException | RuntimeException x1) {
                            // One file that is gone or damaged must not keep the others from coming back.
                            android.util.Log.e("Mohen", "restore", x1);
                            bad.add(T.s("《{0}》{1}", r.get(i).name, x1.getMessage()));
                        } finally {
                            f.delete();
                        }
                    }
                    return new Object[]{n, bad};
                }, res -> {
                    int n = (int) res[0];
                    List<?> bad = (List<?>) res[1];
                    if (n > 0) Backup.schedule(this, 1000);
                    if (!bad.isEmpty()) {
                        StringBuilder t = new StringBuilder();
                        for (Object b : bad) t.append(b).append("\n");
                        new AlertDialog.Builder(this).setTitle(T.s("恢复了 {0} 本，{1} 本没有成功", n, bad.size())).setMessage(t).setPositiveButton(T.s("好"), null).show();
                    } else Ui.toast(this, n == 0 ? T.s("没有勾选要恢复的笔记") : T.s("已恢复 {0} 本笔记，可以继续编辑", n));
                })).show();
    }
}
