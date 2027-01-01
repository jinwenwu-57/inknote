package com.inkdesk.note;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import com.inkdesk.note.model.Stroke;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class Prefs {
    /** One slot in the toolbar. The same tool can appear any number of times with its own colour and width. */
    public static final class Pen {
        public int tool, color;
        public float width;
        public Pen(int tool, int color, float width) {
            this.tool = tool;
            this.color = color;
            this.width = width;
        }
    }

    public static final String[] TOOL_NAMES = {"圆珠笔", "钢笔", "毛笔", "铅笔", "虚线", "荧光笔"};
    public static final int[] INK = {0xFF000000, 0xFF5A5A5A, 0xFF9A9A9A, 0xFF1238C8, 0xFF0A84D0, 0xFFD01818,
            0xFFE0246E, 0xFFE86A00, 0xFF8A5A2B, 0xFF0A8A3A, 0xFF00897B, 0xFF7A28C0};
    public static final int[] MARK = {0xFFFFF04D, 0xFFFFD24D, 0xFFFFB27A, 0xFFFFA3C4, 0xFFFF9C94, 0xFFD9B3FF,
            0xFFA8D4FF, 0xFF9DEBF2, 0xFFA8F0B4, 0xFFD6F27A, 0xFFDADADA, 0xFFE8CFA8};

    private Prefs() {}

    public static SharedPreferences get(Context c) { return c.getSharedPreferences("inknote", Context.MODE_PRIVATE); }

    public static boolean on(Context c, String key, boolean def) { return get(c).getBoolean(key, def); }

    /** 0 light hand, 1 normal, 2 firm hand. */
    public static float gamma(Context c) { return new float[]{0.5f, 0.75f, 1.15f}[get(c).getInt("pressure", 1)]; }

    public static float maxWidth(int tool) { return tool == Stroke.MARKER ? 80 : 30; }
    public static float minWidth(int tool) { return tool == Stroke.MARKER ? 12 : 2; }

    public static List<Pen> pens(Context c) {
        List<Pen> r = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(get(c).getString("pens", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                r.add(new Pen(o.getInt("t"), o.getInt("c"), (float) o.getDouble("w")));
            }
        } catch (JSONException e) {
            r.clear();
        }
        if (r.isEmpty()) {
            r.add(new Pen(Stroke.FOUNTAIN, Color.BLACK, 5));
            r.add(new Pen(Stroke.BRUSH, Color.BLACK, 8));
            r.add(new Pen(Stroke.BALL, INK[3], 4));
            r.add(new Pen(Stroke.BALL, INK[5], 4));
            r.add(new Pen(Stroke.MARKER, MARK[0], 34));
            r.add(new Pen(Stroke.MARKER, MARK[3], 34));
            r.add(new Pen(Stroke.MARKER, MARK[8], 34));
        }
        return r;
    }

    /** Colours chosen in the picker, newest first. */
    public static List<Integer> recentColors(Context c) {
        List<Integer> r = new ArrayList<>();
        for (String s : get(c).getString("recentColors", "").split(",")) if (!s.isEmpty()) r.add(Integer.parseInt(s));
        return r;
    }

    public static void addRecentColor(Context c, int color) {
        List<Integer> r = recentColors(c);
        r.remove((Integer) color);
        r.add(0, color);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(10, r.size()); i++) s.append(r.get(i)).append(',');
        get(c).edit().putString("recentColors", s.toString()).apply();
    }

    /** Opacity in percent, and a colour with another opacity. */
    public static int opacity(int color) { return Math.round(Color.alpha(color) / 2.55f); }
    public static int withOpacity(int color, int percent) { return Math.round(percent * 2.55f) << 24 | color & 0xFFFFFF; }
    public static int sameOpacity(int rgb, int as) { return as & 0xFF000000 | rgb & 0xFFFFFF; }

    public static void savePens(Context c, List<Pen> pens) {
        try {
            JSONArray a = new JSONArray();
            for (Pen p : pens) a.put(new JSONObject().put("t", p.tool).put("c", p.color).put("w", p.width));
            get(c).edit().putString("pens", a.toString()).apply();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
