package com.inkdesk.note.rec;

import com.inkdesk.note.model.*;
import com.inkdesk.note.model.Note;
import org.json.JSONObject;
import java.util.*;

/** Recordings, transcripts, outline, resampling. Desktop only. */
public class RecTest {
    static int ok;
    /** Several recordings in one note: each knows its own strokes, also after these were changed. */
    static void several() throws Exception {
        float[] move = {1, 0, 0, 1, 0, 300};
        Recording.Data[] d = {new Recording.Data(), new Recording.Data(), new Recording.Data()};
        Stroke[][] s = new Stroke[3][4];
        for (int r = 0; r < 3; r++) for (int i = 0; i < 4; i++) {
            s[r][i] = new Stroke(Stroke.BALL, 1, new float[]{0, 100 * i, 4, 500, 100 * i, 4, 1000, 100 * i, 4});
            s[r][i].id = Element.newId();
            d[r].marks.add(new Recording.Mark(1000 + 30_000 * i, "p1", s[r][i].id));
        }
        for (int r = 0; r < 3; r++) d[r] = Recording.Data.parse(new String(d[r].bytes(), "UTF-8"));
        for (int r = 0; r < 3; r++) for (int i = 0; i < 4; i++) {
            List<Element> forms = new ArrayList<>(Arrays.asList(s[r][i], s[r][i].transformed(move), s[r][i].transformed(move).transformed(move)));
            List<Stroke> parts = s[r][i].erase(500, 100 * i - 50, 500, 100 * i + 50, 20);
            check(parts.size() == 2 && parts.get(0).id != parts.get(1).id, "two parts with ids of their own");
            forms.addAll(parts);
            forms.add(parts.get(1).transformed(move));
            for (Element e : forms) for (int q = 0; q < 3; q++) {
                long t = d[q].timeOf(Collections.singleton(e.id));
                check(t == (q == r ? 1000 + 30_000 * i : -1), "recording " + r + " stroke " + i + " asked in " + q + ": " + t);
                for (Recording.Spot x : d[q].spots()) check(x.has(e.id) == (q == r && x.t == 1000 + 30_000 * i), "place of a changed stroke");
            }
        }
        Stroke none = new Stroke(Stroke.BALL, 1, new float[]{0, 0, 4, 9, 9, 4});
        for (int k = 0; k < 2000; k++) { none.id = Element.newId(); for (Recording.Data x : d) if (x.timeOf(Collections.singleton(none.id)) != -1) check(false, "written without a recording"); }
        ok++;
    }

    static void check(boolean b, String what) { if (!b) throw new AssertionError(what); ok++; }

