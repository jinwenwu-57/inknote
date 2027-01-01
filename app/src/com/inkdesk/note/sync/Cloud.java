package com.inkdesk.note.sync;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/**
 * What the sync engine needs from a cloud drive. There is deliberately no delete operation.
 * Paths look like "/folder/name.mohen" and are relative to the app's own folder.
 */
public interface Cloud {
    final class Remote {
        public String id, rev, path;
        public Remote(String id, String rev, String path) {
            this.id = id;
            this.rev = rev;
            this.path = path;
        }
    }

    /** The target path is taken, or the remote revision is not the expected one. Nothing was changed. */
    final class Conflict extends IOException {
        public Conflict(String m) { super(m); }
    }

    /** Login expired or was revoked: the user has to sign in again. */
    final class AuthNeeded extends IOException {
        public AuthNeeded(String m) { super(m); }
    }

    String name();
    /** Never overwrites. resume keeps the state of an interrupted large upload between runs. */
    Remote create(String path, File f, JSONObject resume) throws IOException;
    /** Replaces the content only if the remote file is still at expectedRev. */
    Remote update(String id, String expectedRev, File f, JSONObject resume) throws IOException;
    /** Renames or moves in place; the id does not change. */
    Remote move(String id, String newPath) throws IOException;
    /**
     * Renames or moves a whole folder with everything in it. False, and nothing done, when there is no such folder or the
     * target exists already.
     */
    boolean moveFolder(String from, String to) throws IOException;
    /** Whether a file that is only moved stays at its revision. */
    boolean moveKeepsRev();
    Remote copy(String id, String newPath) throws IOException;
    /** null when the file no longer exists. */
    Remote stat(String id) throws IOException;
    Remote statPath(String path) throws IOException;
    void download(String id, File to) throws IOException;
}
