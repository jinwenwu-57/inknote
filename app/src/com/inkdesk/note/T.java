package com.inkdesk.note;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Texts of the interface. They are written in Chinese where they are used; every other language is a table in
 * assets/lang (one line per text: Chinese, a tab, the translation). A text without a translation stays Chinese.
 * {0}, {1}... are filled in; {0:note|notes} picks the first form when value 0 is 1, otherwise the second.
 */
public final class T {
    private static volatile Map<String, String> table = Collections.emptyMap();
    private static volatile String lang = "zh";

    private T() {}

    /** in may be null: Chinese. */
    public static void load(String language, Reader in) throws IOException {
        table = in == null ? Collections.emptyMap() : read(in);
        lang = in == null ? "zh" : language;
    }

    static Map<String, String> read(Reader in) throws IOException {
        Map<String, String> m = new HashMap<>();
        BufferedReader r = new BufferedReader(in);
        for (String l; (l = r.readLine()) != null; ) {
            int i = l.indexOf('\t');
            if (i > 0) m.put(l.substring(0, i).replace("\\n", "\n"), l.substring(i + 1).replace("\\n", "\n"));
        }
        return m;
    }

    public static String lang() { return lang; }

    /** For dates and numbers in texts. */
    public static Locale locale() { return lang.equals("zh") ? Locale.CHINA : Locale.ENGLISH; }

    public static String s(String text, Object... values) {
        String s = table.getOrDefault(text, text);
        return values.length == 0 ? s : fill(s, values);
    }

    public static String[] all(String[] texts) {
        String[] r = new String[texts.length];
        for (int i = 0; i < r.length; i++) r[i] = s(texts[i]);
        return r;
    }

    private static String fill(String s, Object[] values) {
        StringBuilder b = new StringBuilder();
        int from = 0;
        for (int i; (i = s.indexOf('{', from)) >= 0; ) {
            int end = s.indexOf('}', i), n = i + 1 < s.length() ? s.charAt(i + 1) - '0' : -1;
            if (end < 0) break;
            b.append(s, from, i);
            if (n < 0 || n >= values.length) b.append(s, i, end + 1);
            else if (s.charAt(i + 2) == ':') {
                int or = s.indexOf('|', i);
                b.append(String.valueOf(values[n]).equals("1") ? s.substring(i + 3, or) : s.substring(or + 1, end));
            } else b.append(values[n]);
            from = end + 1;
        }
        return b.append(s, from, s.length()).toString();
    }
}
