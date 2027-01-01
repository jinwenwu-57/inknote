package com.inkdesk.note.io;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.inkdesk.note.T;
import com.inkdesk.note.model.Files;
import com.inkdesk.note.model.Library;
import com.inkdesk.note.model.Note;
import com.inkdesk.note.search.Index;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only window for our other apps (same signing key, enforced by a signature permission):
 * notes = list of notes, notes?q=... also marks full-text matches; pdf/uuid = the note as PDF;
 * share/name = a file the user is sending somewhere, readable by that one app through a URI grant.
 */
public class NotesProvider extends ContentProvider {
    static final String AUTHORITY = "com.inkdesk.note.files";

    static File shareDir(Context c) { return new File(c.getCacheDir(), "share"); }

    /** Content uri for a file placed in shareDir. */
    public static Uri share(File f) { return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("share").appendPath(f.getName()).build(); }

    @Override public boolean onCreate() { return true; }

    private File shared(Uri u) throws FileNotFoundException {
        List<String> p = u.getPathSegments();
        if (p.size() != 2 || !p.get(0).equals("share")) throw new FileNotFoundException(u.toString());
        File f = new File(shareDir(getContext()), p.get(1));
        if (p.get(1).contains("/") || p.get(1).startsWith(".") || !f.isFile()) throw new FileNotFoundException(u.toString());
        return f;
    }

    @Override
    public Cursor query(Uri u, String[] cols, String sel, String[] args, String sort) {
        if (!"notes".equals(u.getLastPathSegment()) || u.getPathSegments().size() != 1) {
            try {
                File f = shared(u);
                MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
                c.addRow(new Object[]{f.getName(), f.length()});
                return c;
            } catch (FileNotFoundException e) {
                return null;
            }
        }
        Library lib = Library.get(getContext());
        String q = u.getQueryParameter("q");
        Set<String> hits = new HashSet<>();
        if (q != null) for (Index.Hit h : Index.get(getContext()).search(q, null, 2000)) hits.add(h.note.uuid);
        MatrixCursor c = new MatrixCursor(new String[]{"uuid", "title", "folder", "modified", "pages", "hit"});
        for (Note n : lib.all(false)) c.addRow(new Object[]{n.uuid, n.title, n.folder, n.modified, n.pages.size(), hits.contains(n.uuid) ? 1 : 0});
        return c;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        List<String> p = u.getPathSegments();
        if (p.size() != 2 || !p.get(0).equals("pdf")) return ParcelFileDescriptor.open(shared(u), ParcelFileDescriptor.MODE_READ_ONLY);
        Library lib = Library.get(getContext());
        Note n = lib.find(p.get(1));
        if (n == null) throw new FileNotFoundException(T.s("没有这本笔记"));
        File f = null;
        try {
            f = File.createTempFile("out", ".pdf", getContext().getCacheDir());
            try (FileOutputStream o = new FileOutputStream(f)) { Exporter.pdf(getContext(), lib, n, o); }
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException | RuntimeException e) {
            android.util.Log.e("Mohen", "provider", e);
            throw new FileNotFoundException(T.s("生成 PDF 失败：{0}", e.getMessage()));
        } finally {
            // The open descriptor keeps the data alive until the reader is done.
            if (f != null) f.delete();
        }
    }

    /** An empty file with this name for sending; earlier ones are cleared after a day. */
    public static File newShare(Context c, String name, String ext) throws IOException {
        File d = shareDir(c);
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException(T.s("无法创建临时目录"));
        File[] old = d.listFiles();
        if (old != null) for (File f : old) if (System.currentTimeMillis() - f.lastModified() > 86_400_000L) f.delete();
        return new File(d, Files.safeName(name) + ext);
    }

    @Override public String getType(Uri u) {
        String s = String.valueOf(u.getLastPathSegment());
        return u.getPath() != null && u.getPath().startsWith("/pdf/") || s.endsWith(".pdf") ? "application/pdf" : s.endsWith(".png") ? "image/png" : "application/octet-stream";
    }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
