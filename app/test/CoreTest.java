import com.inkdesk.note.ink.*;
import com.inkdesk.note.search.SearchText;
import com.inkdesk.note.model.*;
import java.io.*;
import java.util.*;

/** Desktop unit tests for the storage and ink core (no Android). */
public class CoreTest {
    static int n;
    static void check(boolean ok, String what) { n++; if (!ok) throw new AssertionError("FAILED: " + what); }

    static Stroke draw(int tool, float w, float[][] pts, float exitSpeedPx) {
        StrokeBuilder b = new StrokeBuilder(tool, 0xFF000000, w, 1);
        float t = 0;
        for (float[] q : pts) { b.add(q[0], q[1], q[2], t); t += 3; }
        return b.finish();
    }
    static float[][] line(float x0, float y0, float x1, float y1, int k) {
        float[][] r = new float[k][];
        for (int i = 0; i < k; i++) { float u = i / (k - 1f); r[i] = new float[]{x0 + (x1 - x0) * u, y0 + (y1 - y0) * u, 1500}; }
        return r;
    }
    static float[] raw(float... xy) {
        Stroke.Pts p = new Stroke.Pts();
        for (int i = 0; i + 3 < xy.length; i += 2)
            for (int k = 0; k < 30; k++) { float u = k / 30f; p.add(xy[i] + (xy[i + 2] - xy[i]) * u + (k % 3 - 1) * 1.2f, xy[i + 1] + (xy[i + 3] - xy[i + 1]) * u + (k % 2) * 1.5f, 5); }
        return p.toArray();
    }
    static List<Element> list(Element... e) { return new ArrayList<>(Arrays.asList(e)); }

