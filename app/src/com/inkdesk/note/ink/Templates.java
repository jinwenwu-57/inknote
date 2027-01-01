package com.inkdesk.note.ink;

import android.graphics.Canvas;
import android.graphics.Paint;

public final class Templates {
    public static final String[] IDS = {"blank", "lined", "narrow", "grid", "dots", "cornell", "todo", "music"};
    public static final String[] NAMES = {"空白", "横线", "窄横线", "方格", "点阵", "康奈尔", "待办清单", "五线谱"};

    private Templates() {}

    public static void draw(Canvas c, String id, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFB4B4B4);
        p.setStrokeWidth(2);
        switch (id) {
            case "lined": lines(c, p, 0, w, 210, h, 92); break;
            case "narrow": lines(c, p, 0, w, 170, h, 68); break;
            case "grid":
                for (int x = 60; x < w; x += 60) c.drawLine(x, 0, x, h, p);
                for (int y = 60; y < h; y += 60) c.drawLine(0, y, w, y, p);
                break;
            case "dots":
                p.setColor(0xFF8C8C8C);
                for (int y = 60; y < h; y += 60) for (int x = 60; x < w; x += 60) c.drawCircle(x, y, 2.6f, p);
                break;
            case "cornell":
                lines(c, p, 480, w, 300, h - 420, 84);
                p.setColor(0xFF707070);
                p.setStrokeWidth(3);
                c.drawLine(0, 216, w, 216, p);
                c.drawLine(480, 216, 480, h - 420, p);
                c.drawLine(0, h - 420, w, h - 420, p);
                break;
            case "todo":
                lines(c, p, 170, w - 90, 260, h, 110);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0xFF707070);
                p.setStrokeWidth(3);
                for (int y = 260; y < h; y += 110) c.drawRect(90, y - 62, 138, y - 14, p);
                break;
            case "music":
                for (int y = 220; y + 100 < h; y += 260) lines(c, p, 80, w - 80, y, y + 97, 24);
                break;
            default:
        }
    }

    private static void lines(Canvas c, Paint p, int x0, int x1, int y0, int y1, int step) {
        for (int y = y0; y < y1; y += step) c.drawLine(x0, y, x1, y, p);
    }
}
