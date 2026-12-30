package com.w2.pitch;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 1.0.0: a plain pitcher with no face and no name, drawn with round shaded limbs so it looks
 * solid. It throws in five steps (set, leg up, stride, release, follow through), right- or
 * left-handed, overhand, three-quarter or sidearm, in the chosen shirt colour.
 */
final class PitcherFigure {

    interface Projector {
        /** world point to screen: out[0]=x, out[1]=y, out[2]=pixels per metre at that distance */
        void project(float x, float y, float z, float[] out);
    }

    static final int OVER = 0, THREE = 1, SIDE = 2;
    static final String[] FORM_NAMES = {"오버핸드", "스리쿼터", "사이드암"};
    static final int[] COLORS = {0xFF2F6FDE, 0xFFD64545, 0xFF2E9E5B, 0xFF3A3F47};
    static final String[] COLOR_NAMES = {"파랑", "빨강", "초록", "검정"};

    /** where the rubber is, and how high the mound */
    static final float RUBBER_Z = 18.44f, MOUND = 0.25f;
    /** seconds from the first move to the release, and to the end */
    static final float WINDUP = 1.70f;
    static final float[] KEYS = {0f, 0.35f, 0.62f, 0.80f, 1.0f};
    static final float RELEASE_AT = 0.80f;

    boolean rightHanded = true;
    int form = OVER;
    int shirt = COLORS[0];

    // joints
    static final int FOOT_T = 0, FOOT_G = 1, KNEE_T = 2, KNEE_G = 3, HIP_T = 4, HIP_G = 5, SH_T = 6, SH_G = 7,
            HEAD = 8, ELB_T = 9, ELB_G = 10, HAND_T = 11, HAND_G = 12, N = 13;

    /** poses[key][joint] = {X toward the throwing side, Y up, Z toward the plate}, from the rubber */
    private final float[][][] poses = new float[5][N][];

    PitcherFigure() {
        setPoses();
    }

    void setForm(int f) {
        form = Math.max(0, Math.min(2, f));
        setPoses();
    }

    private static float[] v(float x, float y, float z) {
        return new float[]{x, y, z};
    }