    public static void main(String[] a) throws Exception {
        // Metadata
        Note n = new Note();
        n.pages.add(new Note.Page());
        check(!n.toJson().has("recordings"), "a note without recordings keeps its old form (and hash)");
        String sha = String.join("", Collections.nCopies(64, "a"));
        Recording r = new Recording();
        r.name = "录音 1"; r.start = 5; r.ms = 61_000; r.audio = sha + ".m4a"; r.data = sha + ".json";
        n.recordings.add(r);
        Recording q = Note.fromJson(new JSONObject(n.toJson().toString())).recordings.get(0);
        check(!q.card, "a new recording has no card yet");
        r.card = true;
        check(Recording.fromJson(r.toJson()).card && r.copy().card && r.copy().audio.equals(r.audio), "the card is remembered");
        r.card = false;
        check(q.id.equals(r.id) && q.name.equals(r.name) && q.start == 5 && q.ms == 61_000 && q.audio.equals(r.audio) && q.data.equals(r.data), "round trip");
        for (String bad : new String[]{"../x.m4a", sha + ".m4a/..", sha + ".M4A", sha}) {
            try { Recording.fromJson(r.toJson().put("audio", bad)); check(false, "accepted " + bad); } catch (org.json.JSONException e) { ok++; }
        }
        // Transcript and marks
        Recording.Data d = new Recording.Data();
        d.transcribed = true;
        d.lines.add(new Recording.Line(0, 1000, "你好。"));
        d.lines.add(new Recording.Line(1200, 2000, "Hello there."));
        d.lines.add(new Recording.Line(2100, 3000, "How are you?"));
        d.lines.add(new Recording.Line(9000, 9900, "\"引号\"\n换行"));
        d.marks.add(new Recording.Mark(0, "p1", 0));
        d.marks.add(new Recording.Mark(1500, "p1", Long.MAX_VALUE));
        d.marks.add(new Recording.Mark(8000, "p2", 0));
        Recording.Data e = Recording.Data.parse(new String(d.bytes(), "UTF-8"));
        check(e.transcribed && e.lines.size() == 4 && e.lines.get(3).text.equals("\"引号\"\n换行"), "lines");
        check(e.marks.get(1).element == Long.MAX_VALUE, "63 bit ids survive");
        check(e.pageAt(0).equals("p1") && e.pageAt(7999).equals("p1") && e.pageAt(8000).equals("p2") && e.pageAt(99999).equals("p2"), "page at");
        check(new Recording.Data().pageAt(5) == null, "no marks");
        check(e.timeOf(new HashSet<>(Arrays.asList(4L, Long.MAX_VALUE))) == 1500 && e.timeOf(new HashSet<>(Arrays.asList(0L))) == -1, "time of strokes");
        check(e.text(false).equals("你好。Hello there. How are you?\n\"引号\"\n换行"), e.text(false));
        check(e.text(true).startsWith("[0:00] 你好。\n[0:01] Hello"), e.text(true));
        check(Recording.clock(3_725_000).equals("1:02:05") && Recording.clock(59_999).equals("0:59"), "clock");
        check(Recording.tidy("首先， 我们看 GDP 数据。 然后 yes, ok").equals("首先，我们看 GDP 数据。然后 yes, ok"), Recording.tidy("首先， 我们看 GDP 数据。 然后 yes, ok"));
        check(Recording.tidy("昨天是 monday. 3.5 是星期三.").equals("昨天是 monday. 3.5 是星期三。"), Recording.tidy("昨天是 monday. 3.5 是星期三."));

        several();

        // Places written at
        {
        Recording.Data w = new Recording.Data();
        long[][] ms = {{0, 1, 0}, {5000, 1, 11}, {9000, 1, 12}, {40_000, 1, 13}, {45_000, 2, 0}, {46_000, 2, 14}, {47_000, 1, 15}};
        for (long[] m : ms) w.marks.add(new Recording.Mark(m[0], "p" + m[1], m[2]));
        List<Recording.Spot> sp = w.spots();
        check(sp.size() == 4 && sp.get(0).elements.equals(new HashSet<>(Arrays.asList(11L, 12L))) && sp.get(0).end == 9000, "a pause begins a new place");
        check(sp.get(2).page.equals("p2") && sp.get(3).page.equals("p1"), "another page begins a new place");
        check(w.spotAt(0) != null && w.spotAt(0).t == 5000 && w.spotAt(39_999).t == 5000 && w.spotAt(46_500).page.equals("p2"), "place at a time");
        check(new Recording.Data().spotAt(5) == null && new Recording.Data().spots().isEmpty(), "nothing written");
        for (int i = 0; i < 40; i++) w.marks.add(new Recording.Mark(60_000 + i * 10_000, "p1", 100 + i));
        check(w.spots().size() == 4 + 3, "writing without a pause is cut every two minutes: " + w.spots().size());
        w.lines.add(new Recording.Line(0, 1000, "太早。"));
        w.lines.add(new Recording.Line(7000, 8000, "可信承诺。"));
        w.lines.add(new Recording.Line(30_000, 31_000, "太晚。"));
        check(w.around(sp.get(0)).equals("太早。可信承诺。") && w.around(sp.get(1)).isEmpty(), "said around it: " + w.around(sp.get(0)));
        }

        // Outline
        check(Outline.of(new ArrayList<>()).text(true).isEmpty(), "nothing said");
        check(Outline.of(one("嗯。")).sections.size() == 1, "one word");
        String[] zh = {"大家好，今天我们讲第三章，民主制度的比较优势。", "首先，我们来看一个核心问题，为什么民主国家能够借到更便宜的钱？", "舒尔茨和温加斯特认为，关键在于可信承诺。",
            "如果政府违约，选民可以在选举中惩罚领导人。", "所以，民主国家的借贷成本更低，在长期竞争中更有优势。", "第二，我们讨论军事竞争。", "英国和法国在十八世纪的较量就是一个典型案例。",
            "英国的国债利率一直低于法国，因此英国能够维持更长时间的战争。", "接下来看实证证据。", "作者收集了一百多年的国债收益率数据。", "这里要注意，相关性不等于因果关系，这一点考试会考。",
            "最后，我们总结一下。", "民主优势的来源是制度约束，而不是领导人的个人品质。", "下周之前请大家读完第四章，并且提交一页纸的阅读报告。"};
        List<Recording.Line> l = new ArrayList<>();
        long t = 0;
        for (String s : zh) { l.add(new Recording.Line(t, t + s.length() * 220, s)); t += s.length() * 220 + 900; }
        Outline o = Outline.of(l);
        if (a.length > 0) System.out.println(o.text(true));
        check(o.sections.size() >= 3 && o.sections.size() <= 5, "sections " + o.sections.size());
        check(o.sections.get(0).title.contains("民主制度的比较优势"), o.sections.get(0).title);
        boolean war = false; for (Outline.Section s : o.sections) war |= s.title.equals("军事竞争");
        check(war, "军事竞争 is a topic");
        check(o.todo.size() == 2 && o.todo.get(1).text.contains("第四章"), "todo " + o.todo.size());
        check(o.questions.size() == 1, "questions");
        long last = -1; for (Outline.Section s : o.sections) { check(s.t > last && !s.points.isEmpty(), "order"); last = s.t; }
        for (Outline.Section s : o.sections) for (Outline.Point p : s.points) { boolean said = false; for (String z : zh) said |= z.contains(p.text.replace("…", "")); check(said, "only what was said: " + p.text); }
        // Two hours without any cue words still give a readable outline, quickly.
        Random rnd = new Random(1); String[] w = "税收 国家 战争 债务 市场 制度 选举 帝国 铁路 贸易 credit default tariff empire".split(" ");
        l.clear(); t = 0;
        for (int i = 0; i < 1500; i++) { StringBuilder s = new StringBuilder(); for (int k = 0; k < 9; k++) s.append(w[(i / 150 + rnd.nextInt(5)) % w.length]).append(k % 3 == 2 ? "，" : "的"); s.append("。"); l.add(new Recording.Line(t, t + 4000, s.toString())); t += 4800; }
        long ns = System.nanoTime(); o = Outline.of(l);
        check((System.nanoTime() - ns) / 1e9 < 3, "slow outline"); check(o.sections.size() >= 5 && o.sections.size() <= 14, "long " + o.sections.size());
        check(o.text(true).length() < 12000, "readable length");

        // Resampling: a tone keeps its pitch and level, one above the new limit disappears; piece size must not matter.
        for (int rate : new int[]{16000, 44100, 48000, 8000, 22050}) {
            float[] in = tone(rate, 1000, rate * 2), x = pieces(rate, in, 4096), y = pieces(rate, in, 777);
            check(Math.abs(x.length - 32000) < 100 && x.length == y.length || Math.abs(x.length - y.length) < 40, rate + " length " + x.length);
            for (int i = 0; i < Math.min(x.length, y.length); i++) if (Math.abs(x[i] - y[i]) > 1e-4) throw new AssertionError("pieces differ at " + i);
            double err = 0; for (int i = 2000; i < 30000; i++) err = Math.max(err, Math.abs(x[i] - 0.5 * Math.sin(2 * Math.PI * 1000 * i / 16000.0)));
            check(err < 0.01, rate + " error " + err);
        }
        float[] hi = pieces(48000, tone(48000, 11000, 96000), 4096); double m = 0; for (int i = 2000; i < 30000; i++) m = Math.max(m, Math.abs(hi[i])); check(m < 0.01, "alias " + m);
        System.out.println("RecTest: " + ok + " checks passed");
    }
    static List<Recording.Line> one(String s) { List<Recording.Line> l = new ArrayList<>(); l.add(new Recording.Line(0, 500, s)); return l; }
    static float[] tone(int rate, double hz, int n) { float[] f = new float[n]; for (int i = 0; i < n; i++) f[i] = (float) (0.5 * Math.sin(2 * Math.PI * hz * i / rate)); return f; }
    static float[] pieces(int rate, float[] in, int size) {
        Resampler r = new Resampler(rate, 16000); float[] out = new float[in.length * 2 + 100]; int n = 0;
        for (int i = 0; i < in.length; i += size) { float[] p = r.push(Arrays.copyOfRange(in, i, Math.min(in.length, i + size)), Math.min(size, in.length - i)); System.arraycopy(p, 0, out, n, p.length); n += p.length; }
        return Arrays.copyOf(out, n);
    }
}
