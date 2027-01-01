package com.inkdesk.note.model;

import java.util.List;

/** One user action: some elements disappear, some appear. The inverse is the same thing swapped. */
public final class Edit {
    public final List<Element> removed, added;

    public Edit(List<Element> removed, List<Element> added) {
        this.removed = removed;
        this.added = added;
    }

    public Edit inverse() { return new Edit(added, removed); }

    public boolean isEmpty() { return removed.isEmpty() && added.isEmpty(); }
}