    private void setPoses() {
        float[][] set = poses[0];
        set[FOOT_T] = v(0.15f, 0, 0);
        set[FOOT_G] = v(-0.18f, 0, 0.05f);
        set[KNEE_T] = v(0.13f, 0.48f, 0.03f);
        set[KNEE_G] = v(-0.15f, 0.48f, 0.07f);
        set[HIP_T] = v(0.12f, 0.92f, 0);
        set[HIP_G] = v(-0.12f, 0.92f, 0);
        set[SH_T] = v(0.20f, 1.45f, 0);
        set[SH_G] = v(-0.20f, 1.45f, 0);
        set[HEAD] = v(0, 1.66f, 0.01f);
        set[ELB_T] = v(0.24f, 1.18f, 0.10f);
        set[ELB_G] = v(-0.24f, 1.18f, 0.10f);
        set[HAND_T] = v(0.04f, 1.22f, 0.20f);
        set[HAND_G] = v(-0.04f, 1.22f, 0.20f);

        float[][] lift = poses[1];
        lift[FOOT_T] = v(0.12f, 0, 0);
        lift[FOOT_G] = v(-0.06f, 0.52f, 0.02f);
        lift[KNEE_T] = v(0.11f, 0.47f, 0.04f);
        lift[KNEE_G] = v(-0.04f, 0.95f, 0.18f);
        lift[HIP_T] = v(0.08f, 0.92f, -0.08f);
        lift[HIP_G] = v(-0.08f, 0.93f, 0.08f);
        lift[SH_T] = v(0.07f, 1.45f, -0.18f);
        lift[SH_G] = v(-0.07f, 1.45f, 0.18f);
        lift[HEAD] = v(0, 1.66f, 0.02f);
        lift[ELB_T] = v(0.16f, 1.20f, 0.02f);
        lift[ELB_G] = v(-0.14f, 1.20f, 0.22f);
        lift[HAND_T] = v(0.02f, 1.26f, 0.12f);
        lift[HAND_G] = v(-0.02f, 1.26f, 0.14f);

        float[][] stride = poses[2];
        stride[FOOT_T] = v(0.18f, 0, 0);
        stride[FOOT_G] = v(-0.10f, 0, 0.85f);
        stride[KNEE_T] = v(0.15f, 0.42f, 0.0f);
        stride[KNEE_G] = v(-0.10f, 0.45f, 0.70f);
        stride[HIP_T] = v(0.10f, 0.82f, 0.22f);
        stride[HIP_G] = v(-0.12f, 0.84f, 0.42f);
        stride[SH_T] = v(0.16f, 1.38f, 0.12f);
        stride[SH_G] = v(-0.12f, 1.38f, 0.52f);
        stride[HEAD] = v(-0.02f, 1.58f, 0.40f);
        stride[ELB_T] = v(0.45f, 1.40f, 0.02f);
        stride[ELB_G] = v(-0.20f, 1.40f, 0.80f);
        stride[HAND_T] = v(0.52f, 1.66f, -0.22f);
        stride[HAND_G] = v(-0.14f, 1.36f, 1.00f);

        float[][] rel = poses[3];
        rel[FOOT_T] = v(0.20f, 0.05f, 0.0f);
        rel[FOOT_G] = v(-0.10f, 0, 0.90f);
        rel[KNEE_T] = v(0.16f, 0.42f, 0.28f);
        rel[KNEE_G] = v(-0.10f, 0.48f, 0.85f);
        rel[HIP_T] = v(0.12f, 0.84f, 0.55f);
        rel[HIP_G] = v(-0.12f, 0.83f, 0.62f);
        rel[SH_T] = v(0.19f, 1.32f, 0.78f);
        rel[SH_G] = v(-0.20f, 1.28f, 0.76f);
        rel[HEAD] = v(0.0f, 1.48f, 0.88f);
        rel[ELB_G] = v(-0.30f, 1.14f, 0.70f);
        rel[HAND_G] = v(-0.14f, 1.20f, 0.86f);
        if (form == OVER) {
            rel[ELB_T] = v(0.24f, 1.62f, 0.86f);
            rel[HAND_T] = v(0.14f, 1.88f, 1.06f);
        } else if (form == THREE) {
            rel[ELB_T] = v(0.42f, 1.48f, 0.86f);
            rel[HAND_T] = v(0.56f, 1.70f, 1.06f);
        } else {
            rel[ELB_T] = v(0.52f, 1.30f, 0.86f);
            rel[HAND_T] = v(0.86f, 1.32f, 1.06f);
        }

        float[][] fol = poses[4];
        fol[FOOT_T] = v(0.24f, 0.45f, -0.18f);
        fol[FOOT_G] = v(-0.10f, 0, 0.90f);
        fol[KNEE_T] = v(0.20f, 0.62f, 0.35f);
        fol[KNEE_G] = v(-0.10f, 0.45f, 0.88f);
        fol[HIP_T] = v(0.10f, 0.82f, 0.66f);
        fol[HIP_G] = v(-0.14f, 0.80f, 0.70f);
        fol[SH_T] = v(0.08f, 1.20f, 0.95f);
        fol[SH_G] = v(-0.26f, 1.18f, 0.86f);
        fol[HEAD] = v(-0.06f, 1.34f, 1.02f);
        fol[ELB_T] = v(-0.04f, 1.00f, 1.08f);
        fol[ELB_G] = v(-0.34f, 1.08f, 0.62f);
        fol[HAND_T] = v(-0.26f, 0.76f, 1.02f);
        fol[HAND_G] = v(-0.30f, 1.06f, 0.74f);
    }

