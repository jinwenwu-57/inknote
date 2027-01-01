package com.inkdesk.note.model;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The page being edited: live elements plus undo history. Callers hold the ink view's lock. */
public final class PageSession {
    private static final int MAX_UNDO = 200;

    public final Library lib;
    public final Note note;
    public final Note.Page page;
    public final List<Element> els;
    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private int records;
    private long nextZ;
    public boolean changed;

    public PageSession(Library lib, Note note, Note.Page page) throws IOException {
        this.lib = lib;
        this.note = note;
        this.page = page;
        lib.flush();
        PageLog.Loaded l = PageLog.load(lib.pageFile(note, page));
        els = l.elements;
        records = l.records;
        if (l.rescued > 0) com.inkdesk.note.Trail.add("strokes with a repeated id kept: " + l.rescued);
        for (Edit e : lib.unsaved(note, page)) apply(e);
        for (Element e : els) nextZ = Math.max(nextZ, e.z + 1);
    }

    /** Gives a new element its identity and puts it on top of the layer. */
    public <T extends Element> T place(T e, int layer) {
        e.id = Element.newId();
        e.layer = layer;
        e.z = nextZ++;
        return e;
    }

    public void apply(Edit e) {
        Set<Long> gone = new HashSet<>();
        for (Element x : e.removed) gone.add(x.id);
        if (!gone.isEmpty()) els.removeIf(x -> gone.contains(x.id));
        for (Element x : e.added) insert(x);
    }

    public void insert(Element x) {
        int i = els.size();
        while (i > 0 && PageLog.ORDER.compare(els.get(i - 1), x) > 0) i--;
        els.add(i, x);
    }

    /** Records an edit. applied = the live list already reflects it (erasing updates it as it goes). */
    public void commit(Edit e, boolean applied) {
        if (e.isEmpty()) return;
        if (!applied) apply(e);
        undo.push(e);
        if (undo.size() > MAX_UNDO) undo.removeLast();
        redo.clear();
        persist(e);
        // What is written during a recording remembers when.
        if (e.removed.isEmpty()) for (Element x : e.added) com.inkdesk.note.rec.Recorder.mark(note.uuid, page.id, x.id);
    }

    private void persist(Edit e) {
        records++;
        changed = true;
        lib.append(note, page, e);
    }

    public boolean canUndo() { return !undo.isEmpty(); }
    public boolean canRedo() { return !redo.isEmpty(); }

    /** Returns the edit that was applied, for repainting. */
    public Edit undo() { return step(undo, redo); }
    public Edit redo() { return step(redo, undo); }

    private Edit step(ArrayDeque<Edit> from, ArrayDeque<Edit> to) {
        if (from.isEmpty()) return null;
        Edit inv = from.pop().inverse();
        to.push(inv);
        apply(inv);
        persist(inv);
        return inv;
    }

    /** Shrinks the page file once most of it is history. */
    public void close() {
        if (records < 40) return;
        List<Element> live = new ArrayList<>(els);
        lib.write(() -> lib.pages.compact(lib.pageFile(note, page), live));
        records = 1;
    }
}
