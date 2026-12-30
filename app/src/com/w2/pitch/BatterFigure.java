package com.w2.pitch;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * 1.1.1-1.1.2: a see-through person in a batting stance for the side-camera guide: knees a little
 * bent, feet apart, hands at the back shoulder, the bat up over it, helmet turned toward the
 * pitcher. Smooth, rounded body parts with one soft outline around the whole person.
 * Sized by height H (pixels, floor to top of the helmet) and placed by the middle of the feet.
 */
final class BatterFigure {
    private BatterFigure() {
    }

    private static final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static float cx, fy, h, grow;
    private static int dir;

    private static float X(float x) {
        return cx + dir * x * h;
    }

    private static float Y(float y) {
        return fy + y * h;
    }

    /**
     * @param toCatcher +1 when the catcher is to the right on the picture, -1 when to the left
     * @param front     true when the camera sees the batter's chest (false: his back)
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
        c.drawOval(Math.min(X(-0.30f), X(0.28f)), Y(-0.022f), Math.max(X(-0.30f), X(0.28f)), Y(0.022f), fill);
        int save = c.saveLayerAlpha(null, alpha);
        // pass 1: the whole person a little bigger in a light colour = one outline around him
        grow = 0.011f;
        person(c, front, 0xFFF2F5F8, 0xFFF2F5F8, 0xFFF2F5F8, 0xFFF2F5F8, 0xFFF2F5F8);
        // pass 2: the person
        grow = 0f;
        person(c, front, 0xFFB9C2CE, 0xFF9AA5B3, 0xFF7E8A9A, 0xFF5E6878, 0xFFE8D27A);
        c.restoreToCount(save);
    }

    private static void person(Canvas c, boolean front, int body, int far, int helmet, int shoe, int bat) {
        int backLimb = front ? far : body, frontLimb = front ? body : far;
        float hx = 0.095f, hy = -0.835f;
        // legs: thigh, knee, calf with a little bulge, ankle; the front leg (pitcher side) and the back leg.
        // Only the arms are shaded near/far, so the body reads as one shape.
        fill.setColor(body);
        leg(c, -0.07f, -0.16f, -0.19f);
        leg(c, 0.07f, 0.115f, 0.155f);
        fill.setColor(shoe);
        shoe(c, -0.19f, -1);
        shoe(c, 0.155f, 1);
        // seen from the chest the arms are in front of the body; seen from the back, behind it
        if (!front) arms(c, hx, hy, backLimb, frontLimb);
        torso(c, body);
        // hips: joins the legs to the body
        fill.setColor(body);
        seg(c, -0.06f, -0.495f, 0.05f, 0.06f, -0.495f, 0.05f);
        head(c, body, helmet, shoe);
        if (front) arms(c, hx, hy, backLimb, frontLimb);
        // the bat: knob at the hands, a thin handle, then the thick barrel, up and back
        fill.setColor(bat);
        double a = Math.toRadians(36);
        float L = 0.46f, sx = (float) Math.sin(a), sy = (float) -Math.cos(a);
        float kx = hx - sx * 0.03f, ky = hy - sy * 0.03f;
        circle(c, kx, ky, 0.012f);
        seg(c, kx, ky, 0.009f, hx + sx * L * 0.45f, hy + sy * L * 0.45f, 0.012f);
        seg(c, hx + sx * L * 0.45f, hy + sy * L * 0.45f, 0.012f, hx + sx * L, hy + sy * L, 0.019f);
    }

    private static void leg(Canvas c, float hipX, float kneeX, float footX) {
        float hipY = -0.50f, kneeY = -0.275f, ankY = -0.045f;
        // thigh: wide at the hip, narrower at the knee
        seg(c, hipX, hipY, 0.058f, kneeX, kneeY, 0.037f);
        // calf: bulge a third of the way down, thin at the ankle
        float mx = kneeX + (footX - kneeX) * 0.3f, my = kneeY + (ankY - kneeY) * 0.3f;
        seg(c, kneeX, kneeY, 0.037f, mx - dirSide(kneeX) * 0.006f, my, 0.038f);
        seg(c, mx - dirSide(kneeX) * 0.006f, my, 0.038f, footX, ankY, 0.022f);
    }

    /** -1 on the pitcher side, +1 on the catcher side (the calf bulges to the back of the leg) */
    private static float dirSide(float x) {
        return x < 0 ? -1 : 1;
    }

