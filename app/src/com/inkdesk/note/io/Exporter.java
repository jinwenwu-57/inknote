package com.inkdesk.note.io;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.Environment;
import android.os.ParcelFileDescriptor;

import com.inkdesk.note.T;
import com.inkdesk.note.ink.InkPaint;
import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.model.PageLog;
import com.tom_roush.harmony.awt.geom.AffineTransform;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.multipdf.LayerUtility;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject;
import com.tom_roush.pdfbox.util.Matrix;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** PDF, PNG and .mohen export. Ink in PDFs stays vector, so files are small, sharp and quick to write. */
public final class Exporter {
    private static final float PDF_WIDTH = 595;

    private Exporter() {}

    /** Documents/Mohen, or the folder from before the app was renamed, where there is one. */
    public static File root() {
        File docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), now = new File(docs, "Mohen"), before = new File(docs, "InkNote");
        return before.isDirectory() && !now.isDirectory() ? before : now;
    }

    /** A folder in Documents/Mohen, named in the language of the interface. One that exists keeps its name. */
    public static File folder(String chinese, String english) { return folder(root(), chinese, english); }

    public static File folder(File in, String chinese, String english) {
        File a = new File(in, chinese), b = new File(in, english);
        return a.isDirectory() || !b.isDirectory() && T.lang().equals("zh") ? a : b;
    }

    /** A file in the folder for exports that does not exist yet. */
    public static File target(String name, String ext) throws IOException {
        File dir = folder("导出", "Exports");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(T.s("无法创建导出目录 {0}", dir));
        for (int i = 1; ; i++) {
            File f = new File(dir, Files.safeName(name) + (i == 1 ? "" : " (" + i + ")") + ext);
            if (!f.exists()) return f;
        }
    }

    /**
     * PDF of a note. Imported PDF pages keep their own content (text stays selectable and sharp); what was written on
     * them is laid over it as vector graphics. An imported PDF nobody wrote on comes out byte for byte.
     */
    public static void pdf(Context c, Library lib, Note note, OutputStream out) throws IOException {
        File same = untouched(lib, note);
        if (same != null) {
            try (InputStream in = new FileInputStream(same)) { Files.pump(in, out); }
            return;
        }
        boolean any = false;
        for (Note.Page p : note.pages) any |= p.isPdf();
        if (!any) {
            ours(lib, note, out);
            return;
        }
        PDFBoxResourceLoader.init(c.getApplicationContext());
        File ink = File.createTempFile("ink", ".pdf", c.getCacheDir());
        MemoryUsageSetting disk = MemoryUsageSetting.setupTempFileOnly().setTempDir(c.getCacheDir());
        Map<String, PDDocument> sources = new HashMap<>();
        try {
            try (OutputStream o = new FileOutputStream(ink)) { ours(lib, note, o); }
            try (PDDocument over = PDDocument.load(ink, disk); PDDocument doc = new PDDocument(disk)) {
                LayerUtility layers = new LayerUtility(doc);
                for (int i = 0; i < note.pages.size(); i++) {
                    Note.Page p = note.pages.get(i);
                    if (!p.isPdf()) {
                        doc.importPage(over.getPage(i));
                        continue;
                    }
                    PDDocument src = sources.get(p.asset);
                    if (src == null) sources.put(p.asset, src = PDDocument.load(lib.asset(note, p.asset), disk));
                    PDPage from = src.getPage(p.pdfPage), page = doc.importPage(from);
                    // Inherited values are lost when a page changes documents.
                    page.setResources(from.getResources());
                    page.setMediaBox(from.getMediaBox());
                    page.setCropBox(from.getCropBox());
                    page.setRotation(from.getRotation());
                    if (elements(lib, note, p).isEmpty()) continue;
                    PDFormXObject form = layers.importPageAsForm(over, i);
                    PDRectangle b = page.getCropBox();
                    int turn = ((page.getRotation() % 360) + 360) % 360;
                    float w = turn % 180 == 0 ? b.getWidth() : b.getHeight(), h = turn % 180 == 0 ? b.getHeight() : b.getWidth();
                    // Overlay page -> page as displayed -> page as stored.
                    AffineTransform m = new AffineTransform();
                    m.translate(b.getLowerLeftX(), b.getLowerLeftY());
                    if (turn == 90) m.concatenate(new AffineTransform(0, 1, -1, 0, b.getWidth(), 0));
                    else if (turn == 180) m.concatenate(new AffineTransform(-1, 0, 0, -1, b.getWidth(), b.getHeight()));
                    else if (turn == 270) m.concatenate(new AffineTransform(0, -1, 1, 0, 0, b.getHeight()));
                    PDRectangle o = over.getPage(i).getMediaBox();
                    m.scale(w / o.getWidth(), h / o.getHeight());
                    try (PDPageContentStream cs = new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                        cs.transform(new Matrix(m));
                        cs.drawForm(form);
                    }
                }
                doc.save(out);
            }
        } finally {
            for (PDDocument d : sources.values()) d.close();
            ink.delete();
        }
    }

    /** The imported file itself when the note is nothing but that file. */
    private static File untouched(Library lib, Note note) throws IOException {
        String asset = note.pages.get(0).asset;
        for (int i = 0; i < note.pages.size(); i++) {
            Note.Page p = note.pages.get(i);
            if (!p.isPdf() || !p.asset.equals(asset) || p.pdfPage != i || !elements(lib, note, p).isEmpty()) return null;
        }
        File f = lib.asset(note, asset);
        try (PdfRenderer r = new PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY))) {
            return r.getPageCount() == note.pages.size() ? f : null;
        }
    }

    /** Everything that is ours: ink, text, pictures and paper. Imported PDF pages stay empty underneath. */
    private static void ours(Library lib, Note note, OutputStream out) throws IOException {
        PdfDocument doc = new PdfDocument();
        InkPaint.PDF.set(new HashMap<>());
        try {
            int no = 1;
            for (Note.Page p : note.pages) {
                float s = PDF_WIDTH / p.w;
                PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder((int) PDF_WIDTH, Math.max(1, Math.round(p.h * s)), no++).create());
                Canvas c = page.getCanvas();
                c.scale(s, s);
                InkPaint.vectorPaper(c, lib, note, p);
                InkPaint.draw(c, elements(lib, note, p), lib, note, null);
                doc.finishPage(page);
            }
            doc.writeTo(out);
        } finally {
            InkPaint.PDF.remove();
            doc.close();
        }
    }

    public static List<Element> elements(Library lib, Note n, Note.Page p) throws IOException {
        try {
            return lib.io.submit(() -> PageLog.load(lib.pageFile(n, p)).elements).get();
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IOException(e);
        }
    }

    public static File exportPdf(Context c, Library lib, Note n) throws IOException {
        File f = target(n.title, ".pdf");
        try (FileOutputStream out = new FileOutputStream(f)) {
            pdf(c, lib, n, out);
        } catch (IOException | RuntimeException e) {
            f.delete();
            throw e;
        }
        return f;
    }

    /** One ZIP with a folder per notebook folder. Notes that fail are reported in bad, the others are kept. */
    public static File exportZip(Context c, Library lib, List<Note> ns, boolean originals, Consumer<String> progress, List<String> bad) throws IOException {
        File f = target("Mohen " + new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.CHINA).format(new Date()), ".zip");
        String ext = originals ? ".mohen" : ".pdf";
        Set<String> used = new HashSet<>();
        int k = 0;
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(f))) {
            for (Note n : ns) {
                progress.accept(T.s("{0} / {1}　{2}", ++k, ns.size(), n.title));
                File tmp = File.createTempFile("export", ext, c.getCacheDir());
                try {
                    try (OutputStream o = new FileOutputStream(tmp)) {
                        if (originals) lib.export(n, o);
                        else pdf(c, lib, n, o);
                    }
                    StringBuilder path = new StringBuilder();
                    for (String s : n.folder.split("/")) if (!s.trim().isEmpty()) path.append(Files.safeName(s)).append('/');
                    path.append(Files.safeName(n.title));
                    String name = path + ext;
                    for (int i = 2; !used.add(name.toLowerCase()); i++) name = path + " (" + i + ")" + ext;
                    zip.putNextEntry(new ZipEntry(name));
                    try (InputStream in = new FileInputStream(tmp)) { Files.pump(in, zip); }
                    zip.closeEntry();
                } catch (IOException | RuntimeException e) {
                    android.util.Log.e("Mohen", "export", e);
                    bad.add(T.s("{0}：{1}", n.title, e.getMessage()));
                } finally {
                    tmp.delete();
                }
            }
        }
        return f;
    }

    public static File exportContainer(Library lib, Note n) throws IOException {
        File f = target(n.title, ".mohen");
        lib.export(n, f);
        return f;
    }

    public static File exportPng(Library lib, Note n, Note.Page p, List<Element> els) throws IOException {
        File f = target(T.s("{0} 第{1}页", n.title, (n.pages.indexOf(p) + 1)), ".png");
        Bitmap b = InkPaint.thumbnail(lib, n, p, els, p.w);
        try (FileOutputStream out = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, out); }
        return f;
    }
}
