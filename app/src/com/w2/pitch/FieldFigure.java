package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.InputStream;

/**
 * 1.4.22: the people drawn on the zone screen to place the phone by (원님's own pictures):
 * the catcher from the front for the behind-pitcher and floor spots (the same view), the catcher from the side for the
 * side camera, and the pitcher and the catcher's back for the spot behind the catcher.
 * Only drawings over the camera picture; nothing in the judging uses them.
 */
final class FieldFigure {
    static final int CATCHER_FRONT = 0, PITCHER_BACK_RIGHT = 1, CATCHER_SIDE_LEFT = 2, CATCHER_SIDE_RIGHT = 3,
            PITCHER_RIGHT = 4, PITCHER_LEFT = 5, CATCHER_BACK_CLOSE = 6, PITCHER_BACK_LEFT = 7;
    // the pitcher's back (behind the pitcher and the floor spots) is drawn once its pictures are in assets/field
    private static final String[] FILES = {"catcher-front", "pitcher-back-right", "catcher-side-left",
            "catcher-side-right", "pitcher-right-front", "pitcher-left-front", "catcher-back-close", "pitcher-back-left"};
    private static final Bitmap[] pics = new Bitmap[FILES.length];
    private static final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final RectF dst = new RectF();
    static final int ALPHA = 130;

    private FieldFigure() {
    }

    static void init(Context ctx) {
        for (int i = 0; i < pics.length; i++) {
            if (pics[i] != null) continue;
            try (InputStream in = ctx.getAssets().open("field/" + FILES[i] + ".webp")) {
                pics[i] = BitmapFactory.decodeStream(in);
            } catch (Throwable t) {
                pics[i] = null;
            }
        }
    }

    static boolean has(int k) {
        return k >= 0 && k < pics.length && pics[k] != null;
    }

    /** width of picture k when drawn h tall */
    static float widthAt(int k, float h) {
        Bitmap b = pics[k];
        return b == null ? 0 : h * b.getWidth() / b.getHeight();
    }

    /** picture k, h tall, its bottom centre at (cx, footY) */
    static void draw(Canvas c, int k, float cx, float footY, float h) {
        Bitmap b = pics[k];
        if (b == null || h < 4) return;
        float w = h * b.getWidth() / b.getHeight();
        dst.set(cx - w / 2, footY - h, cx + w / 2, footY);
        paint.setAlpha(ALPHA);
        c.drawBitmap(b, null, dst, paint);
    }

    /** picture k w wide, its bottom left corner at (left, bottom): the catcher's back cut at the edges */
    static void drawCorner(Canvas c, int k, float left, float bottom, float w) {
        Bitmap b = pics[k];
        if (b == null || w < 4) return;
        float h = w * b.getHeight() / b.getWidth();
        dst.set(left, bottom - h, left + w, bottom);
        paint.setAlpha(ALPHA);
        c.drawBitmap(b, null, dst, paint);
    }

    /** height over width of picture k */
    static float aspect(int k) {
        Bitmap b = pics[k];
        return b == null ? 1 : (float) b.getHeight() / b.getWidth();
    }
}