    static void trace(File d) throws IOException {
        d.mkdirs();
        for (String s : new String[]{"ink.txt", "ink-old.txt"}) new File(d, s).delete();
        File f = new File(d, "ink.txt");
        try (com.inkdesk.note.InkTrace.Store s = new com.inkdesk.note.InkTrace.Store(d, 100)) { s.write("one\n"); s.write("two\n"); }
        check(f.length() == 100 && text(f).equals("one\ntwo\n"), "trace lines follow each other");
        try (com.inkdesk.note.InkTrace.Store s = new com.inkdesk.note.InkTrace.Store(d, 100)) {
            s.write("three\n");
            check(text(f).equals("one\ntwo\nthree\n"), "trace goes on after a restart");
            for (int i = 0; i < 12; i++) s.write("line " + (100 + i) + "\n");
        }
        check(f.length() == 100 && text(f).endsWith("line 111\n"), "trace: newest is kept");
        check((text(new File(d, "ink-old.txt")) + text(f)).startsWith("one\ntwo\nthree\nline 100\n"), "trace: nothing lost when it starts a new file");
    }
    static String text(File f) throws IOException { String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8"); return s.substring(0, s.lastIndexOf('\n') + 1); }

    public static void main(String[] a) throws Exception {
        trace(new File(a.length > 0 ? a[0] + "-trace" : "out/trace"));
        // Tip: a fast exit is sharp, a stop before lifting stays full.
        Stroke fast = draw(Stroke.BRUSH, 8, line(0, 0, 600, 0, 60), 0);
        float[][] slow = line(0, 0, 600, 0, 60);
        float[][] stop = Arrays.copyOf(slow, 160);
        for (int i = 60; i < 160; i++) stop[i] = new float[]{600, 0, 1500};
        Stroke held = draw(Stroke.BRUSH, 8, stop, 0);
        check(fast.p[fast.p.length - 1] < 0.35f * max(fast), "flick end is thin " + fast.p[fast.p.length - 1] + "/" + max(fast));
        check(held.p[held.p.length - 1] > 1.4f * fast.p[fast.p.length - 1], "held end is fuller");
        Stroke ball = draw(Stroke.BALL, 5, line(0, 0, 600, 0, 60), 0);
        check(ball.p[ball.p.length - 1] > 0.8f * max(ball), "ball pen has no taper");
        check(Math.abs(fast.p[fast.p.length - 3] - 600) < 12, "stroke reaches the pen-up point");
        check(fast.p.length / 3 < 60, "simplified: " + fast.p.length / 3);
        check(draw(Stroke.FOUNTAIN, 6, new float[][]{{5, 5, 900}, {5, 6, 1200}, {5, 6, 300}}, 0).p.length == 6, "tap makes a dot");

        // Partial erase.
        Stroke s = new Stroke(Stroke.BALL, 1, new float[]{0, 0, 4, 1000, 0, 4});
        s.id = 1; s.z = 77; s.layer = 2;
        List<Stroke> f = s.erase(500, -50, 500, 50, 20);
        check(f.size() == 2, "a 2-point line crossed in the middle splits");
        check(Math.abs(f.get(0).p[3] - 478.6f) < 2 && Math.abs(f.get(1).p[0] - 521.4f) < 2, "cut position " + f.get(0).p[3]);
        check(f.get(0).z == 77 && f.get(0).layer == 2, "fragments keep order and layer");
        check(s.erase(500, 60, 600, 60, 20) == null, "miss leaves stroke alone");
        check(s.erase(0, 0, 1000, 0, 10).isEmpty(), "full cover erases all");
        check(s.erase(3, 0, 990, 0, 20).isEmpty(), "no crumbs");

        // Lasso: a line counts by its length, however few points it is stored with.
        float[] ring = {100, -50, 0, 900, -50, 0, 900, 50, 0, 100, 50, 0};
        check(Math.abs(s.inside(ring) - 0.8f) < 0.01f, "80 % of a 2-point line inside: " + s.inside(ring));
        check(s.inside(new float[]{0, -50, 0, 500, -50, 0, 500, 50, 0, 0, 50, 0}) < 0.51f, "half inside is not enough");
        Stroke bunched = new Stroke(Stroke.BALL, 1, new float[]{0, 0, 1, 5, 0, 2, 10, 0, 3, 990, 0, 3, 995, 0, 2, 1000, 0, 1});
        check(bunched.inside(ring) > 0.79f, "points bunched at the tips do not decide");
        check(new Stroke(Stroke.BALL, 1, new float[]{500, 0, 4, 500, 0, 4}).inside(ring) == 1, "a dot inside");
        check(new Stroke(Stroke.BALL, 1, new float[]{950, 0, 4, 950, 0, 4}).inside(ring) == 0, "a dot outside");

        // Page log: replay, torn tail, compaction.
        File dir = new File(a[0]);
        Files.deleteTree(dir);
        dir.mkdirs();
        File pf = new File(dir, "p.ink");
        Stroke s2 = draw(Stroke.FOUNTAIN, 6, line(10, 10, 300, 200, 50), 0);
        s2.id = 2; s2.z = 5;
        {
            ImageEl full = new ImageEl("x.png", new float[]{1, 0, 0, 1, 50, 60}, 0, 0, 100, 40), faint = full.faded(102);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream dout = new java.io.DataOutputStream(bo);
            faint.write(dout);
            full.write(dout);
            java.io.DataInputStream di = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bo.toByteArray()));
            ImageEl p = (ImageEl) Element.read(di), q = (ImageEl) Element.read(di);
            check(p.alpha == 102 && p.type() == Element.IMAGE_FADED && q.alpha == 255 && q.type() == Element.IMAGE && di.read() < 0, "picture opacity round trip");
            check(((ImageEl) p.transformed(new float[]{2, 0, 0, 2, 0, 0})).alpha == 102 && p.cropped(1, 1, 50, 20).alpha == 102, "a moved or cropped picture keeps its opacity");
            check(p.faded(255).type() == Element.IMAGE, "an opaque picture is stored the old way");
        }
        ImageEl im = new ImageEl("x.png", new float[]{1, 0, 0, 1, 50, 60}, 0, 0, 100, 40);
        im.id = 3; im.z = 1;
        TextEl tx = new TextEl("你好 ink", 2, 40, 200, 50, new float[]{1, 0, 0, 1, 5, 6});
        tx.id = 4; tx.z = 9;
        PageLog.append(pf, new Edit(list(), list(s, s2, im, tx)));
        PageLog.append(pf, new Edit(list(s), list()));
        PageLog.Loaded L = PageLog.load(pf);
        check(L.elements.size() == 3 && L.elements.get(0).id == 3 && L.elements.get(2).id == 4, "replay and order");
        check(((TextEl) L.elements.get(2)).text.equals("你好 ink"), "text round trip");
        {
            check(tx.type() == Element.TEXT, "the system font keeps the old format");
            File tf = new File(dir, "t.ink");
            TextEl fa = new TextEl("宋体粗", 7, 52, 300, 60, new float[]{1, 0, 0, 1, 5, 6}, "serif*"), fb = new TextEl("plain", 1, 40, 99, 50, new float[]{1, 0, 0, 1, 5, 6});
            fa.id = 11; fb.id = 12; fb.z = 1;
            PageLog.append(tf, new Edit(list(), list(fa, fb)));
            List<Element> r = PageLog.load(tf).elements;
            TextEl x = (TextEl) r.get(0), y = (TextEl) r.get(1);
            check(r.size() == 2 && x.font.equals("serif*") && x.text.equals("宋体粗") && x.color == 7 && x.size == 52 && y.font.isEmpty() && y.text.equals("plain"), "font round trip");
            check(((TextEl) x.transformed(new float[]{2, 0, 0, 2, 0, 0})).font.equals("serif*"), "a moved text keeps its font");
        }
        float[] q = ((Stroke) L.elements.get(1)).p;
        check(q.length == s2.p.length && Math.abs(q[4] - s2.p[4]) < 0.05f, "stroke round trip");
        File sf = new File(dir, "sound.ink");
        SoundEl snd = new SoundEl("18bf7d9f-63fb-4450-8823-46de14591515", "录音 一", 17536, new float[]{1, 0, 0, 1, 30, 40});
        snd.id = 9; snd.z = 3;
        PageLog.append(sf, new Edit(list(), list(snd, tx)));
        Element back = PageLog.load(sf).elements.get(0);
        SoundEl s9 = (SoundEl) back.transformed(new float[]{2, 0, 0, 2, 0, 0});
        check(((SoundEl) back).ms == 17536 && s9.rec.equals(snd.rec) && s9.name.equals("录音 一"), "recording card round trip");
        check(s9.l == 60 && s9.t == 80 && s9.r == 60 + 2 * SoundEl.W && s9.id != 9, "recording card moves and scales");
        long good = pf.length();
        PageLog.append(pf, new Edit(list(im), list()));
        for (long cut = pf.length() - 1; cut > good; cut -= 3) {
            File torn = new File(dir, "torn.ink");
            Files.copy(pf, torn);
            try (RandomAccessFile r = new RandomAccessFile(torn, "rw")) { r.setLength(cut); }
            check(PageLog.load(torn).elements.size() == 3, "torn record ignored");
            PageLog.append(torn, new Edit(list(tx), list()));
            check(PageLog.load(torn).elements.size() == 2, "appending after repair works");
        }
        L = PageLog.load(pf);
        PageLog.compact(pf, L.elements);
        check(PageLog.load(pf).elements.size() == 2 && PageLog.load(pf).records == 1, "compact");

