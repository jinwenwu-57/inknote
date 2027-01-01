package com.inkdesk.note.rec;

import com.inkdesk.note.model.Element;
import com.inkdesk.note.model.Note;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One sound recording of a note. The sound and its {@link Data} are files in the note's assets, so every backup has them. */
public final class Recording {
    public String id = UUID.randomUUID().toString();
    public String name = "";
    /** When it began, and how long it is in ms. */
    public long start, ms;
    /** Asset names. data is null while there is neither a transcript nor any marks. */
    public String audio, data;
    /** Its card has been put on a page. Stays true when the user removes the card. */
    public boolean card;

    public Recording copy() {
        Recording r = new Recording();
        r.id = id;
        r.name = name;
        r.start = start;
        r.ms = ms;
        r.audio = audio;
        r.data = data;
        r.card = card;
        return r;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject().put("id", id).put("name", name).put("start", start).put("ms", ms).put("audio", audio).put("card", card);
        return data == null ? o : o.put("data", data);
    }

    public static Recording fromJson(JSONObject o) throws JSONException {
        Recording r = new Recording();
        r.id = UUID.fromString(o.getString("id")).toString();
        r.name = o.optString("name");
        r.start = o.optLong("start");
        r.ms = o.optLong("ms");
        r.card = o.optBoolean("card");
        r.audio = Note.checkedAsset(o.getString("audio"));
        r.data = o.has("data") ? Note.checkedAsset(o.getString("data")) : null;
        return r;
    }

    /** Something said, from t to end (ms from the beginning). */
    public static final class Line {
        public final long t, end;
        public final String text;
        public Line(long t, long end, String text) {
            this.t = t;
            this.end = end;
            this.text = text;
        }
    }

    /** What was on the page at a time: element 0 means the page was opened, anything else was written just then. */
    public static final class Mark {
        public final long t, element;
        public final String page;
        public Mark(long t, String page, long element) {
            this.t = t;
            this.page = page;
            this.element = element;
        }
    }

    /** Things written one after the other in one place, from t to end. */
    public static final class Spot {
        public final long t;
        public long end;
        public final String page;
        public final java.util.Set<Long> elements = new java.util.LinkedHashSet<>();
        private final java.util.Set<Long> origins = new java.util.HashSet<>();
        Spot(long t, String page) {
            this.t = end = t;
            this.page = page;
        }
        private void add(long element) {
            elements.add(element);
            origins.add(Element.origin(element));
        }
        /** Whether this was written here, also if it has been moved, recoloured or partly erased since. */
        public boolean has(long element) { return origins.contains(Element.origin(element)); }
    }

    /** Transcript and time marks. */
    public static final class Data {
        public final List<Line> lines = new ArrayList<>();
        public final List<Mark> marks = new ArrayList<>();
        /** The whole recording has been through speech recognition (lines may still be empty: nobody spoke). */
        public boolean transcribed;

        public byte[] bytes() {
            try {
                JSONArray l = new JSONArray(), m = new JSONArray();
                for (Line x : lines) l.put(new JSONArray().put(x.t).put(x.end).put(x.text));
                // Ids are 63 bits; as a JSON number they would lose digits in other readers.
                for (Mark x : marks) m.put(new JSONArray().put(x.t).put(x.page).put(Long.toString(x.element)));
                return new JSONObject().put("format", 1).put("transcribed", transcribed).put("lines", l).put("marks", m)
                        .toString().getBytes(StandardCharsets.UTF_8);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }

        public static Data parse(String s) throws JSONException {
            JSONObject o = new JSONObject(s);
            Data d = new Data();
            d.transcribed = o.optBoolean("transcribed");
            JSONArray l = o.getJSONArray("lines"), m = o.getJSONArray("marks");
            for (int i = 0; i < l.length(); i++) {
                JSONArray x = l.getJSONArray(i);
                d.lines.add(new Line(x.getLong(0), x.getLong(1), x.getString(2)));
            }
            for (int i = 0; i < m.length(); i++) {
                JSONArray x = m.getJSONArray(i);
                d.marks.add(new Mark(x.getLong(0), x.getString(1), Long.parseLong(x.getString(2))));
            }
            return d;
        }

        /** The page that was open at a time, or null. */
        public String pageAt(long t) {
            String p = null;
            for (Mark m : marks) {
                if (m.t > t && p != null) break;
                p = m.page;
            }
            return p;
        }

        /** What was written, in the order of time. A pause, another page or two minutes begin a new place. */
        public List<Spot> spots() {
            List<Spot> r = new ArrayList<>();
            Spot s = null;
            for (Mark m : marks) {
                if (m.element == 0) continue;
                if (s == null || !s.page.equals(m.page) || m.t - s.end > 20_000 || m.t - s.t > 120_000) r.add(s = new Spot(m.t, m.page));
                s.end = m.t;
                s.add(m.element);
            }
            return r;
        }

        /** Where the writer was at a time: the last place begun by then, else the first one; null when nothing was written. */
        public Spot spotAt(long t) {
            Spot r = null;
            for (Spot s : spots()) if (r == null || s.t <= t) r = s;
            return r;
        }

        /** What was said around the time something was written. */
        public String around(Spot s) {
            StringBuilder b = new StringBuilder();
            for (Line l : lines) if (l.end >= s.t - 8000 && l.t <= s.end + 2000) b.append(b.length() == 0 ? "" : join(b, l.text)).append(l.text);
            return b.toString();
        }

        /** The time any of these elements was written, or -1. */
        public long timeOf(java.util.Set<Long> elements) {
            java.util.Set<Long> o = new java.util.HashSet<>();
            for (long e : elements) o.add(Element.origin(e));
            for (Mark m : marks) if (m.element != 0 && o.contains(Element.origin(m.element))) return m.t;
            return -1;
        }

        public String text(boolean times) {
            StringBuilder s = new StringBuilder();
            long last = -1;
            for (Line l : lines) {
                // A new paragraph after a longer pause.
                if (last >= 0) s.append(times || l.t - last > 2000 ? "\n" : join(s, l.text));
                if (times) s.append('[').append(clock(l.t)).append("] ");
                s.append(l.text);
                last = l.end;
            }
            return s.toString();
        }

        private static String join(CharSequence before, String next) {
            char a = before.length() == 0 ? ' ' : before.charAt(before.length() - 1);
            return a < 0x2E80 && !next.isEmpty() && next.charAt(0) < 0x2E80 ? " " : "";
        }
    }

    public static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** The recogniser puts a space after Chinese punctuation and next to foreign words; Chinese text has none after punctuation. */
    public static String tidy(String s) {
        return s.replaceAll("([，。！？；：、])\\s+", "$1").replaceAll("\\s+([，。！？；：、])", "$1")
                .replaceAll("([\\u4e00-\\u9fff])\\.(?=\\s|$)", "$1。").replaceAll("\\s{2,}", " ").trim();
    }
}
