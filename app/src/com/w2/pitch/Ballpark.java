package com.w2.pitch;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Random;

/**
 * 1.1.3: a code-drawn ballpark (no photos, no real team art). Two cameras: the TV view from
 * behind the plate (same as BatView) and a raised camera that looks out over the field for the
 * batted ball. The still parts are drawn once into a picture and reused.
 */
final class Ballpark implements PitcherFigure.Projector {
    float W, H, cx, cy, f, hy;
    // plate camera
    float ez, ey;
    // raised camera
    boolean raised;
    float rx, ry, rz, sn, cs;

    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final float[] a = new float[3], b = new float[3];

    /** the TV view: same numbers as BatView */
    void plate(float W, float H) {
        this.W = W;
        this.H = H;
        raised = false;
        cx = W / 2f;
        f = Math.min(1.7f * H, 2.2f * W);
        hy = 0.42f * H;
        ez = -BatView.CZ;
        ey = BatView.CH;
    }

    /** the raised camera behind home plate, looking out over the field */
    void field(float W, float H) {
        this.W = W;
        this.H = H;
        raised = true;
        cx = W / 2f;
        cy = H / 2f;
        f = Math.min(1.25f * H, 1.0f * W);
        rx = 0;
        ry = 24f;
        rz = -30f;
        sn = (float) Math.sin(Math.toRadians(16));
        cs = (float) Math.cos(Math.toRadians(16));
        hy = cy - f * sn / cs;
    }

    @Override
    public void project(float x, float y, float z, float[] out) {
        if (raised) {
            float vx = x - rx, vy = y - ry, vz = z - rz;
            float d = Math.max(0.3f, -vy * sn + vz * cs);
            float up = vy * cs + vz * sn;
            out[0] = cx + f * vx / d;
            out[1] = cy - f * up / d;
            out[2] = f / d;
            return;
        }
        float d = Math.max(0.3f, z - ez);
        out[0] = cx + f * x / d;
        out[1] = hy - f * (y - ey) / d;
        out[2] = f / d;
    }

    /** the still picture for this camera */
    Bitmap picture() {
        Bitmap bm = Bitmap.createBitmap(Math.max(1, (int) W), Math.max(1, (int) H), Bitmap.Config.ARGB_8888);
        ground(new Canvas(bm));
        return bm;
    }

    private void poly(Canvas c, int color, float[]... pts) {
        Path path = new Path();
        for (int i = 0; i < pts.length; i++) {
            project(pts[i][0], pts[i][1], pts[i][2], a);
            if (i == 0) path.moveTo(a[0], a[1]); else path.lineTo(a[0], a[1]);
        }
        path.close();
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawPath(path, p);
    }

    private static float[] v(float x, float y, float z) { return new float[]{x, y, z}; }

    /** distance from home to the wall at angle t (degrees, 0 = centre field) */
    static float wallR(float t) {
        float at = Math.abs(t);
        if (at <= 45) return 98f + 22f * (float) Math.cos(Math.toRadians(at * 2));
        float k = (at - 45) / 40f;
        return 98f + (24f - 98f) * k;
    }

    static float[] onArc(float t, float r, float y) {
        double q = Math.toRadians(t);
        return v((float) (r * Math.sin(q)), y, (float) (r * Math.cos(q)));
    }