        // Writing fails for a while (disk full): nothing may get lost or out of order, and the file stays readable.
        PageWriter pw = new PageWriter();
        File full = new File(dir, "full.ink");
        pw.append(full, new Edit(list(), list(s2)));
        check(pw.isEmpty(), "written at once");
        full.setWritable(false);
        for (Edit e : new Edit[]{new Edit(list(), list(tx)), new Edit(list(s2), list()), new Edit(list(), list(im))}) {
            boolean threw = false;
            try { pw.append(full, e); } catch (java.io.IOException x) { threw = true; }
            check(threw, "failure is reported");
        }
        check(pw.waiting(full).size() == 3 && PageLog.load(full).elements.size() == 1, "failed edits are kept");
        full.setWritable(true);
        pw.retryAll();
        L = PageLog.load(full);
        check(pw.isEmpty() && L.elements.size() == 2 && L.elements.get(0).id == 3 && L.elements.get(1).id == 4, "failed edits written later, in order");

        // Up to 1.3 a restart could repeat ids: the older stroke must come back, under the same new id each time.
        File dup = new File(dir, "dup.ink");
        Stroke o1 = draw(Stroke.FOUNTAIN, 6, line(10, 10, 300, 10, 20), 0), o2 = draw(Stroke.FOUNTAIN, 6, line(10, 50, 300, 50, 20), 0), o3 = draw(Stroke.FOUNTAIN, 6, line(10, 90, 300, 90, 20), 0);
        o1.id = o2.id = o3.id = 77;
        o1.z = 1; o2.z = 2; o3.z = 3;
        for (Stroke o : new Stroke[]{o1, o2, o3}) PageLog.append(dup, new Edit(list(), list(o)));
        L = PageLog.load(dup);
        Set<Long> ids = new HashSet<>();
        for (Element e : L.elements) ids.add(e.id);
        check(L.elements.size() == 3 && ids.size() == 3 && L.rescued >= 2, "strokes with a repeated id all survive");
        check(PageLog.load(dup).elements.get(0).id == L.elements.get(0).id, "rescued id is stable");
        PageLog.append(dup, new Edit(list(L.elements.get(0)), list()));
        PageLog.append(dup, new Edit(list(L.elements.get(2)), list()));
        L = PageLog.load(dup);
        check(L.elements.size() == 1 && Math.abs(L.elements.get(0).t - o2.t) < 1, "rescued strokes can be erased one by one");
        check(PageLog.parse(PageLog.snapshot(Arrays.asList(o1, o2, o3))).elements.size() == 3, "repeated ids in one snapshot");
        PageLog.compact(dup, PageLog.parse(PageLog.snapshot(Arrays.asList(o1, o2, o3))).elements);
        check(PageLog.load(dup).elements.size() == 3 && PageLog.load(dup).rescued == 0, "clean after compaction");
        ids.clear();
        for (int i = 0; i < 20000; i++) ids.add(Element.newId());
        check(ids.size() == 20000, "fresh ids");

