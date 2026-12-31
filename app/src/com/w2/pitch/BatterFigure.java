package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;

import java.io.InputStream;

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

    /** 1.4.19: which way the camera sees the batter */
    static final int VIEW_FRONT = 0, VIEW_BACK = 1, VIEW_SIDE = 2, VIEW_DIAG = 3;

    /** the old call: front = chest seen, else back; handedness from the side the hands go */
    static void draw(Canvas c, float centerX, float floorY, float height, int toCatcher, boolean front, int alpha) {
        draw(c, centerX, floorY, height, toCatcher, front ? VIEW_FRONT : VIEW_BACK, true, alpha);
    }

    /**
     * @param toCatcher +1 when the hands (catcher side) are to the right on the picture, -1 when to the left;
     *                  the face looks the other way. For the side view this is where the chest and face do NOT point.
     * @param view      VIEW_FRONT (chest seen), VIEW_BACK, VIEW_SIDE (seen along the pitch line), VIEW_DIAG (swing practice)
     * @param rhb       right-handed batter
     */
    static void draw(Canvas c, float centerX, float floorY, float height, int toCatcher, int view, boolean rhb, int alpha) {
        cx = centerX;
        fy = floorY;
        h = height;
        dir = toCatcher >= 0 ? 1 : -1;
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        // shadow on the floor
        fill.setColor(alpha / 2 << 24);
        c.drawOval(Math.min(X(-0.30f), X(0.28f)), Y(-0.022f), Math.max(X(-0.30f), X(0.28f)), Y(0.022f), fill);
        // 1.4.19: 원님's own guide pictures, one for each view and hand (uniform folds kept)
        int v = viewFor(view);
        if (v >= 0) {
            int k = v == VIEW_SIDE ? (dir < 0 ? 4 : 5) : v * 2 + (rhb ? 0 : 1);
            if (pics[k] != null) {
                picture(c, k, alpha);
                return;
            }
        }
        int save = c.saveLayerAlpha(null, alpha);
        boolean front = v != VIEW_BACK;
        // pass 1: the whole person a little bigger in a light colour = one outline around him
        grow = 0.011f;
        person(c, front, 0xFFF2F5F8, 0xFFF2F5F8, 0xFFF2F5F8, 0xFFF2F5F8, 0xFFF2F5F8);
        // pass 2: the person
        grow = 0f;
        person(c, front, 0xFFB9C2CE, 0xFF9AA5B3, 0xFF7E8A9A, 0xFF5E6878, 0xFFE8D27A);
        c.restoreToCount(save);
    }

    /** the view actually drawn for a screen's own view: the screen's when 자동, the chosen one otherwise, -1 for the plain figure */
    static int viewFor(int screenView) {
        if (style == STYLE_DRAWN) return -1;
        return style == STYLE_AUTO ? screenView : style - 1;
    }

    // ---------------------------------------------------------------- 1.4.19: 원님's guide pictures

    /** prefs key and the choices: 0 auto (by the screen), 1 front, 2 back, 3 side, 4 diagonal, 5 the plain drawn figure */
    static final String PREF = "batter_fig2";
    static final int STYLE_AUTO = 0, STYLE_DRAWN = 5;
    static final String[] NAMES = {"자동", "앞", "뒤", "옆", "대각", "단순"};
    static int style = STYLE_AUTO;
    /** index = view * 2 + (right-handed ? 0 : 1); the side pair is by facing instead: 4 faces right, 5 faces left */
    private static final String[] FILES = {"right-front", "left-front", "right-back", "left-back", "right-side", "left-side", "diagonal-1", "diagonal-2"};
    /** per picture: middle of the feet (x), top of the helmet (y), bottom of the feet (y), in picture pixels */
    private static final float[][] META = {
            {241.5f, 162.8f, 1050.0f}, {227.2f, 152.2f, 1014.8f},
            {219.4f, 167.2f, 1033.5f}, {245.6f, 140.2f, 1004.2f},
            {222.4f, 123.8f, 1005.8f}, {200.6f, 148.5f, 1021.5f},
            {207.8f, 166.5f, 1062.8f}, {210.8f, 143.2f, 1041.0f}};
    /** per picture: where its hands (catcher side) are, +1 right / -1 left; the side ones face away from that */
    private static final int[] NATIVE = {-1, 1, 1, -1, -1, 1, -1, 1};
    private static final Bitmap[] pics = new Bitmap[FILES.length];
    private static final Paint picPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final Matrix mx = new Matrix();

    /** reads the chosen style and loads the pictures once (missing pictures fall back to the drawn figure) */
    static void init(Context ctx, android.content.SharedPreferences prefs) {
        if (!prefs.contains(PREF)) {
            // 1.4.16-1.4.18 kept 0 auto, 1 side, 2 back, 3 plain; only the plain choice carries over
            int old = prefs.getInt("batter_fig", 0);
            prefs.edit().putInt(PREF, old == 3 ? STYLE_DRAWN : STYLE_AUTO).apply();
        }
        style = prefs.getInt(PREF, STYLE_AUTO);
        if (style < 0 || style > STYLE_DRAWN) style = STYLE_AUTO;
        for (int i = 0; i < pics.length; i++) {
            if (pics[i] != null) continue;
            try (InputStream in = ctx.getAssets().open("batter/guide/" + FILES[i] + ".webp")) {
                pics[i] = BitmapFactory.decodeStream(in);
            } catch (Throwable t) {
                pics[i] = null;
            }
        }
    }

    private static void picture(Canvas c, int k, int alpha) {
        Bitmap b = pics[k];
        float[] m = META[k];
        float s = h / (m[2] - m[1]);
        mx.reset();
        mx.postTranslate(-m[0], -m[2]);
        // mirrored only when the picture's hands are on the other side from where this screen wants them
        mx.postScale(NATIVE[k] == dir ? s : -s, s);
        mx.postTranslate(cx, fy);
        picPaint.setAlpha(alpha);
        c.drawBitmap(b, mx, picPaint);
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
