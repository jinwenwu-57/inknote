package com.inkdesk.note.io;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Takes over a whole folder, such as the one where a tablet's own notes app puts its exports. Can be repeated: files
 * that were taken before and have not changed are skipped; changed ones become a new note, so nothing written on the
 * earlier one is lost.
 */
public final class Folders {
    private Folders() {}

    public static final class Result {
        public int made, before, other;
        public final List<String> bad = new ArrayList<>();

        public String text() {
            StringBuilder s = new StringBuilder();
            if (made > 0) s.append(T.s("分组和文件夹的名字一样。\n"));
            if (before > 0) s.append(T.s("以前导入过、没有变化的 {0} 个文件已跳过。\n", before));
            if (other > 0) s.append(T.s("另有 {0} 个文件不是 PDF、图片或墨痕笔记，没有导入。\n", other));
            if (made + before + other == 0 && bad.isEmpty()) s.append(T.s("这个文件夹是空的。\n"));
            if (!bad.isEmpty()) s.append(T.s("\n没有成功：\n")).append(String.join("\n", bad));
            return s.toString().trim();
        }
    }

    private static final class Item {
        Uri uri;
        String name, folder, stamp;
    }

    public static Result take(Context c, Library lib, Uri tree, Consumer<String> progress) throws IOException {
        List<Item> all = new ArrayList<>();
        String root = DocumentsContract.getTreeDocumentId(tree);
        try {
            list(c, tree, root, title(c, tree, root), all, 0);
        } catch (RuntimeException e) {
            throw new IOException(T.s("无法读取这个文件夹：{0}", e.getMessage()), e);
        }
        all.sort((a, b) -> (a.folder + "/" + a.name).compareTo(b.folder + "/" + b.name));
        Result r = new Result();
        File log = new File(c.getFilesDir(), "taken.json");
        JSONObject taken = read(log);
        int i = 0;
        for (Item f : all) {
            i++;
            if (!f.name.toLowerCase(Locale.ROOT).matches(".*\\.(pdf|png|jpe?g|webp|bmp|mohen|inknote|zip)")) {
                r.other++;
                continue;
            }
            String key = f.uri.toString(), was = taken.optString(key, null);
            if (f.stamp.equals(was)) {
                r.before++;
                continue;
            }
            progress.accept(T.s("{0} / {1}　{2}", i, all.size(), f.name));
            try {
                List<Note> ns = Importer.importFile(c, lib, f.uri, f.folder, x -> {});
                for (Note n : ns) {
                    boolean change = false;
                    if (was != null) {
                        n.title += T.s("（{0}更新）", new SimpleDateFormat(T.s("M月d日"), T.locale()).format(new Date()));
                        change = true;
                    }
                    if (n.folder.isEmpty()) {
                        n.folder = Note.cleanFolder(f.folder);
                        change = true;
                    }
                    if (change) lib.save(n);
                }
                r.made += ns.size();
                // Written after each file: an interrupted import goes on where it stopped.
                taken.put(key, f.stamp);
                write(log, taken);
            } catch (IOException e) {
                r.bad.add(T.s("{0}：{1}", f.name, e.getMessage()));
            } catch (JSONException e) {
                throw new IOException(e);
            }
        }
        return r;
    }

    private static void write(File f, JSONObject o) throws IOException {
        File t = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(t)) {
            out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!t.renameTo(f)) throw new IOException(T.s("无法保存导入记录"));
    }

    private static JSONObject read(File f) {
        if (f.exists()) try (InputStream in = new FileInputStream(f)) {
            return new JSONObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            android.util.Log.w("Mohen", "taken: " + e);
        }
        return new JSONObject();
    }

    private static String title(Context c, Uri tree, String id) {
        try (Cursor q = c.getContentResolver().query(DocumentsContract.buildDocumentUriUsingTree(tree, id), new String[]{Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        }
        return T.s("导入");
    }

    private static void list(Context c, Uri tree, String id, String folder, List<Item> out, int depth) {
        if (depth > 8) return;
        try (Cursor q = c.getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), new String[]{
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE}, null, null, null)) {
            while (q != null && q.moveToNext()) {
                String name = q.getString(1);
                if (name == null || name.startsWith(".")) continue;
                if (Document.MIME_TYPE_DIR.equals(q.getString(2))) {
                    list(c, tree, q.getString(0), folder + "/" + name, out, depth + 1);
                    continue;
                }
                Item f = new Item();
                f.uri = DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0));
                f.name = name;
                f.folder = folder;
                f.stamp = q.getLong(3) + "/" + q.getLong(4);
                out.add(f);
            }
        }
    }
}