        // A crash at any byte of the newest edit loses at most that edit.
        byte[] all = java.nio.file.Files.readAllBytes(full.toPath());
        int last = -1;
        for (int cut = 8; cut <= all.length; cut++) {
            int rec = PageLog.parse(java.util.Arrays.copyOf(all, cut)).records;
            check(rec == last || rec == last + 1, "records appear one by one");
            last = rec;
        }
        check(last == 4, "all records read");

        // Damaged note.json.
        String id = java.util.UUID.randomUUID().toString();
        File nd = new File(dir, id);
        new File(nd, "pages").mkdirs();
        Note nn = new Note();
        nn.uuid = id;
        nn.title = "原来的名字";
        nn.layers.add(new Note.Layer("图层 1"));
        nn.pages.add(new Note.Page());
        nn.modified = System.currentTimeMillis();
        byte[] json = nn.toJson().toString().getBytes("UTF-8");
        File meta = new File(nd, "note.json"), ink1 = new File(nd, "pages/" + nn.pages.get(0).id + ".ink");
        Files.writeAtomic(meta, json);
        PageLog.append(ink1, new Edit(list(), list(s2)));
        check(Note.read(nd).title.equals(nn.title) && Note.read(nd).modified == nn.modified, "healthy note");
        ink1.setLastModified(nn.modified + 60_000);
        check(Note.read(nd).modified >= nn.modified + 59_000, "ink newer than note.json counts as a change");
        String extra = java.util.UUID.randomUUID().toString();
        PageLog.append(new File(nd, "pages/" + extra + ".ink"), new Edit(list(), list(tx)));
        check(Note.read(nd).pages.size() == 1, "healthy note.json decides which pages exist");
        for (int how = 0; how < 4; how++) {
            byte[] bad = how == 0 ? new byte[0] : how == 1 ? new byte[json.length] : how == 2 ? java.util.Arrays.copyOf(json, json.length / 2) : "{}".getBytes();
            for (boolean bak : new boolean[]{true, false}) {
                java.nio.file.Files.write(meta.toPath(), bad);
                File bk = new File(nd, "note.json.bak");
                bk.delete();
                if (bak) Files.writeAtomic(bk, json);
                Note got = Note.read(nd);
                check(got.uuid.equals(id) && got.pages.size() == 2, "damaged note.json: all pages found " + how);
                check(got.title.equals(bak ? nn.title : "恢复的笔记"), "damaged note.json: title " + how);
                check(Note.read(nd).pages.size() == 2, "repaired on disk");
            }
        }
        java.nio.file.Files.write(meta.toPath(), "{\"format\":2}".getBytes());
        boolean refused = false;
        try { Note.read(nd); } catch (org.json.JSONException x) { refused = true; }
        check(refused && Files.readText(meta).equals("{\"format\":2}"), "newer format is left alone");

