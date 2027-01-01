package com.inkdesk.note.model;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Appends edits to page files and keeps every edit that could not be written (disk full, I/O error) until it can be,
 * in the original order. Used on the io thread only.
 */
public final class PageWriter {
    private final Map<File, List<Edit>> waiting = new LinkedHashMap<>();

    public void append(File f, Edit e) throws IOException {
        waiting.computeIfAbsent(f, k -> new ArrayList<>()).add(e);
        retry(f);
    }

    private void retry(File f) throws IOException {
        List<Edit> l = waiting.get(f);
        while (l != null && !l.isEmpty()) {
            PageLog.append(f, l.get(0));
            l.remove(0);
        }
        waiting.remove(f);
    }

    public void retryAll() throws IOException {
        for (File f : new ArrayList<>(waiting.keySet())) retry(f);
    }

    /** elements must include the edits still waiting for this file. */
    public void compact(File f, List<Element> elements) throws IOException {
        PageLog.compact(f, elements);
        waiting.remove(f);
    }

    public List<Edit> waiting(File f) {
        List<Edit> l = waiting.get(f);
        return l == null ? new ArrayList<>() : new ArrayList<>(l);
    }

    public void forget(File f) { waiting.remove(f); }

    public boolean isEmpty() { return waiting.isEmpty(); }
}