    private static void shoe(Canvas c, float x, int side) {
        Path p = new Path();
        // toe pointing a little outward, heel rounded
        float toe = side * 0.035f;
        p.moveTo(X(x - 0.035f), Y(-0.002f));
        p.quadTo(X(x - 0.04f), Y(-0.05f), X(x), Y(-0.05f));
        p.quadTo(X(x + 0.04f + toe * 0.3f), Y(-0.045f), X(x + 0.045f + toe * 0.3f), Y(-0.002f));
        p.close();
        grownPath(c, p, x, -0.026f);
    }

    private static void torso(Canvas c, int color) {
        fill.setColor(color);
        Path t = new Path();
        // shoulders round over the top, chest, a narrower waist, hips
        t.moveTo(X(-0.135f), Y(-0.765f));
        t.quadTo(X(-0.14f), Y(-0.825f), X(-0.075f), Y(-0.83f));
        t.quadTo(X(0.0f), Y(-0.845f), X(0.08f), Y(-0.835f));
        t.quadTo(X(0.145f), Y(-0.83f), X(0.14f), Y(-0.77f));
        t.quadTo(X(0.12f), Y(-0.66f), X(0.088f), Y(-0.60f));
        t.quadTo(X(0.095f), Y(-0.54f), X(0.105f), Y(-0.48f));
        t.quadTo(X(0.0f), Y(-0.445f), X(-0.105f), Y(-0.48f));
        t.quadTo(X(-0.092f), Y(-0.54f), X(-0.09f), Y(-0.60f));
        t.quadTo(X(-0.125f), Y(-0.66f), X(-0.135f), Y(-0.765f));
        t.close();
        grownPath(c, t, 0f, -0.65f);
    }

    /**
     * 1.2.2: the head is drawn from the side, face toward the pitcher (the TV), because a batter
     * turns his head to watch the ball while his chest faces the side camera. Before, the head was a
     * plain oval and looked as if he faced the camera.
     */
    private static void head(Canvas c, int skin, int helmet, int eye) {
        // neck
        fill.setColor(skin);
        seg(c, 0.0f, -0.82f, 0.026f, -0.008f, -0.87f, 0.023f);
        // head in profile: back of the head on the catcher side, forehead, nose and chin toward the pitcher
        Path hd = new Path();
        hd.moveTo(X(0.044f), Y(-0.905f));
        hd.quadTo(X(0.05f), Y(-0.972f), X(-0.002f), Y(-0.976f));
        hd.quadTo(X(-0.045f), Y(-0.972f), X(-0.05f), Y(-0.932f));
        hd.lineTo(X(-0.068f), Y(-0.908f));     // nose
        hd.lineTo(X(-0.052f), Y(-0.898f));
        hd.quadTo(X(-0.056f), Y(-0.878f), X(-0.046f), Y(-0.868f)); // mouth
        hd.quadTo(X(-0.04f), Y(-0.852f), X(-0.02f), Y(-0.852f));  // chin
        hd.quadTo(X(0.012f), Y(-0.852f), X(0.022f), Y(-0.872f));   // jaw
        hd.quadTo(X(0.04f), Y(-0.878f), X(0.044f), Y(-0.905f));
        hd.close();
        grownPath(c, hd, 0f, -0.91f);
        // batting helmet: dome over the top and back, the ear flap over the ear, the brim to the front
        fill.setColor(helmet);
        Path hm = new Path();
        hm.moveTo(X(0.058f), Y(-0.9f));
        hm.quadTo(X(0.064f), Y(-0.992f), X(-0.004f), Y(-0.994f));
        hm.quadTo(X(-0.052f), Y(-0.99f), X(-0.056f), Y(-0.94f));
        hm.lineTo(X(-0.02f), Y(-0.936f));
        hm.quadTo(X(-0.006f), Y(-0.93f), X(-0.004f), Y(-0.9f));  // flap over the ear
        hm.quadTo(X(0.012f), Y(-0.876f), X(0.034f), Y(-0.884f));
        hm.lineTo(X(0.058f), Y(-0.9f));
        hm.close();
        grownPath(c, hm, 0f, -0.94f);
        Path br = new Path();
        br.moveTo(X(-0.05f), Y(-0.944f));
        br.quadTo(X(-0.095f), Y(-0.944f), X(-0.112f), Y(-0.93f));
        br.quadTo(X(-0.085f), Y(-0.924f), X(-0.046f), Y(-0.93f));
        br.close();
        grownPath(c, br, -0.08f, -0.935f);
        // the eye, looking at the pitcher
        if (grow == 0f) {
            fill.setColor(eye);
            circle(c, -0.036f, -0.918f, 0.005f);
        }
    }

