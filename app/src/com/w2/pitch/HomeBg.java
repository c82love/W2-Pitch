package com.w2.pitch;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 1.2.1: the home screen's faint background. The same code-drawn ballpark as the batting screen
 * (no photos, no outside art), drawn small and stretched so it comes out soft, with its colours
 * turned down and a dark veil on top so the buttons stay easy to read.
 */
final class HomeBg extends Drawable {
    private static Bitmap cache;
    private static int cacheW, cacheH;

    private final Paint pic = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint veil = new Paint();
    private final Rect src = new Rect();

    HomeBg() {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0.75f);
        pic.setColorFilter(new ColorMatrixColorFilter(m));
        pic.setAlpha(190); // 1.2.3: was 118, too faint behind the buttons
    }

    private static Bitmap picture(int w, int h) {
        // a quarter of the size: stretched back up it looks soft, and it is quick to draw
        int sw = Math.max(16, w / 4), sh = Math.max(16, h / 4);
        if (cache == null || cacheW != sw || cacheH != sh) {
            Ballpark park = new Ballpark();
            // the field seen from behind home plate; the picture is drawn a bit wider than tall
            // when the phone stands, so the diamond stays in view
            park.field(sw, sh);
            try {
                cache = park.picture();
                cacheW = sw;
                cacheH = sh;
            } catch (Throwable t) {
                cache = null;
            }
        }
        return cache;
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        c.drawColor(Ui.BG);
        Bitmap bm = picture(b.width(), b.height());
        if (bm != null) {
            src.set(0, 0, bm.getWidth(), bm.getHeight());
            c.drawBitmap(bm, src, b, pic);
        }
        // darker at the top (title) and the bottom (start button), lighter in the middle
        veil.setShader(new LinearGradient(0, b.top, 0, b.bottom,
                new int[]{0xE00E1116, 0x800E1116, 0x700E1116, 0xD60E1116},
                new float[]{0f, 0.35f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(b, veil);
    }

    @Override
    public void setAlpha(int a) {
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