    void ground(Canvas c) {
        // sky
        p.setShader(new LinearGradient(0, 0, 0, hy, 0xFF4F86C9, 0xFFB8D4EE, Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.FILL);
        c.drawRect(0, 0, W, hy + 2, p);
        p.setShader(null);
        Random r = new Random(7);
        for (int i = 0; i < 9; i++) {
            float x = r.nextFloat() * W, y = r.nextFloat() * hy * 0.35f, s = (0.05f + r.nextFloat() * 0.07f) * W;
            p.setColor(0x66FFFFFF);
            c.drawOval(x - s, y - s * 0.22f, x + s, y + s * 0.22f, p);
            c.drawOval(x - s * 0.5f, y - s * 0.34f, x + s * 0.4f, y + s * 0.1f, p);
        }
        // light towers
        for (int sgn = -1; sgn <= 1; sgn += 2) {
            for (float t : new float[]{38f, 62f}) {
                float tt = sgn * t, rr = wallR(tt) + 45;
                float[] base = onArc(tt, rr, 0), top = onArc(tt, rr, 52);
                project(base[0], base[1], base[2], a);
                project(top[0], top[1], top[2], b);
                p.setColor(0xFF6E7681);
                p.setStrokeWidth(Math.max(2, b[2] * 0.9f));
                c.drawLine(a[0], a[1], b[0], b[1], p);
                float lw = b[2] * 7, lh = b[2] * 4;
                p.setColor(0xFF4A515B);
                c.drawRect(b[0] - lw, b[1] - lh, b[0] + lw, b[1], p);
                p.setColor(0xFFFFF7D6);
                for (int i = 0; i < 6; i++) for (int j = 0; j < 3; j++)
                    c.drawRect(b[0] - lw + (i + 0.2f) * lw / 3f, b[1] - lh + (j + 0.2f) * lh / 3f,
                            b[0] - lw + (i + 0.8f) * lw / 3f, b[1] - lh + (j + 0.8f) * lh / 3f, p);
            }
        }
        // stands: tiers behind the wall, with a crowd
        Random crowd = new Random(11);
        int[] cc = {0xFFE9E3D6, 0xFF2D3C57, 0xFFC9473F, 0xFF3F6FB5, 0xFFDCC36A, 0xFF8A8F98, 0xFF1E2228, 0xFFF0F0F0};
        float step = 2.5f;
        for (float t = -88; t < 88; t += step) {
            float t2 = t + step;
            for (int tier = 0; tier < 2; tier++) {
                float r0 = tier == 0 ? 2 : 26, r1 = tier == 0 ? 24 : 46;
                float h0 = tier == 0 ? 3.2f : 17, h1 = tier == 0 ? 14 : 31;
                float wa = wallR(t), wb = wallR(t2);
                int base = tier == 0 ? 0xFF5B6573 : 0xFF4D5664;
                poly(c, base, onArc(t, wa + r0, h0), onArc(t2, wb + r0, h0), onArc(t2, wb + r1, h1), onArc(t, wa + r1, h1));
                // crowd dots
                for (int k = 0; k < 26; k++) {
                    float u = crowd.nextFloat(), w = crowd.nextFloat();
                    float tt = t + step * u, ww = wallR(tt);
                    float[] q = onArc(tt, ww + r0 + (r1 - r0) * w, h0 + (h1 - h0) * w + 0.6f);
                    project(q[0], q[1], q[2], a);
                    p.setColor(cc[crowd.nextInt(cc.length)]);
                    float s = Math.max(1.2f, a[2] * 0.35f);
                    c.drawRect(a[0] - s, a[1] - s * 1.6f, a[0] + s, a[1], p);
                }
            }
            // roof edge of the upper deck
            poly(c, 0xFF39404A, onArc(t, wallR(t) + 46, 31), onArc(t2, wallR(t2) + 46, 31), onArc(t2, wallR(t2) + 50, 34.5f), onArc(t, wallR(t) + 50, 34.5f));
            // the band between the decks
            poly(c, 0xFF2B323C, onArc(t, wallR(t) + 24, 14), onArc(t2, wallR(t2) + 24, 14), onArc(t2, wallR(t2) + 26, 17), onArc(t, wallR(t) + 26, 17));
        }
        // the wall with a yellow top line
        for (float t = -86; t < 86; t += step) {
            float t2 = t + step, wa = wallR(t), wb = wallR(t2);
            poly(c, 0xFF1F4D3A, onArc(t, wa, 0), onArc(t2, wb, 0), onArc(t2, wb, 3), onArc(t, wa, 3));
            poly(c, 0xFFE6C84A, onArc(t, wa, 3), onArc(t2, wb, 3), onArc(t2, wb, 3.25f), onArc(t, wa, 3.25f));
        }
        // grass with mowing stripes
        float[][] far = new float[0][];
        int n = 0;
        for (float z = -4.2f; z < 125; z += 6f, n++) {
            float z2 = Math.min(125, z + 6f);
            int col = (n % 2 == 0) ? 0xFF3C8A43 : 0xFF46964C;
            poly(c, col, v(-160, 0, z), v(160, 0, z), v(160, 0, z2), v(-160, 0, z2));
        }
        // warning track
        for (float t = -86; t < 86; t += step) {
            float t2 = t + step, wa = wallR(t), wb = wallR(t2);
            poly(c, 0xFFA97A55, onArc(t, wa - 4.5f, 0), onArc(t2, wb - 4.5f, 0), onArc(t2, wb, 0), onArc(t, wa, 0));
        }
        // infield dirt: the arc around the mound, closed at home
        int DIRT = 0xFFB98559;
        {
            int m = 40;
            float[][] pts = new float[m + 2][];
            for (int i = 0; i <= m; i++) {
                float t = -50 + 100f * i / m;
                double q = Math.toRadians(t);
                pts[i] = v((float) (29 * Math.sin(q)), 0, 18.44f + (float) (29 * Math.cos(q)) - 2);
            }
            // close it along the foul lines back to home
            pts[m + 1] = v(0, 0, -1.5f);
            float[][] all = new float[m + 4][];
            all[0] = v(-23.5f, 0, 21.0f);
            System.arraycopy(pts, 0, all, 1, m + 1);
            all[m + 2] = v(23.5f, 0, 21.0f);
            all[m + 3] = v(0, 0, -1.5f);
            poly(c, DIRT, all);
        }
        // infield grass diamond
        poly(c, 0xFF42914A, v(0, 0, 1.9f), v(17.5f, 0, 19.4f), v(0, 0, 36.9f), v(-17.5f, 0, 19.4f));
        // foul territory grass outside the lines near home (cover the dirt outside)
        poly(c, 0xFF3C8A43, v(1.5f, 0, -1.5f), v(26f, 0, 23f), v(60f, 0, 23f), v(60f, 0, -4.2f), v(6f, 0, -4.2f));
        poly(c, 0xFF3C8A43, v(-1.5f, 0, -1.5f), v(-26f, 0, 23f), v(-60f, 0, 23f), v(-60f, 0, -4.2f), v(-6f, 0, -4.2f));
        // dirt circle around home
        circle(c, 0, -0.2f, 4.2f, DIRT);
        // mound
        circle(c, 0, 18.44f, 2.74f, 0xFFC28E60);
        // foul lines
        for (int sgn = -1; sgn <= 1; sgn += 2) {
            float[] e = onArc(sgn * 45, 99, 0);
            poly(c, 0xFFF4F4F0, v(sgn * 0.33f, 0, 0.33f - 0.05f), v(e[0], 0, e[2]), v(e[0] + 0.18f * sgn, 0, e[2] - 0.12f), v(sgn * 0.33f + 0.09f * sgn, 0, 0.33f - 0.12f));
        }
        // bases
        float[][] bases = {v(19.4f, 0, 19.4f), v(0, 0, 38.8f), v(-19.4f, 0, 19.4f)};
        for (float[] bs : bases) poly(c, 0xFFFFFFFF, v(bs[0] - 0.25f, 0.05f, bs[2]), v(bs[0], 0.05f, bs[2] + 0.25f), v(bs[0] + 0.25f, 0.05f, bs[2]), v(bs[0], 0.05f, bs[2] - 0.25f));
        // rubber
        poly(c, 0xFFFFFFFF, v(-0.3f, 0.26f, 18.44f), v(0.3f, 0.26f, 18.44f), v(0.3f, 0.26f, 18.6f), v(-0.3f, 0.26f, 18.6f));
        // batter's boxes and catcher's box (white lines)
        float lw = 0.075f;
        for (int sgn = -1; sgn <= 1; sgn += 2) {
            float x0 = sgn * 0.365f, x1 = sgn * 1.585f, z0 = -1.13f, z1 = 0.7f;
            rectLine(c, Math.min(x0, x1), Math.max(x0, x1), z0, z1, lw);
        }
        // catcher's box side lines
        poly(c, 0xFFF4F4F0, v(-0.56f, 0.002f, -1.13f), v(-0.48f, 0.002f, -1.13f), v(-0.48f, 0.002f, -3.4f), v(-0.56f, 0.002f, -3.4f));
        poly(c, 0xFFF4F4F0, v(0.48f, 0.002f, -1.13f), v(0.56f, 0.002f, -1.13f), v(0.56f, 0.002f, -3.4f), v(0.48f, 0.002f, -3.4f));
        // home plate
        poly(c, 0xFFF7F7F3, v(-0.215f, 0.01f, 0), v(0.215f, 0.01f, 0), v(0.215f, 0.01f, -0.215f), v(0, 0.01f, -0.43f), v(-0.215f, 0.01f, -0.215f));
    }

    void rectLine(Canvas c, float x0, float x1, float z0, float z1, float lw) {
        int L = 0xFFF4F4F0;
        poly(c, L, v(x0, 0.002f, z0), v(x1, 0.002f, z0), v(x1, 0.002f, z0 + lw), v(x0, 0.002f, z0 + lw));
        poly(c, L, v(x0, 0.002f, z1 - lw), v(x1, 0.002f, z1 - lw), v(x1, 0.002f, z1), v(x0, 0.002f, z1));
        poly(c, L, v(x0, 0.002f, z0), v(x0 + lw, 0.002f, z0), v(x0 + lw, 0.002f, z1), v(x0, 0.002f, z1));
        poly(c, L, v(x1 - lw, 0.002f, z0), v(x1, 0.002f, z0), v(x1, 0.002f, z1), v(x1 - lw, 0.002f, z1));
    }

    void circle(Canvas c, float x, float z, float r, int col) {
        int m = 48;
        float[][] pts = new float[m][];
        for (int i = 0; i < m; i++) {
            double q = 2 * Math.PI * i / m;
            pts[i] = v(x + (float) (r * Math.cos(q)), 0, z + (float) (r * Math.sin(q)));
        }
        poly(c, col, pts);
    }

    // ---------------------------------------------------------------- the batted ball (raised camera)

    /** generic fielder spots in metres (x right, z out); no names or numbers */
    static final float[][] SPOT = {{16f, 24f}, {7f, 34f}, {-8f, 33f}, {-17f, 23f}, {-36f, 72f}, {0f, 88f}, {36f, 72f}};

    void ball(Canvas c, float x, float y, float z) {
        project(x, y, z, a);
        float r = Math.max(raised ? H / 80f : 2.4f, 0.037f * a[2] * (raised ? 1.6f : 1f));
        project(x, 0.02f, z, b);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x50000000);
        c.drawOval(b[0] - r * 1.2f, b[1] - r * 0.35f, b[0] + r * 1.2f, b[1] + r * 0.35f, p);
        p.setShader(new RadialGradient(a[0] - r * 0.35f, a[1] - r * 0.35f, r * 1.3f,
                new int[]{0xFFFFFFFF, 0xFFF1F1EC, 0xFFB9B9B2}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(a[0], a[1], r, p);
        p.setShader(null);
        if (raised) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, H / 400f));
            p.setColor(0xCC20242C);
            c.drawCircle(a[0], a[1], r, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    /** the moment of contact: a small burst at the plate */
    void flash(Canvas c, float x, float y, float z) {
        project(x, y, z, a);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(Math.max(3f, H / 200f));
        p.setColor(0xEEFFF3B0);
        float r0 = H / 38f, r1 = H / 13f;
        for (int k = 0; k < 10; k++) {
            double q = Math.PI * 2 * k / 10 + 0.3;
            float rr = k % 2 == 0 ? r1 : r1 * 0.7f;
            c.drawLine(a[0] + (float) Math.cos(q) * r0, a[1] + (float) Math.sin(q) * r0, a[0] + (float) Math.cos(q) * rr, a[1] + (float) Math.sin(q) * rr, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    void trail(Canvas c, float[][] P, int i) {
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        int from = Math.max(0, i - 24);
        for (int j = from; j < i && j + 1 < P.length; j++) {
            project(P[j][0], P[j][1], P[j][2], a);
            project(P[j + 1][0], P[j + 1][1], P[j + 1][2], b);
            float k = (j - from + 1f) / (i - from + 1f);
            p.setColor(((int) (0xD0 * k) << 24) | 0xFFE36B);
            p.setStrokeWidth((1.5f + 3f * k) * H / 540f);
            c.drawLine(a[0], a[1], b[0], b[1], p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    void marker(Canvas c, float x, float z) {
        project(x, 0.02f, z, a);
        project(x + 1.6f, 0.02f, z, b);
        float r = Math.max(5, Math.abs(b[0] - a[0]));
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2.5f, H / 220f));
        p.setColor(0xFFFFE070);
        c.drawOval(a[0] - r, a[1] - r * 0.3f, a[0] + r, a[1] + r * 0.3f, p);
        p.setStyle(Paint.Style.FILL);
    }

    void fielders(Canvas c, BatHit h, float[][] P, int i) {
        if (P.length == 0) return;
        boolean out = h.isOut();
        float[] end = P[P.length - 1];
        int who = -1;
        if (out) {
            float best = 1e9f;
            for (int k = 0; k < SPOT.length; k++) {
                float dx = SPOT[k][0] - end[0], dz = SPOT[k][1] - end[2], d = dx * dx + dz * dz;
                if (d < best) {
                    best = d;
                    who = k;
                }
            }
        }
        for (int k = 0; k < SPOT.length; k++) {
            float x = SPOT[k][0], z = SPOT[k][1];
            if (k == who) {
                float u = Math.min(1f, (i + 6f) / P.length);
                x += (end[0] - x) * u;
                z += (end[2] - z) * u;
            } else if (!out && h.kind != BatHit.FOUL) {
                // the nearest ones drift toward the ball
                float[] q = P[Math.min(P.length - 1, i)];
                float dx = q[0] - x, dz = q[2] - z, d = (float) Math.sqrt(dx * dx + dz * dz);
                if (d < 40) {
                    float m = Math.min(d, i / 30f * 6f) / Math.max(d, 0.01f);
                    x += dx * m * 0.6f;
                    z += dz * m * 0.6f;
                }
            }
            person(c, x, z);
        }
    }

    private final RectF rr = new RectF();

    void person(Canvas c, float x, float z) {
        project(x, 0, z, a);
        project(x, 1.75f, z, b);
        float hgt = Math.max(9f, a[1] - b[1]);
        float w = Math.max(3f, hgt * 0.28f);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x55000000);
        c.drawOval(a[0] - w, a[1] - w * 0.3f, a[0] + w, a[1] + w * 0.3f, p);
        p.setColor(0xFFF2F2EE);
        rr.set(a[0] - w / 2, a[1] - hgt * 0.82f, a[0] + w / 2, a[1]);
        c.drawRoundRect(rr, w / 2, w / 2, p);
        p.setColor(0xFF1E4FA3);
        c.drawCircle(a[0], a[1] - hgt * 0.88f, w * 0.42f, p);
    }
}
