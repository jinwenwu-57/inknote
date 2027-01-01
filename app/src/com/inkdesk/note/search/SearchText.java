package com.inkdesk.note.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Brings page text and queries into one form, so that line breaks, spacing, full-width letters, case and
 * traditional characters never hide a match. at[i] is the source position of the i-th normalised character.
 */
public final class SearchText {
    /** Traditional to simplified, one character at a time. Set by the app; tests may leave it out. */
    public static volatile UnaryOperator<String> simplify = s -> s;
    private static final Map<Character, Character> SIMPLE = new HashMap<>();

    public final String text;
    public final int[] at;

    private SearchText(String text, int[] at) {
        this.text = text;
        this.at = at;
    }

    public static boolean cjk(char c) {
        return c >= 0x2E80 && c <= 0x9FFF || c >= 0xF900 && c <= 0xFAFF || c >= 0xAC00 && c <= 0xD7AF || c >= 0xFF00 && c <= 0xFF0F
                || Character.isSurrogate(c);
    }

    private static boolean blank(char c) { return c <= ' ' && c != 2 || c == 0xA0 || c == 0x200B || Character.isWhitespace(c); }
    /** PDFium reports a hyphen at a line end as U+0002 or U+FFFE. */
    private static boolean hyphen(char c) { return c == '-' || c == 0xAD || c == 0x2010 || c == 2 || c == 0xFFFE; }

    private static char simple(char c) {
        if (c < 0x4E00 || c > 0x9FFF) return c;
        synchronized (SIMPLE) {
            Character r = SIMPLE.get(c);
            if (r == null) {
                String s = simplify.apply(String.valueOf(c));
                SIMPLE.put(c, r = s.length() == 1 ? s.charAt(0) : c);
            }
            return r;
        }
    }

    public static SearchText of(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int[] at = new int[s.length() * 2 + 8];
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (blank(c)) {
                int j = i;
                while (j < s.length() && blank(s.charAt(j))) j++;
                boolean drop = out.length() == 0 || j == s.length() || cjk(out.charAt(out.length() - 1)) || cjk(s.charAt(j));
                if (!drop) {
                    at = put(out, at, ' ', i);
                }
                i = j - 1;
                continue;
            }
            if (hyphen(c)) {
                // e-ink = eink, and words broken over two lines become whole again.
                int j = i + 1;
                boolean line = c == 2 || c == 0xFFFE;
                while (j < s.length() && blank(s.charAt(j))) line |= s.charAt(j++) == '\n' || s.charAt(j - 1) == '\r';
                boolean joins = out.length() > 0 && Character.isLetter(out.charAt(out.length() - 1))
                        && j < s.length() && Character.isLetter(s.charAt(j)) && (j == i + 1 || line);
                if (joins) {
                    i = j - 1;
                    continue;
                }
                if (c == 2 || c == 0xFFFE) c = '-';
            }
            if (c < 128) {
                at = put(out, at, Character.toLowerCase(c), i);
            } else if (Character.isSurrogate(c)) {
                at = put(out, at, c, i);
            } else {
                String n = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFKC);
                for (int k = 0; k < n.length(); k++) at = put(out, at, simple(Character.toLowerCase(n.charAt(k))), i);
            }
        }
        return new SearchText(out.toString(), at);
    }

    private static int[] put(StringBuilder out, int[] at, char c, int from) {
        if (out.length() >= at.length - 1) at = java.util.Arrays.copyOf(at, at.length * 2);
        at[out.length()] = from;
        out.append(c);
        return at;
    }

    /** Words of a query; every one of them has to be found. */
    public static List<String> words(String query) {
        List<String> r = new ArrayList<>();
        // "several words" in quotes stay together.
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[\"\u201C\u201D]([^\"\u201C\u201D]+)[\"\u201C\u201D]|[^\\s\u3000\"\u201C\u201D]+").matcher(query);
        while (m.find()) {
            String n = of(m.group(1) != null ? m.group(1) : m.group()).text;
            if (!n.isEmpty() && !r.contains(n)) r.add(n);
        }
        return r;
    }

    /** Source ranges {from, to} of all matches of the words. */
    public static List<int[]> matches(String source, List<String> words) {
        SearchText n = of(source);
        List<int[]> r = new ArrayList<>();
        for (String w : words) {
            for (int i = n.text.indexOf(w); i >= 0; i = n.text.indexOf(w, i + w.length())) r.add(new int[]{n.at[i], n.at[i + w.length() - 1] + 1});
        }
        r.sort((a, b) -> Integer.compare(a[0], b[0]));
        return r;
    }

    /** True when the text is mainly Chinese. */
    public static boolean chinese(String s) {
        int han = 0, latin = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) han++;
            else if (Character.isLetter(c)) latin++;
        }
        // One Chinese character carries about as much as a five-letter word.
        return han * 5 > latin;
    }

    /** Text taken from a PDF or handwriting as readable paragraphs: line breaks inside a sentence are removed. */
    public static String flow(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean soft = c == 2 || c == 0xFFFE;
            if (!soft && !blank(c) && !(c == '-' && i + 1 < s.length() && (s.charAt(i + 1) == '\r' || s.charAt(i + 1) == '\n'))) {
                out.append(c);
                continue;
            }
            int j = blank(c) ? i : i + 1;
            while (j < s.length() && blank(s.charAt(j))) j++;
            if (blank(c) && out.length() > 0 && j < s.length() && !cjk(out.charAt(out.length() - 1)) && !cjk(s.charAt(j))) out.append(' ');
            i = j - 1;
        }
        return out.toString();
    }
}
