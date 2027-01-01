package com.inkdesk.note.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.widget.ImageView;

import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.io.Exporter;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import java.io.File;
import java.io.FileOutputStream;

/** Page previews, cached on disk and keyed by the page file's state so they can never be stale. */
final class Thumbs {
    static final int WIDTH = 400;

    private Thumbs() {}

    static void into(ImageView v, Library lib, Note n, Note.Page p) {
        Context c = v.getContext().getApplicationContext();
        File ink = lib.pageFile(n, p);
        StringBuilder vis = new StringBuilder();
        for (Note.Layer l : n.layers) vis.append(l.visible ? '1' : '0');
        String key = p.id + "-" + ink.length() + "-" + ink.lastModified() + "-" + p.template + "-" + vis;
        if (key.equals(v.getTag())) return;
        v.setTag(key);
        v.setImageDrawable(null);
        Ui.BG.execute(() -> {
            File dir = new File(c.getCacheDir(), "thumbs"), f = new File(dir, key + ".png");
            Bitmap b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
            if (b == null) {
                try {
                    b = InkPaint.thumbnail(lib, n, p, Exporter.elements(lib, n, p), WIDTH);
                    dir.mkdirs();
                    File[] old = dir.listFiles((d, name) -> name.startsWith(p.id));
                    if (old != null) for (File o : old) o.delete();
                    try (FileOutputStream out = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, out); }
                } catch (Exception e) {
                    Log.e("Mohen", "thumbnail", e);
                }
            }
            Bitmap done = b;
            Ui.MAIN.post(() -> { if (key.equals(v.getTag())) v.setImageBitmap(done); });
        });
    }
}