        // Shapes.
        check(ShapeRecognizer.recognize(0, 0, 5, raw(0, 0, 400, 12)).p.length == 6, "line");
        check(ShapeRecognizer.recognize(0, 0, 5, raw(0, 0, 400, 12)).p[4] == ShapeRecognizer.recognize(0, 0, 5, raw(0, 0, 400, 12)).p[1], "line snaps level");
        check(ShapeRecognizer.recognize(0, 0, 5, raw(0, 0, 400, 8, 405, 300, 4, 296, 0, 6)).p.length == 15, "rectangle");
        check(ShapeRecognizer.recognize(0, 0, 5, raw(200, 0, 400, 300, 0, 300, 198, 5)).p.length == 12, "triangle");
        Stroke.Pts c = new Stroke.Pts();
        for (int i = 0; i < 90; i++) { double g = i / 89.0 * 2 * Math.PI; c.add((float) (300 + 150 * Math.cos(g) + (i % 3) * 2), (float) (300 + 140 * Math.sin(g)), 5); }
        check(ShapeRecognizer.recognize(0, 0, 5, c.toArray()).p.length / 3 > 30, "circle");
        // Search text.
        check(SearchText.of("Deep-\r\nLearn\u0002\r\ning  model").text.equals("deeplearning model"), "hyphen line breaks: " + SearchText.of("Deep-\r\nLearn\u0002\r\ning  model").text);
        check(SearchText.of("深 度\n学习 of ＡＢＣ １２").text.equals("深度学习of abc 12"), "cjk spacing: " + SearchText.of("深 度\n学习 of ＡＢＣ １２").text);
        check(SearchText.of("E-ink").text.equals("eink") && SearchText.of("a - b").text.equals("a - b") && SearchText.of("3-4").text.equals("3-4"), "hyphens");
        SearchText.simplify = x -> x.equals("學") ? "学" : x.equals("習") ? "习" : x;
        check(SearchText.of("機器學習").text.endsWith("学习"), "traditional");
        String src = "We use Deep-\r\nLearning for 深 度學習.";
        java.util.List<int[]> m = SearchText.matches(src, SearchText.words("deeplearning　深度学习"));
        check(m.size() == 2 && src.substring(m.get(0)[0], m.get(0)[1]).equals("Deep-\r\nLearning") && src.substring(m.get(1)[0], m.get(1)[1]).equals("深 度學習"), "match positions");
        check(SearchText.words("  A b a ").size() == 2 && SearchText.words("   ").isEmpty(), "query words");
        check(SearchText.words("“credible  Commitment” 民主 \"x").equals(java.util.Arrays.asList("credible commitment", "民主", "x")), "phrases: " + SearchText.words("“credible  Commitment” 民主 \"x"));
        check(SearchText.chinese("使用 Mohen 记笔记") && !SearchText.chinese("The word 你好 means hello in Chinese"), "language");
        check(SearchText.flow("one two\r\nthree exam-\r\nple\n中文\n换行").equals("one two three example中文换行"), "flow: " + SearchText.flow("one two\r\nthree exam-\r\nple\n中文\n换行"));
        char[] odd = new char[4000]; java.util.Random rnd = new java.util.Random(5);
        for (int t = 0; t < 200; t++) {
            for (int i = 0; i < odd.length; i++) odd[i] = rnd.nextInt(4) == 0 ? (char) rnd.nextInt(65536) : " -\n\u0002aB中ﬁ".charAt(rnd.nextInt(8));
            String o = new String(odd); SearchText x = SearchText.of(o); boolean ok = true;
            for (int i = 0; i < x.text.length(); i++) ok &= x.at[i] < o.length() && (i == 0 || x.at[i] >= x.at[i - 1]);
            check(ok, "positions stay in order"); SearchText.flow(o);
        }

