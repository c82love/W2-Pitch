package com.w2.pitch;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * 1.1.1: a see-through person in a batting stance for the side-camera guide: knees a little bent,
 * feet apart, hands at the back shoulder, the bat up over it, helmet turned toward the pitcher.
 * Sized by height H (pixels, floor to top of the helmet) and placed by the middle of the feet.
 */
final class BatterFigure {
    private BatterFigure() {
    }

    private static final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static float cx, fy, h;
    private static int dir;

    private static float X(float x) {
        return cx + dir * x * h;
    }

    private static float Y(float y) {
        return fy + y * h;
    }

    /**
     * @param dir   +1 when the catcher is to the right on the picture, -1 when to the left
     * @param front true when the camera sees the batter's chest (false: his back)
     */
    static void draw(Canvas c, float centerX, float floorY, float height, int toCatcher, boolean front, int alpha) {
        cx = centerX;
        fy = floorY;
        h = height;
        dir = toCatcher >= 0 ? 1 : -1;
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        // shadow on the floor
        fill.setColor(alpha / 2 << 24);
        c.drawOval(Math.min(X(-0.30f), X(0.28f)), Y(-0.025f), Math.max(X(-0.30f), X(0.28f)), Y(0.025f), fill);
        int save = c.saveLayerAlpha(null, alpha);
        int body = 0xFFC9D1DB, far = 0xFFA9B3C0, helmet = 0xFF8C98A8, bat = 0xFFF2DE7A;
        // the arm and leg away from the camera are a little darker, so the stance reads
        int backLimb = front ? far : body, frontLimb = front ? body : far;
        // legs: front (pitcher side) and back
        fill.setColor(frontLimb);
        limb(c, -0.075f, -0.50f, 0.095f, -0.155f, -0.27f, 0.07f);
        limb(c, -0.155f, -0.27f, 0.07f, -0.19f, -0.035f, 0.05f);
        foot(c, -0.19f, -1);
        fill.setColor(backLimb);
        limb(c, 0.075f, -0.50f, 0.095f, 0.11f, -0.275f, 0.07f);
        limb(c, 0.11f, -0.275f, 0.07f, 0.155f, -0.035f, 0.05f);
        foot(c, 0.155f, 1);
        float hx = 0.10f, hy = -0.845f;
        // seen from the chest the arms are in front of the body; seen from the back, behind it
        if (!front) drawArms(c, hx, hy, backLimb, frontLimb);
        // torso
        fill.setColor(body);
        Path t = new Path();
        t.moveTo(X(-0.13f), Y(-0.805f));
        t.quadTo(X(0.0f), Y(-0.835f), X(0.135f), Y(-0.815f));
        t.lineTo(X(0.09f), Y(-0.57f));
        t.lineTo(X(0.10f), Y(-0.47f));
        t.quadTo(X(0.0f), Y(-0.44f), X(-0.10f), Y(-0.47f));
        t.lineTo(X(-0.088f), Y(-0.57f));
        t.close();
        c.drawPath(t, fill);
        c.drawCircle(X(-0.115f), Y(-0.79f), 0.04f * h, fill);
        c.drawCircle(X(0.12f), Y(-0.80f), 0.04f * h, fill);
        // neck and head
        limb(c, 0.0f, -0.80f, 0.05f, -0.005f, -0.86f, 0.045f);
        c.drawOval(Math.min(X(-0.055f), X(0.055f)), Y(-0.975f), Math.max(X(-0.055f), X(0.055f)), Y(-0.835f), fill);
        // helmet with the brim toward the pitcher
        fill.setColor(helmet);
        Path hm = new Path();
        float hl = Math.min(X(-0.062f), X(0.062f)), hr = Math.max(X(-0.062f), X(0.062f));
        hm.addArc(hl, Y(-0.985f), hr, Y(-0.86f), 180, 180);
        c.drawPath(hm, fill);
        c.drawRect(hl, Y(-0.925f), hr, Y(-0.905f), fill);
        limb(c, -0.04f, -0.912f, 0.022f, -0.105f, -0.905f, 0.016f);
        if (front) drawArms(c, hx, hy, backLimb, frontLimb);
        // the bat: knob at the hands, barrel up and back
        fill.setColor(bat);
        double a = Math.toRadians(38);
        float L = 0.46f;
        float tx = hx + (float) Math.sin(a) * L, ty = hy - (float) Math.cos(a) * L;
        limb(c, hx - 0.012f, hy + 0.02f, 0.016f, hx + (tx - hx) * 0.45f, hy + (ty - hy) * 0.45f, 0.022f);
        limb(c, hx + (tx - hx) * 0.45f, hy + (ty - hy) * 0.45f, 0.022f, tx, ty, 0.036f);
        c.restoreToCount(save);
    }


    private static void drawArms(Canvas c, float hx, float hy, int backLimb, int frontLimb) {
        // the back arm (elbow up) and the front arm across the chest, hands at the back shoulder
        fill.setColor(backLimb);
        limb(c, 0.12f, -0.80f, 0.06f, 0.225f, -0.79f, 0.05f);
        limb(c, 0.225f, -0.79f, 0.05f, hx + 0.01f, hy, 0.042f);
        fill.setColor(frontLimb);
        limb(c, -0.115f, -0.79f, 0.06f, -0.02f, -0.71f, 0.05f);
        limb(c, -0.02f, -0.71f, 0.05f, hx, hy + 0.01f, 0.042f);
        c.drawCircle(X(hx), Y(hy), 0.032f * h, fill);
    }

    /** a limb from (x1,y1) width w1 to (x2,y2) width w2, rounded at both ends (units of H) */
    private static void limb(Canvas c, float x1, float y1, float w1, float x2, float y2, float w2) {
        float ax = X(x1), ay = Y(y1), bx = X(x2), by = Y(y2);
        float dx = bx - ax, dy = by - ay, d = (float) Math.sqrt(dx * dx + dy * dy);
        if (d < 0.5f) return;
        float nx = -dy / d, ny = dx / d;
        float r1 = w1 * h / 2, r2 = w2 * h / 2;
        Path p = new Path();
        p.moveTo(ax + nx * r1, ay + ny * r1);
        p.lineTo(bx + nx * r2, by + ny * r2);
        p.lineTo(bx - nx * r2, by - ny * r2);
        p.lineTo(ax - nx * r1, ay - ny * r1);
        p.close();
        c.drawPath(p, fill);
        c.drawCircle(ax, ay, r1, fill);
        c.drawCircle(bx, by, r2, fill);
    }

    /** a shoe, toes pointing away from the middle a little */
    private static void foot(Canvas c, float x, int side) {
        float a = X(x - 0.045f), b = X(x + 0.045f);
        c.drawOval(Math.min(a, b), Y(-0.04f), Math.max(a, b), Y(0.0f), fill);
    }
}