    private static void arms(Canvas c, float hx, float hy, int backLimb, int frontLimb) {
        // the back arm: elbow up and out, forearm back in to the hands
        fill.setColor(backLimb);
        seg(c, 0.115f, -0.79f, 0.034f, 0.215f, -0.775f, 0.025f);
        seg(c, 0.215f, -0.775f, 0.025f, hx + 0.012f, hy + 0.005f, 0.02f);
        // the front arm: across the chest to the hands
        fill.setColor(frontLimb);
        seg(c, -0.115f, -0.785f, 0.034f, -0.025f, -0.705f, 0.025f);
        seg(c, -0.025f, -0.705f, 0.025f, hx, hy + 0.012f, 0.02f);
        // the hands, one over the other on the handle
        circle(c, hx - 0.004f, hy + 0.012f, 0.019f);
        circle(c, hx + 0.004f, hy - 0.012f, 0.018f);
    }

    // ---------------------------------------------------------------- shapes (units of H)

    private static void circle(Canvas c, float x, float y, float r) {
        c.drawCircle(X(x), Y(y), (r + grow) * h, fill);
    }

    /** a rounded piece from (x1,y1) radius r1 to (x2,y2) radius r2 */
    private static void seg(Canvas c, float x1, float y1, float r1, float x2, float y2, float r2) {
        float ax = X(x1), ay = Y(y1), bx = X(x2), by = Y(y2);
        float R1 = (r1 + grow) * h, R2 = (r2 + grow) * h;
        float dx = bx - ax, dy = by - ay, d = (float) Math.sqrt(dx * dx + dy * dy);
        if (d > 0.5f) {
            float nx = -dy / d, ny = dx / d;
            Path p = new Path();
            p.moveTo(ax + nx * R1, ay + ny * R1);
            p.lineTo(bx + nx * R2, by + ny * R2);
            p.lineTo(bx - nx * R2, by - ny * R2);
            p.lineTo(ax - nx * R1, ay - ny * R1);
            p.close();
            c.drawPath(p, fill);
        }
        c.drawCircle(ax, ay, R1, fill);
        c.drawCircle(bx, by, R2, fill);
    }

    /** draws a path, scaled up around (x, y) by the outline width when drawing the outline */
    private static void grownPath(Canvas c, Path p, float x, float y) {
        if (grow <= 0) {
            c.drawPath(p, fill);
            return;
        }
        // the outline pass: stroke the same path, which makes it grow by half the stroke on every side
        Paint.Style st = fill.getStyle();
        float sw = fill.getStrokeWidth();
        fill.setStyle(Paint.Style.FILL_AND_STROKE);
        fill.setStrokeWidth(grow * 2 * h);
        fill.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(p, fill);
        fill.setStyle(st);
        fill.setStrokeWidth(sw);
    }
}
