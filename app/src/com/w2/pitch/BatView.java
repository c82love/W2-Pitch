package com.w2.pitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/**
 * 1.0.0 batting: the picture that goes to the TV. A field seen from behind the plate, the
 * pitcher (the plain 3D figure, or the user's own video drawn under this view), the ball, the
 * zone, and after each pitch a result card with a timing bar.
 */
final class BatView extends View implements PitcherFigure.Projector {
    final PitcherFigure figure = new PitcherFigure();

    // ---- set by the activity (main thread)
    boolean videoPitcher;
    /** where the video is drawn, and the hand at the release in it (0..1 of that rect) */
    final RectF videoRect = new RectF();
    float vidHandX = 0.5f, vidHandY = 0.4f;
    boolean showZone = true;
    /** the pitch in the air (null = none) */
    BatPitch pitch;
    /** when the 3D pitcher starts his motion (0 = standing) */
    long windStart;
    /** when the ball leaves the hand (0 = not yet) */
    long tRelease;
    /** after the result: where the ball crossed, and the bat tip's height (NaN = no swing) */
    boolean showMark;
    float batHeight = Float.NaN;
    // the card
    String cardTitle, cardLine1, cardLine2;
    int cardColor = Ui.GREEN;
    /** swing timing in seconds (minus = early), NaN = no bar */
    float timing = Float.NaN;
    // top line
    String topLeft = "", topRight = "", center, preview;
    /** the TV lag test: 0 off, 1 dark, 2 white */
    int flash;
    /** small dot: the camera sees the tape (for the user standing at the plate) */
    boolean tipSeen;
    boolean camUsed;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] o = new float[3], o2 = new float[3], ball = new float[3];
    private final float[] hand = new float[2];
    private float W, H, cx, f, hy;

    static final float CZ = 5.0f, CH = 1.55f;
    /** 1.1.2: the 3D pitcher is drawn this many times bigger around his feet, so he reads on a TV */
    static final float BOOST = 2.6f;

    BatView(Context c) {
        super(c);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
    }

    @Override
    public void project(float x, float y, float z, float[] out) {
        float d = Math.max(0.3f, z + CZ);
        out[0] = cx + f * x / d;
        out[1] = hy - f * (y - CH) / d;
        out[2] = f / d;
    }

    /** true while something moves on the picture (the activity keeps redrawing) */
    boolean animating() {
        return pitch != null || windStart != 0 || flash != 0;
    }

    @Override
    protected void onDraw(Canvas c) {
        W = getWidth();
        H = getHeight();
        if (W <= 0 || H <= 0) return;
        if (flash != 0) {
            c.drawColor(flash == 2 ? 0xFFFFFFFF : 0xFF000000);
            return;
        }
        cx = W / 2f;
        // fit the plate area on any screen shape
        // 1.1.2: a little wider view and a lower horizon, so the bigger pitcher fits under the top line
        f = Math.min(1.7f * H, 2.2f * W);
        hy = 0.42f * H;
        long now = System.nanoTime();
        if (!videoPitcher) drawField(c);
        else drawVideoGround(c);
        drawZone(c, false);

        float s = -1;
        if (pitch != null && tRelease != 0) s = (now - tRelease) / 1e9f / pitch.flight;

        // pitcher
        if (!videoPitcher) {
            float k = 0;
            if (windStart != 0) k = (now - windStart) / 1e9f / PitcherFigure.WINDUP;
            if (k > 1.6f) k = 0; // back to the set position
            boolean inHand = pitch == null || tRelease == 0 || now < tRelease;
            figure.draw(c, this, Math.min(1f, k), BOOST, inHand && windStart != 0 && k < PitcherFigure.RELEASE_AT, hand);
        }

        // the ball
        if (pitch != null && s >= 0) {
            float ss = Math.min(s, 1.06f);
            pitch.at(ss, ball);
            project(ball[0], ball[1], ball[2], o);
            // start from the hand that is drawn, then follow the real path
            float hx, hyy;
            if (videoPitcher) {
                hx = videoRect.left + vidHandX * videoRect.width();
                hyy = videoRect.top + vidHandY * videoRect.height();
            } else {
                PitcherFigure.Projector pr = this;
                float[] rp = figure.releasePoint();
                float[] rs = new float[3];
                pr.project(rp[0], rp[1], rp[2], rs);
                // the figure is drawn BOOST times bigger around his feet
                float[] feet = new float[3];
                pr.project(0, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, feet);
                hx = feet[0] + (rs[0] - feet[0]) * BOOST;
                hyy = feet[1] + (rs[1] - feet[1]) * BOOST;
            }
            project(pitch.rx, pitch.ry, BatPitch.D, o2);
            float blend = (1 - Math.min(1, ss)) * (1 - Math.min(1, ss));
            float bx = o[0] + (hx - o2[0]) * blend, by = o[1] + (hyy - o2[1]) * blend;
            float r = Math.max(3f, 0.037f * o[2]);
            // shadow on the ground
            project(ball[0], 0, ball[2], o2);
            p.setShader(null);
            p.setColor(0x44000000);
            c.drawOval(o2[0] - r * 1.2f, o2[1] - r * 0.35f, o2[0] + r * 1.2f, o2[1] + r * 0.35f, p);
            p.setShader(new RadialGradient(bx - r * 0.35f, by - r * 0.35f, r * 1.3f,
                    new int[]{0xFFFFFFFF, 0xFFF1F1EC, 0xFFB9B9B2}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(bx, by, r, p);
            p.setShader(null);
        }
        drawZone(c, true);

        if (showMark && pitch != null) drawMark(c);
        drawTop(c);
        if (cardTitle != null) drawCard(c);
        if (center != null) drawCenter(c, center);
        if (animating()) postInvalidateOnAnimation();
    }

    private void drawField(Canvas c) {
        // sky
        p.setShader(new LinearGradient(0, 0, 0, hy, 0xFF2B4C7E, 0xFF7FA7D8, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, hy + 1, p);
        // stands far away
        p.setShader(null);
        p.setColor(0xFF263445);
        c.drawRect(0, hy - 0.06f * H, W, hy, p);
        // grass
        p.setShader(new LinearGradient(0, hy, 0, H, 0xFF2E6B35, 0xFF3F8A45, Shader.TileMode.CLAMP));
        c.drawRect(0, hy, W, H, p);
        p.setShader(null);
        // mowing stripes
        p.setColor(0x14FFFFFF);
        for (int i = 0; i < 12; i += 2) {
            float z0 = 6 + i * 6, z1 = z0 + 6;
            project(-60, 0, z0, o);
            project(60, 0, z1, o2);
            c.drawRect(0, o2[1], W, o[1], p);
        }
        // infield dirt around the plate and the mound
        p.setColor(0xFFB58357);
        ovalOnGround(c, 0, 0.4f, 3.2f, 2.4f);
        ovalOnGround(c, 0, PitcherFigure.RUBBER_Z, 2.7f, 2.7f);
        p.setColor(0xFFC28F62);
        ovalOnGround(c, 0, PitcherFigure.RUBBER_Z, 1.6f, 1.6f);
        // rubber
        p.setColor(0xFFF4F4F0);
        project(-0.3f, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, o);
        project(0.3f, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z - 0.15f, o2);
        c.drawRect(o[0], o[1] - 1, o2[0], o2[1] + 1, p);
        // foul lines
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, H / 260f));
        p.setColor(0xDDFFFFFF);
        project(0, 0, 0, o);
        project(-40, 0, 40, o2);
        c.drawLine(o[0], o[1], o2[0], o2[1], p);
        project(40, 0, 40, o2);
        c.drawLine(o[0], o[1], o2[0], o2[1], p);
        // batter's boxes
        p.setColor(0x99FFFFFF);
        boxOnGround(c, -0.35f - 1.22f, -0.35f, -0.9f, 0.9f);
        boxOnGround(c, 0.35f, 0.35f + 1.22f, -0.9f, 0.9f);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawVideoGround(Canvas c) {
        // the video is under this view; only darken the part below it a little so the zone reads
        p.setShader(null);
        p.setColor(0x33000000);
        c.drawRect(0, Math.max(videoRect.bottom, 0), W, H, p);
    }

    private void ovalOnGround(Canvas c, float x, float z, float rx, float rz) {
        project(x - rx, 0, z, o);
        project(x + rx, 0, z, o2);
        float l = o[0], r = o2[0];
        project(x, 0, z + rz, o);
        project(x, 0, z - rz, o2);
        c.drawOval(l, o[1], r, o2[1], p);
    }

    private void boxOnGround(Canvas c, float x0, float x1, float z0, float z1) {
        float[] a = new float[3], b = new float[3], d = new float[3], e = new float[3];
        project(x0, 0, z0, a);
        project(x1, 0, z0, b);
        project(x1, 0, z1, d);
        project(x0, 0, z1, e);
        Path path = new Path();
        path.moveTo(a[0], a[1]);
        path.lineTo(b[0], b[1]);
        path.lineTo(d[0], d[1]);
        path.lineTo(e[0], e[1]);
        path.close();
        c.drawPath(path, p);
    }

    /** the zone: plate on the ground, and the box at the front of the plate */
    private void drawZone(Canvas c, boolean front) {
        if (!front) {
            // home plate
            float[] a = new float[3];
            Path path = new Path();
            project(-0.215f, 0, 0, a);
            path.moveTo(a[0], a[1]);
            project(0.215f, 0, 0, a);
            path.lineTo(a[0], a[1]);
            project(0.215f, 0, -0.215f, a);
            path.lineTo(a[0], a[1]);
            project(0, 0, -0.43f, a);
            path.lineTo(a[0], a[1]);
            project(-0.215f, 0, -0.215f, a);
            path.lineTo(a[0], a[1]);
            path.close();
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFF4F4F0);
            c.drawPath(path, p);
            return;
        }
        if (!showZone) return;
        project(-BatPitch.ZW, BatPitch.ZT, 0, o);
        project(BatPitch.ZW, BatPitch.ZB, 0, o2);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x14FFFFFF);
        c.drawRect(o[0], o[1], o2[0], o2[1], p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, H / 300f));
        p.setColor(0xCCFFFFFF);
        c.drawRect(o[0], o[1], o2[0], o2[1], p);
        p.setStrokeWidth(Math.max(1f, H / 700f));
        p.setColor(0x55FFFFFF);
        float w3 = (o2[0] - o[0]) / 3f, h3 = (o2[1] - o[1]) / 3f;
        for (int i = 1; i < 3; i++) {
            c.drawLine(o[0] + w3 * i, o[1], o[0] + w3 * i, o2[1], p);
            c.drawLine(o[0], o[1] + h3 * i, o2[0], o[1] + h3 * i, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private void drawMark(Canvas c) {
        project(pitch.tx, pitch.ty, 0, o);
        float r = Math.max(5f, 0.037f * o[2]);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(pitch.isStrike() ? 0xFFFFC93C : 0xFF6FB3FF);
        c.drawCircle(o[0], o[1], r, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, r / 4));
        p.setColor(0xFF000000);
        c.drawCircle(o[0], o[1], r, p);
        if (!Float.isNaN(batHeight)) {
            // where the bat tip went through, as a short bar at that height
            float y = BatPitch.ZB + batHeight * (BatPitch.ZT - BatPitch.ZB);
            project(-BatPitch.ZW * 1.6f, y, 0, o);
            project(BatPitch.ZW * 1.6f, y, 0, o2);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Math.max(4f, H / 120f));
            p.setColor(0xCCFF7A00);
            c.drawLine(o[0], o[1], o2[0], o2[1], p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private void drawTop(Canvas c) {
        float th = Math.max(16f, H * 0.045f);
        tp.setTextSize(th);
        p.setShader(null);
        p.setColor(0xAA0E1116);
        c.drawRect(0, 0, W, th * 1.9f, p);
        tp.setColor(0xFFFFFFFF);
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText(topLeft, th * 0.7f, th * 1.3f, tp);
        tp.setTextAlign(Paint.Align.RIGHT);
        tp.setColor(0xFFFFC93C);
        c.drawText(topRight, W - th * 0.7f, th * 1.3f, tp);
        if (preview != null) {
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setColor(0xFFBFE3FF);
            c.drawText(preview, W / 2f, th * 1.3f, tp);
        }
        if (camUsed) {
            // a dot that says the side camera sees the tape
            p.setColor(tipSeen ? 0xFF3DDC84 : 0x66FFFFFF);
            c.drawCircle(W - th * 0.6f, th * 2.6f, th * 0.28f, p);
        }
    }

    private void drawCard(Canvas c) {
        float cw = Math.min(W * 0.42f, H * 0.95f), pad = cw * 0.06f;
        float t1 = cw * 0.15f, t2 = cw * 0.068f;
        boolean bar = !Float.isNaN(timing);
        float ch = pad * 2 + t1 + t2 * 1.5f * ((cardLine1 != null ? 1 : 0) + (cardLine2 != null ? 1 : 0)) + (bar ? t2 * 3.2f : 0);
        float x0 = W - cw - pad, y0 = H * 0.16f;
        RectF r = new RectF(x0, y0, x0 + cw, y0 + ch);
        p.setShader(null);
        p.setColor(0xE60E1116);
        c.drawRoundRect(r, pad, pad, p);
        p.setColor(cardColor);
        c.drawRect(x0, y0 + pad, x0 + pad * 0.35f, y0 + ch - pad, p);
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTextSize(t1);
        tp.setColor(cardColor);
        float y = y0 + pad + t1 * 0.85f;
        c.drawText(cardTitle, x0 + pad * 1.2f, y, tp);
        tp.setTextSize(t2);
        tp.setColor(0xFFFFFFFF);
        if (cardLine1 != null) {
            y += t2 * 1.6f;
            c.drawText(fit(cardLine1, cw - pad * 2.2f), x0 + pad * 1.2f, y, tp);
        }
        if (cardLine2 != null) {
            y += t2 * 1.45f;
            tp.setColor(0xFFB8C0CC);
            c.drawText(fit(cardLine2, cw - pad * 2.2f), x0 + pad * 1.2f, y, tp);
        }
        if (bar) {
            float bx0 = x0 + pad * 1.2f, bx1 = x0 + cw - pad, by = y + t2 * 1.6f;
            float range = 0.15f;
            p.setColor(0xFF2A313B);
            c.drawRoundRect(new RectF(bx0, by, bx1, by + t2 * 0.6f), t2 * 0.3f, t2 * 0.3f, p);
            float mid = (bx0 + bx1) / 2f, half = (bx1 - bx0) / 2f;
            p.setColor(0xFF3DDC84);
            float g = half * 0.035f / range;
            c.drawRect(mid - g, by, mid + g, by + t2 * 0.6f, p);
            float m = mid + half * Math.max(-1f, Math.min(1f, timing / range));
            p.setColor(0xFFFFFFFF);
            c.drawCircle(m, by + t2 * 0.3f, t2 * 0.45f, p);
            tp.setTextSize(t2 * 0.8f);
            tp.setColor(0xFF9AA4B2);
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText("빠름", bx0, by + t2 * 1.75f, tp);
            tp.setTextAlign(Paint.Align.RIGHT);
            c.drawText("늦음", bx1, by + t2 * 1.75f, tp);
        }
    }

    private String fit(String s, float maxW) {
        if (tp.measureText(s) <= maxW) return s;
        while (s.length() > 2 && tp.measureText(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private void drawCenter(Canvas c, String s) {
        float th = Math.max(18f, H * 0.06f);
        tp.setTextSize(th);
        tp.setTextAlign(Paint.Align.CENTER);
        float w = tp.measureText(s) + th * 1.4f;
        p.setShader(null);
        p.setColor(0xCC0E1116);
        RectF r = new RectF(W / 2f - w / 2f, H * 0.82f - th * 1.1f, W / 2f + w / 2f, H * 0.82f + th * 0.6f);
        c.drawRoundRect(r, th * 0.5f, th * 0.5f, p);
        tp.setColor(0xFFFFFFFF);
        c.drawText(s, W / 2f, H * 0.82f, tp);
    }
}
