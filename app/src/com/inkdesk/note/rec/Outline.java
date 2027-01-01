package com.inkdesk.note.rec;

import com.inkdesk.note.T;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a transcript into an outline on the device: topics, the sentences that matter most in each, things to do and
 * questions. It only selects what was said and never invents text; every entry keeps the time it was said.
 */
public final class Outline {
    public static final class Point {
        public final long t;
        public final String text;
        Point(long t, String text) {
            this.t = t;
            this.text = text;
        }
    }

    public static final class Section {
        public long t, end;
        public String title;
        public final List<Point> points = new ArrayList<>();
    }

    public final List<Section> sections = new ArrayList<>();
    public final List<Point> todo = new ArrayList<>(), questions = new ArrayList<>();
    public final List<String> keywords = new ArrayList<>();

    /** Splits text into words. The app sets the system's word breaker, which knows Chinese; without it pairs of characters are used. */
    public static volatile Function<String, List<String>> words = Outline::plainWords;

    private static final class Sentence {
        long t, end;
        String text;
        List<String> terms;
        double score;
    }

    private static final String LEAD = "^(?:(?:大家好|同学们好|各位好|hello everyone|hi everyone)[，,。!！ ]*)?(?:那么|那|好的?|嗯|呃|啊|对|所以|然后|OK|okay|so|well|now|alright|all right|and|um|uh)?[，,、 ]*";
    /** Words that open a new topic. */
    private static final Pattern CUE = Pattern.compile(LEAD + "(?:首先|其次|再次|最后|另外|接下来|接着|下面|下一个|第[一二三四五六七八九十0-9]+(?:[，,、 点章节讲]|个|部分)|"
            + "(?:我们)?(?:再)?总结一下|总的来说|言归正传|今天(?:我们|的)|(?:我们)?(?:来看|来讲|来谈|转到|回到)|"
            + "first(?:ly)?\\b|second(?:ly)?\\b|third(?:ly)?\\b|finally\\b|next\\b|lastly\\b|moving on|in conclusion|to (?:sum up|summarize|conclude)|"
            + "let(?:'s| us| me) (?:now )?(?:turn|move|look|talk|start|begin|switch|go)|today (?:we|i)|the (?:next|last|first|second|third) (?:topic|part|point|section|question))",
            Pattern.CASE_INSENSITIVE);
    /** What stands before the actual topic in such a sentence. */
    private static final Pattern PREFIX = Pattern.compile("^(?:"
            + "大家好|同学们好|各位好|首先|其次|再次|最后|另外|接下来|接着|下面|然后|那么|那|好的?|嗯|呃|所以|第[一二三四五六七八九十0-9]+(?:个部分|个问题|部分|[点讲个](?!章))?(?![章节])|"
            + "今天|我们|大家|咱们|来|再|要|会|先|就|可以|想|看一下|看一看|看看|看|讲一下|讲讲|讲|讨论一下|讨论|说一下|说说|谈一下|谈谈|谈|介绍一下|介绍|转到|回到|了解一下|一下|一个|的是|的|是|"
            + "[，,、。：: ]|"
            + "(?:so|well|now|ok|okay|and|then|first(?:ly)?|second(?:ly)?|third(?:ly)?|finally|lastly|next|today|we|i|you|will|shall|would|like|want|going|to|are|am|'re|'ll|let's|let|us|me|"
            + "turn|move|look|talk|start|begin|switch|go|on|at|about|with|discuss|introduce|cover)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern KEY = Pattern.compile("重点|关键|核心|注意|记住|总之|因此|由此|所以|结论|本质|定义|是指|指的是|意味着|区别|原因|导致|证明|发现|认为|主张|重要|必须|"
            + "\\b(?:key|important|takeaway|remember|note that|therefore|thus|in short|conclu\\w+|defin\\w+|refers? to|means that|because|argues?|shows?|finds?|evidence|result\\w*|main|crucial|essential)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TODO = Pattern.compile("作业|提交|截止|考试|会考|要考|必考|期末|期中|测验|小测|阅读报告|下周.{0,6}(?:之前|前|要|请)|(?:之前|以前)请?.{0,8}(?:读完|完成|交)|记得(?:带|交|读|看)|预习|复习|"
            + "\\b(?:homework|assignments?|due (?:on|by|date|next)|deadlines?|submit|hand in|midterm|final exam|the exam|on the exam|quiz|for next (?:week|class|time)|by next)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILLER = Pattern.compile("^(?:嗯|呃|啊|对|好|是的|没错|可以|OK|okay|yeah|yes|right|um|uh|thank you|thanks|谢谢|大家好|同学们好|hello|hi)[，,。.！! ]*(?:大家|同学们|everyone|all)?[，,。.！! ]*$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> STOP = new HashSet<>(Arrays.asList((
            "的 了 是 在 我 我们 你 你们 他 他们 她 它 它们 这 那 这个 那个 这些 那些 这样 那样 这里 那里 和 与 或 而 而且 但 但是 不过 就 都 也 还 又 再 很 更 最 不 没 没有 有 要 会 能 能够 可以 可能 应该 需要 "
            + "一 一个 一些 一下 一种 一点 什么 怎么 怎么样 为什么 如何 哪 谁 吗 呢 吧 啊 呃 嗯 哦 那么 然后 所以 因为 因此 如果 虽然 首先 其次 最后 接下来 接着 另外 大家 同学 同学们 今天 现在 时候 时间 东西 问题 "
            + "来 去 到 从 对 把 被 给 让 用 以 为 于 上 下 中 里 前 后 之前 之后 其中 其实 就是 不是 还是 或者 并且 以及 等 等等 个 种 位 次 年 月 日 点 看 说 讲 做 想 知道 觉得 认为 叫 第一 第二 第三 第 章 节 总结 讨论 例子 典型 "
            + "a an the and or but if then so of to in on at by for with from as is are was were be been being am do does did have has had i you he she it we they me him her us them my your his its our their this that these those "
            + "there here what which who whom how why when where not no yes can could will would shall should may might must just very really also too more most much many some any all each every other another than into out up down over "
            + "about because let now okay ok well um uh yeah right like get got go going know think say said see look want one two first second third next last thing things lot kind sort really actually basically moment "
            + "however therefore thus also only own same such both between while during before after again further once don didn doesn isn aren wasn won ll ve re").split(" ")));

    private Outline() {}

    public static Outline of(List<Recording.Line> lines) {
        Outline o = new Outline();
        List<Sentence> all = sentences(lines);
        if (all.isEmpty()) return o;
        Map<String, Integer> df = new HashMap<>();
        for (Sentence s : all) for (String w : new HashSet<>(s.terms)) df.merge(w, 1, Integer::sum);
        List<int[]> parts = split(all);
        // How strongly a word belongs to one part rather than to the whole talk.
        List<Map<String, Integer>> tf = new ArrayList<>();
        Map<String, Integer> inParts = new HashMap<>(), total = new HashMap<>();
        for (int[] p : parts) {
            Map<String, Integer> m = new HashMap<>();
            for (int i = p[0]; i < p[1]; i++) for (String w : all.get(i).terms) m.merge(w, 1, Integer::sum);
            for (Map.Entry<String, Integer> e : m.entrySet()) {
                inParts.merge(e.getKey(), 1, Integer::sum);
                total.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            tf.add(m);
        }
        for (Sentence s : all) s.score = weight(s, total, all.size());
        Set<Sentence> used = new HashSet<>();
        for (int k = 0; k < parts.size(); k++) {
            int[] p = parts.get(k);
            Section x = new Section();
            x.t = all.get(p[0]).t;
            x.end = all.get(p[1] - 1).end;
            Sentence head = null;
            String title = null;
            if (CUE.matcher(all.get(p[0]).text).find()) {
                title = topic(all.get(p[0]).text);
                if (title != null) head = all.get(p[0]);
            }
            if (title == null) title = String.join(T.s("、"), top(tf.get(k), inParts, parts.size(), 3));
            if (title.isEmpty()) title = cut(all.get(p[0]).text, 24);
            x.title = title;
            List<Sentence> mine = new ArrayList<>();
            for (int i = p[0]; i < p[1]; i++) {
                Sentence s = all.get(i);
                if (FILLER.matcher(s.text).matches() || size(s.text) < 5) continue;
                if (s == head && size(s.text) <= size(title) + 10) continue;
                mine.add(s);
            }
            // About a third of what was said, and never a wall of text.
            int n = Math.max(1, Math.min(6, (int) Math.ceil(mine.size() * 0.4)));
            List<Sentence> best = new ArrayList<>(mine);
            best.sort((a, b) -> Double.compare(b.score, a.score));
            List<Sentence> chosen = new ArrayList<>();
            for (Sentence s : best) {
                if (chosen.size() >= n) break;
                boolean twin = false;
                for (Sentence c : chosen) twin |= overlap(c.terms, s.terms) > 0.6;
                if (!twin) chosen.add(s);
            }
            chosen.sort((a, b) -> Long.compare(a.t, b.t));
            for (Sentence s : chosen) {
                x.points.add(new Point(s.t, cut(clean(s.text), 90)));
                used.add(s);
            }
            o.sections.add(x);
        }
        for (Sentence s : all) {
            if (TODO.matcher(s.text).find()) o.todo.add(new Point(s.t, cut(clean(s.text), 120)));
            else if (s.text.matches(".*[？?]$") && s.terms.size() >= 3) o.questions.add(new Point(s.t, cut(clean(s.text), 120)));
        }
        o.keywords.addAll(top(total, Collections.emptyMap(), 1, 8));
        return o;
    }

    /** Plain text with the times, for the page, the clipboard or Claude. */
    public String text(boolean times) {
        StringBuilder s = new StringBuilder();
        if (!keywords.isEmpty()) s.append(T.s("关键词：{0}", String.join(T.s("、"), keywords))).append("\n\n");
        int k = 1;
        for (Section x : sections) {
            s.append(k++).append(". ").append(x.title);
            if (times) s.append("  ").append(Recording.clock(x.t));
            s.append('\n');
            for (Point p : x.points) s.append("   • ").append(p.text).append('\n');
            s.append('\n');
        }
        list(s, T.s("要做的事和考试提示"), todo, times);
        list(s, T.s("提到的问题"), questions, times);
        return s.toString().trim();
    }

    private static void list(StringBuilder s, String title, List<Point> ps, boolean times) {
        if (ps.isEmpty()) return;
        s.append(title).append('\n');
        for (Point p : ps) {
            s.append("   • ").append(p.text);
            if (times) s.append("  ").append(Recording.clock(p.t));
            s.append('\n');
        }
        s.append('\n');
    }

    // ---- steps ----

    private static List<Sentence> sentences(List<Recording.Line> lines) {
        List<Sentence> r = new ArrayList<>();
        for (Recording.Line l : lines) {
            Matcher m = Pattern.compile("[^。！？!?；;]+?(?:[。！？!?；;]+|\\.(?=\\s+[A-Z\\u4e00-\\u9fff])|$)").matcher(l.text);
            int len = Math.max(1, l.text.length());
            while (m.find()) {
                String t = m.group().trim();
                if (t.isEmpty()) continue;
                Sentence s = new Sentence();
                s.text = t;
                s.t = l.t + (l.end - l.t) * m.start() / len;
                s.end = l.t + (l.end - l.t) * m.end() / len;
                s.terms = terms(t);
                r.add(s);
            }
        }
        return r;
    }

    static List<String> terms(String t) {
        List<String> r = new ArrayList<>();
        for (String w : words.apply(t)) {
            String x = w.toLowerCase(Locale.ROOT).trim();
            if (x.isEmpty() || STOP.contains(x) || x.matches("[0-9.,%]+")) continue;
            if (x.charAt(0) < 0x2E80) {
                if (x.length() < 3) continue;
                // Enough to join plural and singular.
                if (x.length() > 4 && x.endsWith("ies")) x = x.substring(0, x.length() - 3) + "y";
                else if (x.length() > 3 && x.endsWith("s") && !x.endsWith("ss") && !x.endsWith("us") && !x.endsWith("is")) x = x.substring(0, x.length() - 1);
            } else if (x.length() < 2) continue;
            r.add(x);
        }
        return r;
    }

    static List<String> plainWords(String t) {
        List<String> r = new ArrayList<>();
        Matcher m = Pattern.compile("[A-Za-z][A-Za-z'-]*|[\\u4e00-\\u9fff]+").matcher(t);
        while (m.find()) {
            String x = m.group();
            if (x.charAt(0) < 0x2E80) r.add(x);
            else for (int i = 0; i + 2 <= x.length(); i++) r.add(x.substring(i, i + 2));
        }
        return r;
    }

    /** Topic borders: opening words, long pauses, and places where the vocabulary changes. */
    private static List<int[]> split(List<Sentence> s) {
        int n = s.size();
        long len = s.get(n - 1).end - s.get(0).t;
        // About one topic per four minutes in a lecture; short recordings may have short topics.
        long shortest = Math.max(12_000, Math.min(75_000, len / 14));
        double[] score = new double[n];
        for (int i = 1; i < n; i++) {
            long gap = s.get(i).t - s.get(i - 1).end;
            if (CUE.matcher(s.get(i).text).find()) score[i] += 1.0;
            if (gap > 2500) score[i] += Math.min(1.0, gap / 5000.0);
            int w = Math.min(Math.max(6, Math.min(20, n / 40)), Math.min(i, n - i));
            if (w >= 3) score[i] += 0.8 * (1 - similar(s.subList(i - w, i), s.subList(i, i + w)));
        }
        List<Integer> order = new ArrayList<>(), cuts = new ArrayList<>();
        for (int i = 1; i < n; i++) order.add(i);
        order.sort((a, b) -> Double.compare(score[b], score[a]));
        int most = (int) Math.max(5, Math.min(14, len / 150_000 + 5));
        // A long talk is divided even when nothing announces a new topic, at the places that fit best.
        int least = (int) Math.min(10, len / 480_000);
        for (int i : order) {
            if (cuts.size() + 1 >= most || score[i] < 0.95 && cuts.size() + 1 >= least) break;
            boolean ok = s.get(i).t - s.get(0).t >= shortest && s.get(n - 1).end - s.get(i).t >= shortest / 2;
            long apart = score[i] < 0.95 ? 240_000 : shortest;
            for (int c : cuts) ok &= Math.abs(s.get(c).t - s.get(i).t) >= apart;
            if (ok) cuts.add(i);
        }
        Collections.sort(cuts);
        List<int[]> r = new ArrayList<>();
        int from = 0;
        for (int c : cuts) {
            r.add(new int[]{from, c});
            from = c;
        }
        r.add(new int[]{from, n});
        return r;
    }

    private static double similar(List<Sentence> a, List<Sentence> b) {
        Map<String, Integer> x = new HashMap<>(), y = new HashMap<>();
        for (Sentence s : a) for (String w : s.terms) x.merge(w, 1, Integer::sum);
        for (Sentence s : b) for (String w : s.terms) y.merge(w, 1, Integer::sum);
        double dot = 0, p = 0, q = 0;
        for (Map.Entry<String, Integer> e : x.entrySet()) {
            dot += e.getValue() * y.getOrDefault(e.getKey(), 0);
            p += e.getValue() * e.getValue();
        }
        for (int v : y.values()) q += v * v;
        return p == 0 || q == 0 ? 0 : dot / Math.sqrt(p * q);
    }

    private static double weight(Sentence s, Map<String, Integer> total, int n) {
        double sum = 0;
        for (String w : new HashSet<>(s.terms)) sum += Math.log(1 + total.getOrDefault(w, 0));
        double v = sum / Math.sqrt(4 + s.terms.size());
        Matcher m = KEY.matcher(s.text);
        for (int k = 0; k < 2 && m.find(); k++) v += 0.8;
        if (TODO.matcher(s.text).find()) v += 0.6;
        if (s.text.matches(".*[？?]$")) v -= 0.7;
        int len = size(s.text);
        if (len < 9) v *= 0.55;
        if (len > 90) v *= 0.8;
        return v;
    }

    private static double overlap(List<String> a, List<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> x = new HashSet<>(a), y = new HashSet<>(b);
        int n = Math.min(x.size(), y.size());
        x.retainAll(y);
        return (double) x.size() / n;
    }

    private static List<String> top(Map<String, Integer> tf, Map<String, Integer> inParts, int parts, int n) {
        Map<String, Double> v = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : tf.entrySet()) {
            double rare = Math.log(1.0 + (double) parts / inParts.getOrDefault(e.getKey(), 1));
            v.put(e.getKey(), e.getValue() * (parts > 1 ? rare : 1) * (e.getKey().charAt(0) >= 0x2E80 ? Math.sqrt(e.getKey().length() / 2.0) : 1));
        }
        List<String> k = new ArrayList<>(v.keySet());
        k.sort((a, b) -> v.get(b).equals(v.get(a)) ? a.compareTo(b) : Double.compare(v.get(b), v.get(a)));
        List<String> r = new ArrayList<>();
        for (String w : k) {
            if (r.size() >= n) break;
            boolean part = false;
            for (String x : r) part |= x.contains(w) || w.contains(x);
            if (!part) r.add(w);
        }
        return r;
    }

    /** "第二，我们讨论军事竞争。" -> "军事竞争"; null when nothing useful is left. */
    static String topic(String s) {
        String t = s.trim();
        for (int k = 0; k < 14; k++) {
            Matcher m = PREFIX.matcher(t);
            if (!m.find() || m.end() == 0) break;
            t = t.substring(m.end()).trim();
        }
        t = t.replaceAll("[。．.！!？?；;，,：:]+$", "");
        // The first clause names the topic, the rest explains it.
        Matcher c = Pattern.compile("[，,：:。]").matcher(t);
        if (c.find() && size(t.substring(0, c.start())) >= 5) t = t.substring(0, c.start());
        int n = size(t);
        return n < 2 || n > 24 ? null : t.trim();
    }

    /** Rough length: a Chinese character counts as one, an English word as two. */
    static int size(String s) {
        int n = 0;
        boolean word = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                n++;
                word = false;
            } else if (Character.isLetterOrDigit(c)) {
                if (!word) n += 2;
                word = true;
            } else if (c != '\'' && c != '-') word = false;
        }
        return n;
    }

    private static String clean(String s) { return s.replaceFirst("^(?:嗯|呃|啊|那么|那个|然后|就是说|好|对|um|uh|so|well|okay|ok|and)[，,、 ]+", "").trim(); }

    private static String cut(String s, int max) {
        if (size(s) <= max) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && size(b.toString()) < max; i++) b.append(s.charAt(i));
        return b.toString().trim() + "…";
    }
}