        // Lines of writing: two lines with descenders and dots, a second column, a big drawing, highlighter.
        List<Element> page = new ArrayList<>();
        for (int line = 0; line < 2; line++) for (int i = 0; i < 12; i++) page.add(box(100 + i * 45, 200 + line * 110, 34, i % 5 == 4 ? 80 : 50));
        page.add(box(100 + 12 * 45, 245, 5, 5));
        for (int i = 0; i < 6; i++) page.add(box(1200 + i * 45, 215, 34, 50));
        page.add(box(300, 600, 900, 900));
        page.add(new Stroke(Stroke.MARKER, 0, new float[]{90, 225, 40, 700, 225, 40}));
        page.add(new Stroke(0, 0, new float[]{90, 230, 4, 400, 231, 4, 700, 229, 4}));
        List<InkLines.Line> ls = InkLines.of(page);
        check(ls.size() == 3, "lines " + ls.size());
        check(ls.get(0).strokes.size() == 13 && ls.get(1).strokes.size() == 6 && ls.get(2).strokes.size() == 12, "strokes per line");
        check(ls.get(0).strokes.get(0) == page.get(0) && ls.get(0).strokes.get(12) == page.get(24), "writing order kept");
        check(InkLines.of(new ArrayList<>()).isEmpty(), "no ink");
        // Four characters with a rule through them and a wavy line above, next to long rules.
        // Two lines written uphill: the end of the lower one is as high as the start of the upper one.
        List<Element> hill = new ArrayList<>();
        for (int row = 0; row < 2; row++) for (int k = 0; k < 12; k++) {
            float hx = 200 + k * 110, hy = 600 + row * 190 - k * 16;
            hill.add(box(hx, hy, 80, 45));
            hill.add(box(hx + 10, hy + 35, 50, 75));
        }
        List<InkLines.Line> up = InkLines.of(hill);
        check(up.size() == 2 && up.get(0).strokes.size() == 24 && up.get(1).strokes.size() == 24, "uphill writing: " + up.size());
        List<Element> hand = new ArrayList<>();
        for (int k = 0; k < 6; k++) hand.add(new Stroke(1, 0, new float[]{296 + (k % 2) * 620, 563 + k / 2 * 200, 4, 880 + (k % 2) * 620, 566 + k / 2 * 200, 4}));
        float[] wave = new float[180];
        for (int k = 0; k < 60; k++) { wave[k * 3] = 500 + k * 11; wave[k * 3 + 1] = 350 + 40 * (float) Math.sin(k / 9.0); wave[k * 3 + 2] = 4; }
        hand.add(new Stroke(0, 0, wave));
        for (int k = 0; k < 4; k++) { hand.add(box(1090 + k * 120, 690, 90, 60)); hand.add(box(1100 + k * 120, 740, 60, 110)); }
        List<InkLines.Line> hl = InkLines.of(hand);
        check(hl.size() == 1 && hl.get(0).strokes.size() == 8, "rules and waves are not writing: " + hl.size());
        // A backup is read back before it replaces the previous one.
        byte[] noise = new byte[200_000];
        new java.util.Random(5).nextBytes(noise);
        byte[] whole = container(noise, true), lacking = container(noise, false);
        check(intact(whole), "a good container passes");
        check(!intact(lacking), "a missing asset is noticed");
        for (int at : new int[]{2000, 60_000, 150_000, 190_000}) {
            byte[] hurt = whole.clone();
            hurt[at] ^= 0x10;
            check(!intact(hurt), "a changed byte is noticed at " + at);
            check(!intact(java.util.Arrays.copyOf(whole, at)), "a cut file is noticed at " + at);
        }
        check(!intact(new byte[0]), "an empty file is noticed");
        System.out.println("CoreTest: " + n + " checks passed");
    }
    static byte[] container(byte[] asset, boolean all) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(o)) {
            z.putNextEntry(new java.util.zip.ZipEntry("manifest.json"));
            z.write("{\"entries\":{\"assets/a.pdf\":\"x\"}}".getBytes("UTF-8"));
            z.putNextEntry(new java.util.zip.ZipEntry("note.json"));
            z.write("{}".getBytes("UTF-8"));
            z.putNextEntry(new java.util.zip.ZipEntry(all ? "assets/a.pdf" : "assets/b.pdf"));
            z.write(asset);
        }
        return o.toByteArray();
    }
    static boolean intact(byte[] d) throws Exception {
        java.io.File f = java.io.File.createTempFile("container", ".mohen");
        try {
            java.nio.file.Files.write(f.toPath(), d);
            Files.verify(f);
            return true;
        } catch (java.io.IOException e) {
            return false;
        } finally {
            f.delete();
        }
    }
    static Stroke box(float x, float y, float w, float h) { return new Stroke(0, 0, new float[]{x, y, 4, x + w, y + h / 2, 4, x, y + h, 4}); }
    static float max(Stroke s) { float m = 0; for (int i = 2; i < s.p.length; i += 3) m = Math.max(m, s.p[i]); return m; }
}
