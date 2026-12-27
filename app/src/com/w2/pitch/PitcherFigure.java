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
        float thick;
        int color;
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
        limb(parts, w, HIP_T, KNEE_T, 0.11f, PANTS);
        limb(parts, w, KNEE_T, FOOT_T, 0.09f, PANTS);
        limb(parts, w, HIP_G, KNEE_G, 0.11f, PANTS);
        limb(parts, w, KNEE_G, FOOT_G, 0.09f, PANTS);
        limb(parts, w, SH_T, ELB_T, 0.075f, shirt);
        limb(parts, w, ELB_T, HAND_T, 0.06f, SKIN);
        limb(parts, w, SH_G, ELB_G, 0.075f, shirt);
        limb(parts, w, ELB_G, HAND_G, 0.06f, SKIN);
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
        glove.depth = w[HAND_G][2] - 0.01f;
        parts.add(glove);
        Part hand = new Part();
        hand.kind = 5;
        hand.a = HAND_T;
        hand.depth = w[HAND_T][2] - 0.01f;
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
                    capsule(c, s[p.a], s[p.b], p.thick * s[p.a][2], p.color);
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
                    fill.setShader(null);
                    fill.setColor(SKIN);
                    c.drawCircle(s[HAND_T][0], s[HAND_T][1], 0.05f * s[HAND_T][2], fill);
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

    private static void limb(List<Part> parts, float[][] w, int a, int b, float thick, int color) {
        Part p = new Part();
        p.kind = 0;
        p.a = a;
        p.b = b;
        p.thick = thick;
        p.color = color;
        p.depth = (w[a][2] + w[b][2]) / 2f;
        parts.add(p);
    }

    private void capsule(Canvas c, float[] a, float[] b, float width, int color) {
        width = Math.max(2f, width);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setShader(null);
        line.setColor(shade(color, 0.62f));
        line.setStrokeWidth(width);
        c.drawLine(a[0], a[1], b[0], b[1], line);
        line.setColor(color);
        line.setStrokeWidth(width * 0.72f);
        float o = -width * 0.10f;
        c.drawLine(a[0] + o, a[1] + o, b[0] + o, b[1] + o, line);
        line.setColor(shade(color, 1.25f));
        line.setStrokeWidth(width * 0.26f);
        float o2 = -width * 0.22f;
        c.drawLine(a[0] + o2, a[1] + o2, b[0] + o2, b[1] + o2, line);
    }

    private void drawTorso(Canvas c, float[][] s) {
        Path p = new Path();
        float pad = 0.06f * s[SH_T][2];
        p.moveTo(s[SH_T][0], s[SH_T][1] - pad * 0.3f);
        p.lineTo(s[SH_G][0], s[SH_G][1] - pad * 0.3f);
        p.lineTo(s[HIP_G][0], s[HIP_G][1]);
        p.lineTo(s[HIP_T][0], s[HIP_T][1]);
        p.close();
        float x0 = Math.min(Math.min(s[SH_T][0], s[SH_G][0]), Math.min(s[HIP_T][0], s[HIP_G][0]));
        float x1 = Math.max(Math.max(s[SH_T][0], s[SH_G][0]), Math.max(s[HIP_T][0], s[HIP_G][0]));
        fill.setShader(new LinearGradient(x0, 0, Math.max(x0 + 1, x1), 0,
                new int[]{shade(shirt, 1.2f), shirt, shade(shirt, 0.6f)}, null, Shader.TileMode.CLAMP));
        c.drawPath(p, fill);
        fill.setShader(null);
        // round the shoulders and the belt
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setShader(null);
        line.setColor(shirt);
        line.setStrokeWidth(pad * 2f);
        c.drawLine(s[SH_T][0], s[SH_T][1], s[SH_G][0], s[SH_G][1], line);
        line.setColor(0xFF2A2F37);
        line.setStrokeWidth(Math.max(2f, 0.035f * s[HIP_T][2]));
        c.drawLine(s[HIP_T][0], s[HIP_T][1], s[HIP_G][0], s[HIP_G][1], line);
    }

    private void drawHead(Canvas c, float[][] s, float[][] w) {
        float r = 0.115f * s[HEAD][2];
        float x = s[HEAD][0], y = s[HEAD][1];
        // neck
        float nx = (s[SH_T][0] + s[SH_G][0]) / 2f, ny = (s[SH_T][1] + s[SH_G][1]) / 2f;
        capsule(c, new float[]{nx, ny, 0}, new float[]{x, y + r * 0.6f, 0}, r * 0.8f, SKIN);
        fill.setShader(new RadialGradient(x - r * 0.35f, y - r * 0.35f, r * 1.4f,
                new int[]{shade(SKIN, 1.18f), SKIN, shade(SKIN, 0.62f)}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, fill);
        fill.setShader(null);
        // cap in the shirt colour (no face, no name, no logo)
        fill.setColor(shade(shirt, 0.85f));
        c.drawArc(x - r * 1.02f, y - r * 1.05f, x + r * 1.02f, y + r * 0.6f, 180, 180, true, fill);
        fill.setColor(shade(shirt, 0.6f));
        c.drawOval(x - r * 0.9f, y - r * 0.32f, x + r * 0.9f, y + r * 0.02f, fill);
    }

    private void drawGlove(Canvas c, float[] h) {
        float r = 0.10f * h[2];
        fill.setShader(new RadialGradient(h[0] - r * 0.3f, h[1] - r * 0.3f, r * 1.4f,
                new int[]{shade(GLOVE, 1.3f), GLOVE, shade(GLOVE, 0.55f)}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawOval(h[0] - r, h[1] - r * 1.1f, h[0] + r, h[1] + r * 0.9f, fill);
        fill.setShader(null);
    }

    private void foot(Canvas c, float[] f) {
        float r = 0.07f * f[2];
        fill.setShader(null);
        fill.setColor(SHOE);
        c.drawOval(f[0] - r * 1.3f, f[1] - r * 0.7f, f[0] + r * 1.3f, f[1] + r * 0.5f, fill);
    }
}
