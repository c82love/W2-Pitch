package com.w2.pitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * 1.4.33: glowing lines (light around the skeleton lines and the trails), one setting for every screen.
 *
 * The glow is two wide see-through strokes of the same colour under the line, and a thin white
 * middle on top, so it stays light enough for the live camera screen (no blur, no picture work).
 * Only the drawing changes: nothing here is used for any call or measurement.
 */
final class Glow {
    static final String PREF = "glow_fx";

    /** bat colours in batting replays: a hit, a miss, no result (free swing), not known yet */
    static final int BAT_HIT = 0xFF3DDC84, BAT_MISS = 0xFFFF4D4D, BAT_NONE = 0xFFFF9F43;
    /** pitching replay: the throwing arm and the glove arm */
    static final int THROW_ARM = 0xFFFF5A8C, GLOVE_ARM = 0xFF5AC8FF;
    static final int ARMS = 0xFFFFFFFF;

    private Glow() {
    }

    static boolean on(Context c) {
        return c.getSharedPreferences("w2pitch", Context.MODE_PRIVATE).getBoolean(PREF, true);
    }

    static void set(Context c, boolean on) {
        c.getSharedPreferences("w2pitch", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply();
    }

    static int alpha(int color, float a) {
        int aa = Math.max(0, Math.min(255, Math.round((color >>> 24) * a)));
        return (aa << 24) | (color & 0x00FFFFFF);
    }

    /** the light under a line of width w; the caller then draws the line itself (and may call core()) */
    static void halo(Canvas c, Paint p, float x0, float y0, float x1, float y1, int color, float w) {
        Paint.Style st = p.getStyle();
        Paint.Cap cap = p.getStrokeCap();
        float ow = p.getStrokeWidth();
        int oc = p.getColor();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(w * 3.4f);
        p.setColor(alpha(color, 0.14f));
        c.drawLine(x0, y0, x1, y1, p);
        p.setStrokeWidth(w * 2.1f);
        p.setColor(alpha(color, 0.30f));
        c.drawLine(x0, y0, x1, y1, p);
        p.setStyle(st);
        p.setStrokeCap(cap);
        p.setStrokeWidth(ow);
        p.setColor(oc);
    }

    /** a thin white middle on a coloured line, so it looks lit */
    static void core(Canvas c, Paint p, float x0, float y0, float x1, float y1, float w) {
        Paint.Style st = p.getStyle();
        Paint.Cap cap = p.getStrokeCap();
        float ow = p.getStrokeWidth();
        int oc = p.getColor();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(Math.max(1f, w * 0.35f));
        p.setColor(0xCCFFFFFF);
        c.drawLine(x0, y0, x1, y1, p);
        p.setStyle(st);
        p.setStrokeCap(cap);
        p.setStrokeWidth(ow);
        p.setColor(oc);
    }

    /** a whole glowing line: light, the line, the white middle */
    static void line(Canvas c, Paint p, float x0, float y0, float x1, float y1, int color, float w) {
        halo(c, p, x0, y0, x1, y1, color, w);
        Paint.Style st = p.getStyle();
        Paint.Cap cap = p.getStrokeCap();
        float ow = p.getStrokeWidth();
        int oc = p.getColor();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(w);
        p.setColor(color);
        c.drawLine(x0, y0, x1, y1, p);
        p.setStyle(st);
        p.setStrokeCap(cap);
        p.setStrokeWidth(ow);
        p.setColor(oc);
        if (color != ARMS) core(c, p, x0, y0, x1, y1, w);
    }

    /** the light under a path (a trail) of width w */
    static void haloPath(Canvas c, Paint p, Path path, int color, float w) {
        Paint.Style st = p.getStyle();
        Paint.Cap cap = p.getStrokeCap();
        Paint.Join join = p.getStrokeJoin();
        float ow = p.getStrokeWidth();
        int oc = p.getColor();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(w * 3.6f);
        p.setColor(alpha(color, 0.12f));
        c.drawPath(path, p);
        p.setStrokeWidth(w * 2.2f);
        p.setColor(alpha(color, 0.26f));
        c.drawPath(path, p);
        p.setStyle(st);
        p.setStrokeCap(cap);
        p.setStrokeJoin(join);
        p.setStrokeWidth(ow);
        p.setColor(oc);
    }
}
