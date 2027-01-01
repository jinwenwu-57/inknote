package com.inkdesk.note.io;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Edit;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.ImageEl;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class Importer {
    private static final int MAX_IMAGE = 2600;

    private Importer() {}

    public static String displayName(Context c, Uri u) {
        try (Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        } catch (RuntimeException e) {
            // some providers do not implement query
        }
        return u.getLastPathSegment() == null ? T.s("导入") : u.getLastPathSegment();
    }

    /** Copies the source to a temp file first: PDFs can be larger than the memory we may use. */
    private static File fetch(Context c, Uri u) throws IOException {
        File f = File.createTempFile("import", null, c.getCacheDir());
        try (InputStream in = c.getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new IOException(T.s("打不开文件"));
            Files.pump(in, out);
            return f;
        } catch (SecurityException e) {
            f.delete();
            throw new IOException(T.s("没有读取这个文件的权限"), e);
        } catch (IOException e) {
            f.delete();
            throw e;
        }
    }

    private static byte[] read(Context c, Uri u) throws IOException {
        File f = fetch(c, u);
        try {
            return bytes(f);
        } finally {
            f.delete();
        }
    }

    private static byte[] bytes(File f) throws IOException {
        if (f.length() > 80 << 20) throw new IOException(T.s("无法识别的文件格式"));
        try (InputStream in = new FileInputStream(f)) { return Files.readAll(in); }
    }

    private static boolean isPdf(File f) throws IOException {
        byte[] d = new byte[1024];
        try (InputStream in = new FileInputStream(f)) {
            int n = in.read(d);
            // The header may follow a few stray bytes.
            return n > 4 && new String(d, 0, n, "ISO-8859-1").contains("%PDF");
        }
    }

    private static boolean isZip(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return in.read() == 'P' && in.read() == 'K' && in.read() == 3; }
    }

    private static String bare(String name) { return name.replaceAll("\\.[A-Za-z0-9]{2,8}$", ""); }

    /** PDF, picture, .mohen or a ZIP full of them, recognised by content. Always creates new notes. */
    public static List<Note> importFile(Context c, Library lib, Uri u, String folder, Consumer<String> progress) throws IOException {
        File f = fetch(c, u);
        try {
            return importFile(c, lib, f, displayName(c, u), folder, progress, true);
        } finally {
            f.delete();
        }
    }

    private static List<Note> importFile(Context c, Library lib, File f, String name, String folder, Consumer<String> progress, boolean outer) throws IOException {
        if (isPdf(f)) return Collections.singletonList(pdfNote(lib, f, bare(name), folder));
        if (isZip(f)) {
            Set<String> names;
            try (ZipFile z = zip(f)) { names = names(z); }
            if (names.contains("manifest.json") && names.contains("note.json")) {
                Note n;
                try (InputStream in = new FileInputStream(f)) { n = lib.importContainer(in, false); }
                lib.save(n);
                return Collections.singletonList(n);
            }
            if (names.contains("[Content_Types].xml")) throw new IOException(T.s("暂不支持 Word / Excel / PPT，请先转成 PDF"));
            if (names.contains("mimetype")) throw new IOException(T.s("暂不支持 EPUB"));
            if (!outer) throw new IOException(T.s("不支持压缩包里的压缩包"));
            return batch(c, lib, f, folder, progress);
        }
        Note n = lib.create(bare(name), folder, "blank");
        float[] at = {Note.PAGE_W / 2f, Note.PAGE_H / 2f};
        try {
            ImageEl im = image(lib, n, bytes(f), at, Note.PAGE_W * 0.94f, Note.PAGE_H * 0.94f);
            im.id = ImageEl.newId();
            lib.append(n, n.pages.get(0), new Edit(new ArrayList<>(), Collections.singletonList(im)));
        } catch (IOException e) {
            lib.purge(n);
            throw e;
        }
        lib.save(n);
        return Collections.singletonList(n);
    }

    private static Note pdfNote(Library lib, File f, String name, String folder) throws IOException {
        Note n = lib.draft(name, folder);
        try {
            n.pages.addAll(pdfPages(lib, n, f));
        } catch (IOException e) {
            lib.purge(n);
            throw e;
        }
        lib.add(n);
        return n;
    }

    /** ZIP files from Chinese Windows carry GBK names. */
    private static ZipFile zip(File f) throws IOException {
        try {
            ZipFile z = new ZipFile(f, StandardCharsets.UTF_8);
            try {
                for (String s : names(z)) if (s.indexOf(0xFFFD) >= 0) throw new IllegalArgumentException();
                return z;
            } catch (IllegalArgumentException e) {
                z.close();
            }
        } catch (IllegalArgumentException | java.util.zip.ZipException e) {
            // tried again below
        }
        return new ZipFile(f, Charset.forName("GBK"));
    }

    private static Set<String> names(ZipFile z) {
        Set<String> r = new TreeSet<>();
        for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) r.add(e.nextElement().getName());
        return r;
    }

    private static List<Note> batch(Context c, Library lib, File zip, String folder, Consumer<String> progress) throws IOException {
        List<Note> r = new ArrayList<>();
        List<String> bad = new ArrayList<>();
        try (ZipFile z = zip(zip)) {
            for (String path : names(z)) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (name.isEmpty() || name.startsWith(".") || path.startsWith("__MACOSX")) continue;
                progress.accept(name);
                String in = path.substring(0, path.length() - name.length()).replaceAll("/+$", "");
                // Folder names only label notes; they never become file paths.
                String to = in.isEmpty() ? folder : folder.isEmpty() ? in : folder + "/" + in;
                File f = File.createTempFile("import", null, c.getCacheDir());
                try {
                    try (InputStream i = z.getInputStream(z.getEntry(path)); OutputStream o = new FileOutputStream(f)) { Files.pump(i, o); }
                    for (Note n : importFile(c, lib, f, name, to, progress, false)) {
                        if (n.folder.isEmpty() && !to.isEmpty()) {
                            n.folder = Note.cleanFolder(to);
                            lib.save(n);
                        }
                        r.add(n);
                    }
                } catch (IOException e) {
                    bad.add(T.s("{0}：{1}", name, e.getMessage()));
                } finally {
                    f.delete();
                }
            }
        }
        if (r.isEmpty()) throw new IOException(bad.isEmpty() ? T.s("压缩包里没有可导入的文件") : String.join("\n", bad));
        if (!bad.isEmpty()) throw new IOException(T.s("导入了 {0} 个文件，以下没有成功：\n{1}", r.size(), String.join("\n", bad)));
        return r;
    }

    public static List<Note.Page> pdfPages(Context c, Library lib, Note n, Uri u) throws IOException {
        File f = fetch(c, u);
        try {
            if (!isPdf(f)) throw new IOException(T.s("这不是 PDF 文件"));
            return pdfPages(lib, n, f);
        } finally {
            f.delete();
        }
    }

    private static List<Note.Page> pdfPages(Library lib, Note n, File f) throws IOException {
        // Checked before the note keeps a copy.
        List<Note.Page> r = new ArrayList<>();
        try (PdfRenderer pdf = new PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY))) {
            for (int i = 0; i < pdf.getPageCount(); i++) {
                try (PdfRenderer.Page q = pdf.openPage(i)) {
                    Note.Page p = new Note.Page();
                    p.pdfPage = i;
                    p.h = Math.max(200, Math.round(p.w * q.getHeight() / (float) q.getWidth()));
                    r.add(p);
                }
            }
        } catch (SecurityException e) {
            throw new IOException(T.s("PDF 有密码保护，无法导入"), e);
        }
        if (r.isEmpty()) throw new IOException(T.s("PDF 没有页面"));
        String asset = lib.addAsset(n, f, "pdf");
        for (Note.Page p : r) p.asset = asset;
        return r;
    }

    public static ImageEl image(Context c, Library lib, Note n, Uri u, float[] center) throws IOException {
        return image(lib, n, read(c, u), center, Note.PAGE_W * 0.6f, Note.PAGE_H * 0.6f);
    }

    private static ImageEl image(Library lib, Note n, byte[] d, float[] center, float maxW, float maxH) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, 0, d.length, o);
        if (o.outWidth <= 0) throw new IOException(T.s("无法识别的图片或文件格式"));
        boolean png = "image/png".equals(o.outMimeType);
        if (Math.max(o.outWidth, o.outHeight) > MAX_IMAGE || !(png || "image/jpeg".equals(o.outMimeType))) {
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= MAX_IMAGE) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
            float s = Math.min(1, MAX_IMAGE / (float) Math.max(b.getWidth(), b.getHeight()));
            if (s < 1) b = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true);
            png = b.hasAlpha();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 92, out);
            d = out.toByteArray();
            o.outWidth = b.getWidth();
            o.outHeight = b.getHeight();
        }
        String asset = lib.addAsset(n, d, png ? "png" : "jpg");
        float s = Math.min(maxW / o.outWidth, maxH / o.outHeight);
        float[] m = {s, 0, 0, s, center[0] - o.outWidth * s / 2, center[1] - o.outHeight * s / 2};
        return new ImageEl(asset, m, 0, 0, o.outWidth, o.outHeight);
    }
}
