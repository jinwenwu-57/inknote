import com.inkdesk.note.T;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Every text of the interface has a translation, with the same values in it. */
public class LangTest {
    static int n;
    static void check(boolean ok, String what) { n++; if (!ok) throw new AssertionError(what); }

    static Set<String> values(String s) {
        Set<String> r = new TreeSet<>();
        for (Matcher m = Pattern.compile("\\{(\\d)").matcher(s); m.find(); ) r.add(m.group(1));
        return r;
    }

    public static void main(String[] a) throws Exception {
        check(T.s("共 {0} 页", 3).equals("共 3 页"), "Chinese without a table");
        T.load("en", new StringReader("共 {0} 页\t{0} {0:page|pages}\\n{1}\n甲\tA\n"));
        check(T.s("共 {0} 页", 1, "{0}").equals("1 page\n{0}"), "one, and values are not filled in again");
        check(T.s("共 {0} 页", 2, null).equals("2 pages\nnull"), "several");
        check(T.s("乙{0}", 5).equals("乙5") && T.s("甲").equals("A"), "a missing text stays Chinese");
        check(T.s("{x} {9} {", 1).equals("{x} {9} {"), "other braces stay");

        List<Path> src;
        try (java.util.stream.Stream<Path> s = Files.walk(Paths.get("src"))) { src = s.filter(p -> p.toString().endsWith(".java")).collect(Collectors.toList()); }
        Set<String> used = new HashSet<>();
        for (Path p : src) {
            String t = new String(Files.readAllBytes(p), "UTF-8");
            for (Matcher m = Pattern.compile("T\\.s\\(\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(t); m.find(); ) used.add(m.group(1));
            for (Matcher m = Pattern.compile("(?:NAMES|VIEWS|SORTS|CLOUD|KINDS) = \\{(.*?)\\};").matcher(t); m.find(); )
                for (Matcher x = Pattern.compile("\"([^\"]*[\\u4e00-\\u9fff][^\"]*)\"").matcher(m.group(1)); x.find(); ) used.add(x.group(1));
        }
        check(used.size() > 500, "texts found: " + used.size());
        try (java.util.stream.Stream<Path> s = Files.list(Paths.get("assets/lang"))) {
            for (Path p : s.collect(Collectors.toList())) {
                Map<String, String> table = new HashMap<>();
                for (String l : Files.readAllLines(p)) {
                    int i = l.indexOf('\t');
                    check(i > 0 && i < l.length() - 1, p + ": " + l);
                    check(table.put(l.substring(0, i), l.substring(i + 1)) == null, p + " twice: " + l);
                }
                for (String k : used) {
                    check(table.containsKey(k), p + " lacks: " + k);
                    check(values(k).equals(values(table.get(k))), p + " other values: " + k);
                }
                for (String k : table.keySet()) check(used.contains(k), p + " not used: " + k);
            }
        }
        System.out.println("LangTest: " + n + " checks passed");
    }
}