    /** Joint positions in the world at a point of the delivery (0..1 of WINDUP; below 0 = standing set). */
    float[][] world(float k) {
        k = Math.max(0f, Math.min(1f, k));
        int seg = 0;
        while (seg < KEYS.length - 2 && k > KEYS[seg + 1]) seg++;
        float a = (k - KEYS[seg]) / (KEYS[seg + 1] - KEYS[seg]);
        a = a * a * (3 - 2 * a);
        float[][] out = new float[N][3];
        float side = rightHanded ? -1f : 1f; // a right-hander's throwing arm is on the left as seen from the plate
        for (int j = 0; j < N; j++) {
            float[] p = poses[seg][j], q = poses[seg + 1][j];
            float x = p[0] + (q[0] - p[0]) * a, y = p[1] + (q[1] - p[1]) * a, z = p[2] + (q[2] - p[2]) * a;
            out[j][0] = x * side;
            out[j][1] = y + MOUND;
            out[j][2] = RUBBER_Z - z;
        }
        return out;
    }

    /** the throwing hand at the release, in the world */
    float[] releasePoint() {
        return world(RELEASE_AT)[HAND_T];
    }

    // ---------------------------------------------------------------- drawing

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] tmp = new float[3];

    private static final int PANTS = 0xFFE4E7EB, SHOE = 0xFF20242A, SKIN = 0xFFDDB089, GLOVE = 0xFF7A4522;

    private static int shade(int c, float f) {
        int r = Math.min(255, Math.round(((c >> 16) & 255) * f));
        int g = Math.min(255, Math.round(((c >> 8) & 255) * f));
        int b = Math.min(255, Math.round((c & 255) * f));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static final class Part {
        float depth;
        int kind; // 0 limb, 1 torso, 2 head, 3 ball, 4 glove, 5 hand
        int a, b;
        float thick, thickB;
        int color;
        boolean sock;
    }

    /**
     * Draws the pitcher. k: point of the delivery (0..1); boost: extra size around the feet so he
     * is easier to see on a TV; ballInHand: draw the ball in the throwing hand.
     * screenOut (12 floats or more) gets the screen point of the throwing hand: [0],[1].
     */
    void draw(Canvas c, Projector pr, float k, float boost, boolean ballInHand, float[] handOut) {
        float[][] w = world(k);
        float[][] s = new float[N][3];
        // the anchor: the middle between the feet on the ground
        pr.project((w[FOOT_T][0] + w[FOOT_G][0]) / 2f, MOUND, RUBBER_Z, tmp);
        float ax = tmp[0], ay = tmp[1];
        for (int j = 0; j < N; j++) {
            pr.project(w[j][0], w[j][1], w[j][2], tmp);
            s[j][0] = ax + (tmp[0] - ax) * boost;
            s[j][1] = ay + (tmp[1] - ay) * boost;
            s[j][2] = tmp[2] * boost;
        }
        if (handOut != null) {
            handOut[0] = s[HAND_T][0];
            handOut[1] = s[HAND_T][1];
        }
        // shadow under him
        fill.setShader(null);
        fill.setColor(0x55000000);
        float ppm = s[FOOT_T][2];
        c.drawOval(ax - 0.55f * ppm, ay - 0.10f * ppm, ax + 0.55f * ppm, ay + 0.10f * ppm, fill);

        List<Part> parts = new ArrayList<Part>();
        // 1.1.2: tapered limbs: thigh, calf (with the sock), upper arm (sleeve), forearm
        limb(parts, w, HIP_T, KNEE_T, 0.19f, 0.125f, PANTS, false);
        limb(parts, w, KNEE_T, FOOT_T, 0.125f, 0.08f, PANTS, true);
        limb(parts, w, HIP_G, KNEE_G, 0.19f, 0.125f, PANTS, false);
        limb(parts, w, KNEE_G, FOOT_G, 0.125f, 0.08f, PANTS, true);
        limb(parts, w, SH_T, ELB_T, 0.115f, 0.088f, shirt, false);
        limb(parts, w, ELB_T, HAND_T, 0.082f, 0.06f, SKIN, false);
        limb(parts, w, SH_G, ELB_G, 0.115f, 0.088f, shirt, false);
        limb(parts, w, ELB_G, HAND_G, 0.082f, 0.06f, SKIN, false);
        Part torso = new Part();
        torso.kind = 1;
        torso.depth = (w[SH_T][2] + w[SH_G][2] + w[HIP_T][2] + w[HIP_G][2]) / 4f;
        parts.add(torso);
        Part head = new Part();
        head.kind = 2;
        head.depth = w[HEAD][2];
        parts.add(head);
        Part glove = new Part();
        glove.kind = 4;
        glove.a = HAND_G;
        glove.depth = Math.min(w[HAND_G][2], w[ELB_G][2]) - 0.02f;
        parts.add(glove);
        Part hand = new Part();
        hand.kind = 5;
        hand.a = HAND_T;
        hand.depth = Math.min(w[HAND_T][2], w[ELB_T][2]) - 0.02f;
        parts.add(hand);
        // farthest first
        Collections.sort(parts, new Comparator<Part>() {
            @Override
            public int compare(Part p, Part q) {
                return Float.compare(q.depth, p.depth);
            }
        });
        for (Part p : parts) {
            switch (p.kind) {
                case 0:
                    taper(c, s[p.a], s[p.b], p.thick * s[p.a][2] / 2f, p.thickB * s[p.b][2] / 2f, p.color);
                    if (p.sock) {
                        // the sock from the lower calf down, in the shirt colour
                        float[] m = {s[p.a][0] + (s[p.b][0] - s[p.a][0]) * 0.68f, s[p.a][1] + (s[p.b][1] - s[p.a][1]) * 0.68f,
                                s[p.a][2] + (s[p.b][2] - s[p.a][2]) * 0.68f};
                        float rm = (p.thick + (p.thickB - p.thick) * 0.68f) * m[2] / 2f;
                        taper(c, m, s[p.b], rm * 1.02f, p.thickB * s[p.b][2] / 2f * 1.02f, shade(shirt, 0.8f));
                    }
                    break;
                case 1:
                    drawTorso(c, s);
                    break;
                case 2:
                    drawHead(c, s, w);
                    break;
                case 4:
                    drawGlove(c, s[HAND_G]);
                    break;
                case 5:
                    ball(c, s[HAND_T][0], s[HAND_T][1], 0.048f * s[HAND_T][2], SKIN);
                    if (ballInHand) {
                        fill.setColor(0xFFFFFFFF);
                        c.drawCircle(s[HAND_T][0], s[HAND_T][1] - 0.02f * s[HAND_T][2], Math.max(2f, 0.04f * s[HAND_T][2]), fill);
                    }
                    break;
                default:
                    break;
            }
        }
        // feet (always on top of the ground)
        foot(c, s[FOOT_T]);
        foot(c, s[FOOT_G]);
    }

    private static void limb(List<Part> parts, float[][] w, int a, int b, float thick, float thickB, int color, boolean sock) {
        Part p = new Part();
        p.kind = 0;
        p.a = a;
        p.b = b;
        p.thick = thick;
        p.thickB = thickB;
        p.color = color;
        p.sock = sock;
        p.depth = (w[a][2] + w[b][2]) / 2f;
        parts.add(p);
    }

    /**
     * A rounded limb that gets thinner from a (radius ra) to b (radius rb), shaded across like a
     * cylinder lit from the upper left.
     */
    private void taper(Canvas c, float[] a, float[] b, float ra, float rb, int color) {
        ra = Math.max(1.2f, ra);
        rb = Math.max(1.2f, rb);
        float dx = b[0] - a[0], dy = b[1] - a[1], d = (float) Math.sqrt(dx * dx + dy * dy);
        float nx, ny;
        if (d < 0.5f) {
            nx = 1;
            ny = 0;
        } else {
            nx = -dy / d;
            ny = dx / d;
        }
        // the lit side faces up and left
        if (nx + ny > 0) {
            nx = -nx;
            ny = -ny;
        }
        float r = Math.max(ra, rb), mx = (a[0] + b[0]) / 2f, my = (a[1] + b[1]) / 2f;
        fill.setShader(new LinearGradient(mx + nx * r, my + ny * r, mx - nx * r, my - ny * r,
                new int[]{shade(color, 1.22f), shade(color, 1.05f), color, shade(color, 0.62f)},
                new float[]{0f, 0.3f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        fill.setStyle(Paint.Style.FILL);
        if (d >= 0.5f) {
            Path p = new Path();
            p.moveTo(a[0] + nx * ra, a[1] + ny * ra);
            p.lineTo(b[0] + nx * rb, b[1] + ny * rb);
            p.lineTo(b[0] - nx * rb, b[1] - ny * rb);
            p.lineTo(a[0] - nx * ra, a[1] - ny * ra);
            p.close();
            c.drawPath(p, fill);
        }
        c.drawCircle(a[0], a[1], ra, fill);
        c.drawCircle(b[0], b[1], rb, fill);
        fill.setShader(null);
    }

    /** a shaded round thing (hand, joint) */
    private void ball(Canvas c, float x, float y, float r, int color) {
        r = Math.max(1.5f, r);
        fill.setShader(new RadialGradient(x - r * 0.35f, y - r * 0.4f, r * 1.4f,
                new int[]{shade(color, 1.2f), color, shade(color, 0.6f)}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, fill);
        fill.setShader(null);
    }

    private void drawTorso(Canvas c, float[][] s) {
        float sc = (s[SH_T][2] + s[SH_G][2]) / 2f;
        // shoulder points pushed out a little (the shoulder joints sit inside the body)
        float sx = s[SH_G][0] - s[SH_T][0], sy = s[SH_G][1] - s[SH_T][1];
        float sl = Math.max(1f, (float) Math.sqrt(sx * sx + sy * sy));
        float ux = sx / sl, uy = sy / sl;
        float out = 0.05f * sc;
        float tX = s[SH_T][0] - ux * out, tY = s[SH_T][1] - uy * out;
        float gX = s[SH_G][0] + ux * out, gY = s[SH_G][1] + uy * out;
        // the belt is a little above the hip joints
        float bT0 = s[SH_T][0] + (s[HIP_T][0] - s[SH_T][0]) * 0.86f, bT1 = s[SH_T][1] + (s[HIP_T][1] - s[SH_T][1]) * 0.86f;
        float bG0 = s[SH_G][0] + (s[HIP_G][0] - s[SH_G][0]) * 0.86f, bG1 = s[SH_G][1] + (s[HIP_G][1] - s[SH_G][1]) * 0.86f;
        // waist: a bit narrower than the shoulders
        float wT0 = s[SH_T][0] + (s[HIP_T][0] - s[SH_T][0]) * 0.6f + ux * 0.02f * sc, wT1 = s[SH_T][1] + (s[HIP_T][1] - s[SH_T][1]) * 0.6f;
        float wG0 = s[SH_G][0] + (s[HIP_G][0] - s[SH_G][0]) * 0.6f - ux * 0.02f * sc, wG1 = s[SH_G][1] + (s[HIP_G][1] - s[SH_G][1]) * 0.6f;
        float top = 0.045f * sc;
        Path p = new Path();
        p.moveTo(tX, tY + top * 0.3f);
        p.quadTo(tX + (s[SH_T][0] - tX) * 0.2f, tY - top, s[SH_T][0] + ux * 0.06f * sc, s[SH_T][1] + uy * 0.06f * sc - top);
        p.quadTo((s[SH_T][0] + s[SH_G][0]) / 2f, (s[SH_T][1] + s[SH_G][1]) / 2f - top * 0.6f,
                s[SH_G][0] - ux * 0.06f * sc, s[SH_G][1] - uy * 0.06f * sc - top);
        p.quadTo(gX + (s[SH_G][0] - gX) * 0.2f, gY - top, gX, gY + top * 0.3f);
        p.quadTo(gX, (gY + wG1) / 2f, wG0, wG1);
        p.quadTo(bG0 + ux * 0.01f * sc, (wG1 + bG1) / 2f, bG0, bG1);
        p.lineTo(bT0, bT1);
        p.quadTo(bT0 - ux * 0.01f * sc, (wT1 + bT1) / 2f, wT0, wT1);
        p.quadTo(tX, (tY + wT1) / 2f, tX, tY + top * 0.3f);
        p.close();
        float x0 = Math.min(tX, gX), x1 = Math.max(tX, gX);
        fill.setShader(new LinearGradient(x0, 0, Math.max(x0 + 1, x1), 0,
                new int[]{shade(shirt, 1.25f), shade(shirt, 1.05f), shirt, shade(shirt, 0.6f)}, new float[]{0f, 0.3f, 0.65f, 1f},
                Shader.TileMode.CLAMP));
        c.drawPath(p, fill);
        // pants from the belt down over the hips
        Path h = new Path();
        float hp = 0.085f * sc;
        h.moveTo(bT0 - ux * 0.005f * sc, bT1);
        h.lineTo(bG0 + ux * 0.005f * sc, bG1);
        h.quadTo(s[HIP_G][0] + ux * hp * 0.4f, (bG1 + s[HIP_G][1]) / 2f, s[HIP_G][0] + ux * hp * 0.2f, s[HIP_G][1] + hp * 0.5f);
        h.lineTo(s[HIP_T][0] - ux * hp * 0.2f, s[HIP_T][1] + hp * 0.5f);
        h.quadTo(s[HIP_T][0] - ux * hp * 0.4f, (bT1 + s[HIP_T][1]) / 2f, bT0 - ux * 0.005f * sc, bT1);
        h.close();
        fill.setShader(new LinearGradient(x0, 0, Math.max(x0 + 1, x1), 0,
                new int[]{shade(PANTS, 1.1f), PANTS, shade(PANTS, 0.7f)}, null, Shader.TileMode.CLAMP));
        c.drawPath(h, fill);
        fill.setShader(null);
        // the belt
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setShader(null);
        line.setColor(0xFF22262C);
        line.setStrokeWidth(Math.max(2f, 0.035f * sc));
        c.drawLine(bT0, bT1, bG0, bG1, line);
        // a soft line down the middle of the shirt (the buttons), no number or logo
        line.setColor(shade(shirt, 0.8f));
        line.setStrokeWidth(Math.max(1f, 0.008f * sc));
        float nx = (s[SH_T][0] + s[SH_G][0]) / 2f, ny = (s[SH_T][1] + s[SH_G][1]) / 2f;
        c.drawLine(nx, ny + 0.04f * sc, (bT0 + bG0) / 2f, (bT1 + bG1) / 2f, line);
    }

    private void drawHead(Canvas c, float[][] s, float[][] w) {
        float r = 0.115f * s[HEAD][2];
        float x = s[HEAD][0], y = s[HEAD][1];
        // neck: from the middle of the shoulders up under the jaw
        float nx = (s[SH_T][0] + s[SH_G][0]) / 2f, ny = (s[SH_T][1] + s[SH_G][1]) / 2f;
        taper(c, new float[]{nx, ny - r * 0.2f, 0}, new float[]{x, y + r * 0.75f, 0}, r * 0.52f, r * 0.42f, shade(SKIN, 0.9f));
        // ears
        fill.setShader(null);
        fill.setColor(shade(SKIN, 0.8f));
        c.drawOval(x - r * 1.02f, y - r * 0.05f, x - r * 0.8f, y + r * 0.35f, fill);
        c.drawOval(x + r * 0.8f, y - r * 0.05f, x + r * 1.02f, y + r * 0.35f, fill);
        // head: a little taller than wide, the jaw narrower
        Path hd = new Path();
        hd.moveTo(x - r * 0.88f, y - r * 0.2f);
        hd.quadTo(x - r * 0.95f, y + r * 0.7f, x, y + r * 1.08f);
        hd.quadTo(x + r * 0.95f, y + r * 0.7f, x + r * 0.88f, y - r * 0.2f);
        hd.quadTo(x + r * 0.9f, y - r * 1.05f, x, y - r * 1.05f);
        hd.quadTo(x - r * 0.9f, y - r * 1.05f, x - r * 0.88f, y - r * 0.2f);
        hd.close();
        fill.setShader(new RadialGradient(x - r * 0.3f, y - r * 0.1f, r * 1.5f,
                new int[]{shade(SKIN, 1.15f), SKIN, shade(SKIN, 0.6f)}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(hd, fill);
        // the shade of the brim on the face
        fill.setShader(new LinearGradient(0, y - r * 0.25f, 0, y + r * 0.25f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(x - r, y - r * 0.25f, x + r, y + r * 0.25f, fill);
        fill.setShader(null);
        // cap in the shirt colour (no face, no name, no logo): the crown, then the brim toward us
        int cap = shade(shirt, 0.8f);
        fill.setShader(new RadialGradient(x - r * 0.35f, y - r * 0.8f, r * 1.6f,
                new int[]{shade(cap, 1.25f), cap, shade(cap, 0.55f)}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawArc(x - r * 0.98f, y - r * 1.12f, x + r * 0.98f, y + r * 0.42f, 180, 180, true, fill);
        fill.setShader(null);
        fill.setColor(shade(cap, 0.5f));
        c.drawOval(x - r * 0.95f, y - r * 0.4f, x + r * 0.95f, y - r * 0.02f, fill);
        fill.setColor(shade(cap, 0.75f));
        c.drawOval(x - r * 0.9f, y - r * 0.4f, x + r * 0.9f, y - r * 0.12f, fill);
        // the button on top
        fill.setColor(shade(cap, 1.2f));
        c.drawCircle(x, y - r * 1.1f, Math.max(1f, r * 0.08f), fill);
    }

    private void drawGlove(Canvas c, float[] h) {
        float r = 0.10f * h[2];
        // the mitt: a rounded shape a little taller than wide, with a darker pocket and lacing
        Path g = new Path();
        g.moveTo(h[0] - r * 0.85f, h[1] + r * 0.7f);
        g.quadTo(h[0] - r * 1.15f, h[1] - r * 0.4f, h[0] - r * 0.6f, h[1] - r * 1.05f);
        g.quadTo(h[0], h[1] - r * 1.35f, h[0] + r * 0.6f, h[1] - r * 1.05f);
        g.quadTo(h[0] + r * 1.15f, h[1] - r * 0.4f, h[0] + r * 0.85f, h[1] + r * 0.7f);
        g.quadTo(h[0], h[1] + r * 1.05f, h[0] - r * 0.85f, h[1] + r * 0.7f);
        g.close();
        fill.setShader(new RadialGradient(h[0] - r * 0.3f, h[1] - r * 0.4f, r * 1.5f,
                new int[]{shade(GLOVE, 1.35f), GLOVE, shade(GLOVE, 0.55f)}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(g, fill);
        fill.setShader(null);
        fill.setColor(shade(GLOVE, 0.7f));
        c.drawOval(h[0] - r * 0.45f, h[1] - r * 0.5f, h[0] + r * 0.45f, h[1] + r * 0.35f, fill);
        line.setStyle(Paint.Style.STROKE);
        line.setShader(null);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setColor(shade(GLOVE, 0.45f));
        line.setStrokeWidth(Math.max(1f, r * 0.07f));
        for (int i = -1; i <= 1; i++) c.drawLine(h[0] + i * r * 0.35f, h[1] - r * 1.1f, h[0] + i * r * 0.3f, h[1] - r * 0.6f, line);
    }

    private void foot(Canvas c, float[] f) {
        float r = 0.07f * f[2];
        fill.setShader(new LinearGradient(0, f[1] - r * 0.8f, 0, f[1] + r * 0.5f, shade(SHOE, 2.2f), SHOE, Shader.TileMode.CLAMP));
        c.drawOval(f[0] - r * 1.25f, f[1] - r * 0.8f, f[0] + r * 1.25f, f[1] + r * 0.5f, fill);
        fill.setShader(null);
        fill.setColor(0xFFE9ECEF);
        c.drawOval(f[0] - r * 1.15f, f[1] + r * 0.15f, f[0] + r * 1.15f, f[1] + r * 0.5f, fill);
    }
}
