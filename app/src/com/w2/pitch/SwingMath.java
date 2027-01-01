package com.w2.pitch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.3.0 swing practice: the maths only (no Android), so it can be tried on a computer.
 *
 * A swing is a list of body points over time, from on-device pose detection: nose, shoulders,
 * elbows, wrists, hips, knees, ankles (13 points), plus the bat tip when the bat colour is seen.
 * Points are in "picture height" units (x already multiplied by width / height), so a step
 * left is as long as a step down.
 *
 * Finding the swing in a recording (own swing or a reference video):
 *  1. hands = the middle of the two wrists; hand speed is measured in torso lengths per second,
 *     so it does not matter how big the batter is in the picture.
 *  2. edit cuts: when the whole upper body jumps more than a body could move in one frame,
 *     the video was cut there; each piece is looked at on its own.
 *  3. contact = the moment the hands are fastest (in the piece where they are fastest).
 *  4. start = going back from contact, the last moment the hands were (almost) still.
 *  5. end = after contact, when the hands have slowed down again (or 0.8 s later).
 * Both start and contact can be moved by hand by one frame at a time afterwards.
 */
final class SwingMath {
    private SwingMath() {
    }

    static final int NOSE = 0, LSH = 1, RSH = 2, LEL = 3, REL = 4, LWR = 5, RWR = 6,
            LHIP = 7, RHIP = 8, LKN = 9, RKN = 10, LAN = 11, RAN = 12, JOINTS = 13;
    /** ML Kit / MediaPipe landmark numbers of the 13 points above */
    static final int[] LANDMARK = {0, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28};
    /** lines of the stick figure */
    static final int[][] BONES = {{LSH, RSH}, {LHIP, RHIP}, {LSH, LHIP}, {RSH, RHIP}, {LSH, LEL}, {LEL, LWR},
            {RSH, REL}, {REL, RWR}, {LHIP, LKN}, {LKN, LAN}, {RHIP, RKN}, {RKN, RAN}};
    /** 1.4.31: the bones drawn: shoulders, elbows, wrists and hips only (knees and ankles left out, so it reads simply) */
    static final int[][] DRAW_BONES = {{LSH, RSH}, {LHIP, RHIP}, {LSH, LHIP}, {RSH, RHIP}, {LSH, LEL}, {LEL, LWR},
            {RSH, REL}, {REL, RWR}};

    /**
     * 1.4.31, drawing only (never used for judging): is the bat tip at frame f sure enough to draw? Not when it
     * is missing, too near or too far from the hands for a bat, behind the shoulders or head (where it gets lost),
     * or a lone blip with no tip near it in the frames either side. L = torso length.
     */
    static boolean batSure(Swing s, int f, float L) {
        if (f < 0 || f >= s.n() || Float.isNaN(L) || L <= 0) return false;
        float tx = s.tip[f][0], ty = s.tip[f][1];
        if (Float.isNaN(tx) || Float.isNaN(ty)) return false;
        float hx = handX(s, f), hy = handY(s, f);
        if (Float.isNaN(hx)) return false;
        float d = (float) Math.hypot(tx - hx, ty - hy);
        if (d < 0.45f * L || d > 2.6f * L) return false;
        float[] sh = shoulderMid(s, f);
        if (!Float.isNaN(sh[0]) && Math.hypot(tx - sh[0], ty - sh[1]) < 0.45f * L) return false;
        float nx = x(s, f, NOSE), ny = y(s, f, NOSE);
        if (!Float.isNaN(nx) && Math.hypot(tx - nx, ty - ny) < 0.45f * L) return false;
        for (int g = f - 1; g <= f + 1; g += 2) {
            if (g < 0 || g >= s.n()) continue;
            float gx = s.tip[g][0], gy = s.tip[g][1];
            if (!Float.isNaN(gx) && Math.hypot(gx - tx, gy - ty) < 2.5f * L) return true;
        }
        return false;
    }

    /** a grown child's or adult's torso (shoulders to hips), used to turn picture lengths into cm */
    static final float TORSO_CM = 48f;

    /** One recorded swing (own or from a reference video). */
    static final class Swing {
        float[] t = new float[0];          // seconds
        float[][] p = new float[0][];      // per frame: 26 numbers (x, y of 13 points), NaN = not seen
        float[][] tip = new float[0][];    // per frame: bat tip x, y or NaN
        int start = -1, contact = -1, end = -1;
        int autoStart = -1, autoContact = -1;
        boolean rhb = true;      // the batter in the recording
        boolean side;            // 1.4.30: filmed from the side (chest seen), false = 45° front diagonal
        boolean ref;             // a reference video
        boolean best;
        long when;               // System.currentTimeMillis
        float fps;
        String note = "";
        /** 1.4.7: small camera pictures of this swing (same times as t; null = none). Kept in memory only, never saved. */
        android.graphics.Bitmap[] vid;
        /** 1.4.9: what tee batting or rhythm batting said about this swing (memory only) */
        String drill;
        /** 1.4.29: the zone (top, bottom), the bat's measured height and the tee target row when it was judged (memory only; -1 = no target) */
        float zt = Float.NaN, zb = Float.NaN, hitQ = Float.NaN;
        int teeRow = -1;
        float vidAspect = Float.NaN;

        int n() {
            return t.length;
        }
    }

    /** What the three checks came to. */
    static final class Result {
        float headCm = Float.NaN;   // how far the head moved sideways, start to contact
        float lead = Float.NaN;     // seconds the hips started turning before the hands went
        float angle = Float.NaN;    // degrees: + = going up, - = going down, through contact
        boolean angleFromBat;       // false = from the hands (no bat seen)
        float swingTime = Float.NaN; // start to contact, seconds
        float shoulderRatio = Float.NaN; // shoulder width / torso at start: tells the camera angle
        float peak;                  // hand speed at contact, torso lengths per second
        // 1.4.24: where the numbers came from, only so the replay can draw them (the numbers are the same)
        float hipT = Float.NaN, handT = Float.NaN; // when the hips started turning, when the hands got going
        int pathA = -1, pathB = -1;                // the frames the path angle was measured between
    }

    // ------------------------------------------------------------------ small helpers

    static float x(Swing s, int f, int j) {
        return s.p[f][j * 2];
    }

    static float y(Swing s, int f, int j) {
        return s.p[f][j * 2 + 1];
    }

    static float mid(float a, float b) {
        if (Float.isNaN(a)) return b;
        if (Float.isNaN(b)) return a;
        return (a + b) / 2;
    }

    /** the middle of the two wrists (or the one seen) */
    static float handX(Swing s, int f) {
        return mid(x(s, f, LWR), x(s, f, RWR));
    }

    static float handY(Swing s, int f) {
        return mid(y(s, f, LWR), y(s, f, RWR));
    }

    static float[] hipMid(Swing s, int f) {
        return new float[]{mid(x(s, f, LHIP), x(s, f, RHIP)), mid(y(s, f, LHIP), y(s, f, RHIP))};
    }

    static float[] shoulderMid(Swing s, int f) {
        return new float[]{mid(x(s, f, LSH), x(s, f, RSH)), mid(y(s, f, LSH), y(s, f, RSH))};
    }

    private static float median(float[] a) {
        float[] b = new float[a.length];
        int n = 0;
        for (float v : a) if (!Float.isNaN(v)) b[n++] = v;
        if (n == 0) return Float.NaN;
        Arrays.sort(b, 0, n);
        return n % 2 == 1 ? b[n / 2] : (b[n / 2 - 1] + b[n / 2]) / 2;
    }

    private static float percentile(float[] a, int from, int to, float q) {
        float[] b = new float[Math.max(0, to - from)];
        int n = 0;
        for (int i = from; i < to; i++) if (!Float.isNaN(a[i])) b[n++] = a[i];
        if (n == 0) return 0;
        Arrays.sort(b, 0, n);
        return b[Math.min(n - 1, Math.max(0, Math.round(q * (n - 1))))];
    }

    /** torso length (shoulder middle to hip middle), the middle value over the frames */
    static float torso(Swing s, int from, int to) {
        float[] a = new float[Math.max(0, to - from)];
        for (int f = from; f < to; f++) {
            float[] sh = shoulderMid(s, f), hp = hipMid(s, f);
            a[f - from] = (float) Math.hypot(sh[0] - hp[0], sh[1] - hp[1]);
        }
        float m = median(a);
        return Float.isNaN(m) || m < 1e-4f ? Float.NaN : m;
    }

    /** Fills short gaps (up to 4 frames) of a point by drawing a straight line between the frames around it. */
    static void fillGaps(Swing s) {
        int n = s.n();
        int k = s.p.length == 0 ? 0 : s.p[0].length;
        for (int c = 0; c < k; c++) fillColumn(s.p, c, n);
        for (int c = 0; c < 2 && n > 0; c++) fillColumn(s.tip, c, n);
    }

    private static void fillColumn(float[][] a, int c, int n) {
        int i = 0;
        while (i < n) {
            if (!Float.isNaN(a[i][c])) {
                i++;
                continue;
            }
            int j = i;
            while (j < n && Float.isNaN(a[j][c])) j++;
            if (i > 0 && j < n && j - i <= 4) {
                float v0 = a[i - 1][c], v1 = a[j][c];
                for (int f = i; f < j; f++) a[f][c] = v0 + (v1 - v0) * (f - i + 1) / (j - i + 1);
            }
            i = j;
        }
    }

    // ------------------------------------------------------------------ finding the swing

    /** frames where the video was cut (the upper body jumps further than it can move in one frame) */
    static boolean[] cuts(Swing s, float L) {
        int n = s.n();
        boolean[] cut = new boolean[n];
        int[] js = {LSH, RSH, LHIP, RHIP};
        for (int f = 1; f < n; f++) {
            float sum = 0;
            int c = 0;
            for (int j : js) {
                float dx = x(s, f, j) - x(s, f - 1, j), dy = y(s, f, j) - y(s, f - 1, j);
                if (Float.isNaN(dx) || Float.isNaN(dy)) continue;
                sum += Math.hypot(dx, dy);
                c++;
            }
            if (c >= 2 && sum / c > 0.45f * L) cut[f] = true;
            // the body size changing a lot from one frame to the next is a cut too (a zoom or a new shot)
            if (f >= 1) {
                float a = torsoAt(s, f), b = torsoAt(s, f - 1);
                if (!Float.isNaN(a) && !Float.isNaN(b) && (a > b * 1.3f || b > a * 1.3f)) cut[f] = true;
            }
        }
        return cut;
    }

    private static float torsoAt(Swing s, int f) {
        float[] sh = shoulderMid(s, f), hp = hipMid(s, f);
        return (float) Math.hypot(sh[0] - hp[0], sh[1] - hp[1]);
    }

    /** hand speed in torso lengths per second, lightly smoothed; NaN where it cannot be told */
    static float[] handSpeed(Swing s, float L, boolean[] cut) {
        int n = s.n();
        float[] v = new float[n];
        Arrays.fill(v, Float.NaN);
        for (int f = 1; f < n - 1; f++) {
            if (cut[f] || cut[f + 1]) continue; // a jump in the picture is not a fast hand
            float dt = s.t[f + 1] - s.t[f - 1];
            if (dt <= 0) continue;
            float dx = handX(s, f + 1) - handX(s, f - 1), dy = handY(s, f + 1) - handY(s, f - 1);
            if (Float.isNaN(dx) || Float.isNaN(dy)) continue;
            v[f] = (float) Math.hypot(dx, dy) / dt / L;
        }
        // a small middle-of-three smoothing takes out single wrong wrist points
        float[] o = v.clone();
        for (int f = 1; f < n - 1; f++) {
            float a = v[f - 1], b = v[f], c = v[f + 1];
            if (Float.isNaN(a) || Float.isNaN(b) || Float.isNaN(c)) continue;
            o[f] = Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
        }
        return o;
    }

    /**
     * Finds start, contact and end in the recording and keeps them as the automatic ones.
     * Returns false if no swing could be found (nobody seen, or the hands never moved fast).
     */
    static boolean find(Swing s) {
        int n = s.n();
        if (n < 6) return false;
        float L = torso(s, 0, n);
        if (Float.isNaN(L)) return false;
        boolean[] cut = cuts(s, L);
        float[] v = handSpeed(s, L, cut);
        // a speed only counts when the frame next to it is fast too: one wrong wrist point
        // (a blurred frame) makes a single-frame spike, a real swing never does
        float[] kept = new float[n];
        for (int i = 0; i < n; i++) {
            float a = i > 0 ? Math.min(v[i - 1], v[i]) : Float.NaN, b = i < n - 1 ? Math.min(v[i], v[i + 1]) : Float.NaN;
            kept[i] = Float.isNaN(a) ? b : Float.isNaN(b) ? a : Math.max(a, b);
        }
        // the piece of video (between cuts) where the hands are fastest
        int best = -1;
        float peak = 0;
        int segFrom = 0;
        int bestFrom = 0, bestTo = n;
        for (int f = 0; f <= n; f++) {
            if (f == n || (f > 0 && cut[f])) {
                for (int i = segFrom + 1; i < f - 1; i++) {
                    if (!Float.isNaN(kept[i]) && kept[i] > peak) {
                        peak = kept[i];
                        best = i;
                        bestFrom = segFrom;
                        bestTo = f;
                    }
                }
                segFrom = f;
            }
        }
        if (best < 0 || peak < 2.5f) return false; // hands never moved like a swing (1.4.7: 3 -> 2.5, a child's slow swing)
        float base = percentile(v, bestFrom, bestTo, 0.2f);
        float fps = estFps(s);
        // start: back from contact to the last (almost) still moment
        float still = base + 0.07f * (peak - base);
        int maxBack = Math.max(2, Math.round(1.5f * fps));
        int start = -1;
        for (int i = best - 1; i > bestFrom && best - i <= maxBack; i--) {
            if (Float.isNaN(v[i])) continue;
            if (v[i] < still && (i - 1 <= bestFrom || Float.isNaN(v[i - 1]) || v[i - 1] < still)) {
                start = i;
                break;
            }
        }
        if (start < 0) start = Math.max(bestFrom, best - Math.round(0.5f * fps));
        // end: after contact, hands slowed down again
        float slow = base + 0.15f * (peak - base);
        int maxFwd = Math.max(2, Math.round(0.8f * fps));
        int end = Math.min(bestTo - 1, best + maxFwd);
        for (int i = best + 2; i < bestTo && i - best <= maxFwd; i++) {
            if (!Float.isNaN(v[i]) && v[i] < slow) {
                end = i;
                break;
            }
        }
        s.start = s.autoStart = start;
        s.contact = s.autoContact = best;
        s.end = Math.max(best, end);
        return true;
    }

    /**
     * 1.4.7: when {@link #find} sees no clear swing shape, the swing is still kept: the moment the hands were
     * fastest is taken as the contact, with the 0.5 s before it and the 0.4 s after it. Before, such a swing
     * was dropped and nothing happened on the screen.
     */
    static boolean findLoose(Swing s) {
        int n = s.n();
        if (n < 4) return false;
        float L = torso(s, 0, n);
        if (Float.isNaN(L) || L <= 0) L = 0.3f;
        float[] v = handSpeed(s, L, new boolean[n]);
        int best = -1;
        float peak = 0;
        for (int i = 0; i < n; i++) if (!Float.isNaN(v[i]) && v[i] > peak) {
            peak = v[i];
            best = i;
        }
        if (best < 0) best = n / 2;
        int start = best, end = best;
        while (start > 0 && s.t[best] - s.t[start - 1] <= 0.5f) start--;
        while (end < n - 1 && s.t[end + 1] - s.t[best] <= 0.4f) end++;
        s.start = s.autoStart = start;
        s.contact = s.autoContact = best;
        s.end = end;
        return true;
    }

    static float estFps(Swing s) {
        int n = s.n();
        if (n < 2) return 30;
        float d = (s.t[n - 1] - s.t[0]) / (n - 1);
        return d > 0 ? 1 / d : 30;
    }

    /** Keeps only the frames around the swing (a little before the start, a little after the end). */
    static Swing trim(Swing s, float beforeS, float afterS) {
        int a = s.start, b = s.end;
        while (a > 0 && s.t[s.start] - s.t[a - 1] <= beforeS) a--;
        while (b < s.n() - 1 && s.t[b + 1] - s.t[s.end] <= afterS) b++;
        // never across an edit cut
        float L = torso(s, 0, s.n());
        if (!Float.isNaN(L)) {
            boolean[] cut = cuts(s, L);
            for (int f = s.start; f > a; f--) if (cut[f]) {
                a = f;
                break;
            }
            for (int f = s.end + 1; f <= b; f++) if (cut[f]) {
                b = f - 1;
                break;
            }
        }
        Swing o = copyMeta(s);
        int m = b - a + 1;
        o.t = new float[m];
        o.p = new float[m][];
        o.tip = new float[m][];
        for (int i = 0; i < m; i++) {
            o.t[i] = s.t[a + i];
            o.p[i] = s.p[a + i].clone();
            o.tip[i] = s.tip[a + i].clone();
        }
        o.start = s.start - a;
        o.contact = s.contact - a;
        o.end = s.end - a;
        o.autoStart = s.autoStart - a;
        o.autoContact = s.autoContact - a;
        return o;
    }

    static Swing copyMeta(Swing s) {
        Swing o = new Swing();
        o.rhb = s.rhb;
        o.side = s.side;
        o.ref = s.ref;
        o.best = s.best;
        o.when = s.when;
        o.fps = s.fps;
        o.note = s.note;
        return o;
    }

    // ------------------------------------------------------------------ the three checks

    static Result measure(Swing s) {
        Result r = new Result();
        int n = s.n();
        if (s.start < 0 || s.contact <= s.start || s.contact >= n) return r;
        float L = torso(s, 0, n);
        if (Float.isNaN(L)) return r;
        boolean[] cut = cuts(s, L);
        float[] v = handSpeed(s, L, cut);
        r.peak = Float.isNaN(v[s.contact]) ? 0 : v[s.contact];
        r.swingTime = s.t[s.contact] - s.t[s.start];
        // head: furthest sideways from where it was at the start, until contact
        float h0 = x(s, s.start, NOSE), hm = 0;
        if (!Float.isNaN(h0)) {
            for (int f = s.start; f <= s.contact; f++) {
                float h = x(s, f, NOSE);
                if (!Float.isNaN(h)) hm = Math.max(hm, Math.abs(h - h0));
            }
            r.headCm = hm / L * TORSO_CM;
        }
        // hips before hands: when the hip line starts to change (it turns), against when the hands get going
        int from = Math.max(0, s.start - 2);
        float w0 = 0;
        int wn = 0;
        for (int f = from; f <= s.start; f++) {
            float w = Math.abs(x(s, f, LHIP) - x(s, f, RHIP));
            if (!Float.isNaN(w)) {
                w0 += w;
                wn++;
            }
        }
        int hipF = -1;
        if (wn > 0) {
            w0 /= wn;
            float need = Math.max(0.12f * L, 0.15f * w0);
            for (int f = s.start; f <= s.contact; f++) {
                float w = Math.abs(x(s, f, LHIP) - x(s, f, RHIP));
                if (!Float.isNaN(w) && Math.abs(w - w0) > need) {
                    hipF = f;
                    break;
                }
            }
        }
        float pk = Float.isNaN(v[s.contact]) ? 0 : v[s.contact];
        int handF = -1;
        for (int f = s.start; f <= s.contact; f++) {
            if (!Float.isNaN(v[f]) && v[f] > 0.35f * pk) {
                handF = f;
                break;
            }
        }
        if (hipF >= 0 && handF >= 0) r.lead = s.t[handF] - s.t[hipF];
        if (hipF >= 0) r.hipT = s.t[hipF];
        if (handF >= 0) r.handT = s.t[handF];
        // path through contact: the bat tip if it was seen, else the hands
        int a = Math.max(s.start, s.contact - 3);
        float[] bat = pathAngle(s, a, s.contact, true);
        if (bat != null) {
            r.angle = bat[0];
            r.angleFromBat = true;
            r.pathA = (int) bat[1];
            r.pathB = (int) bat[2];
        } else {
            // no bat: the hands just through contact (before it they are still coming down from the shoulder)
            float[] hand = pathAngle(s, Math.max(s.start, s.contact - 1), Math.min(s.n() - 1, s.contact + 1), false);
            if (hand != null) {
                r.angle = hand[0];
                r.pathA = (int) hand[1];
                r.pathB = (int) hand[2];
            }
        }
        // camera angle: how wide the shoulders look against the torso, at the start
        float sw = Math.abs(x(s, s.start, LSH) - x(s, s.start, RSH));
        if (!Float.isNaN(sw)) r.shoulderRatio = sw / L;
        return r;
    }

    private static float[] pathAngle(Swing s, int a, int b, boolean bat) {
        int fa = -1, fb = -1;
        for (int f = a; f <= b; f++) {
            float px = bat ? s.tip[f][0] : handX(s, f);
            if (Float.isNaN(px)) continue;
            if (fa < 0) fa = f;
            fb = f;
        }
        if (fa < 0 || fb - fa < 1) return null;
        float dx = bat ? s.tip[fb][0] - s.tip[fa][0] : handX(s, fb) - handX(s, fa);
        float dy = bat ? s.tip[fb][1] - s.tip[fa][1] : handY(s, fb) - handY(s, fa);
        if (Math.hypot(dx, dy) < 1e-4) return null;
        return new float[]{(float) Math.toDegrees(Math.atan2(-dy, Math.abs(dx))), fa, fb};
    }

    // ------------------------------------------------------------------ playing two swings together

    /**
     * The time in swing s that goes with time tm of the main swing m, so that both starts and both
     * contacts line up (the part between them is stretched or squeezed).
     */
    static float syncTime(Swing m, float tm, Swing s) {
        float ms = m.t[m.start], mc = m.t[m.contact];
        float ss = s.t[s.start], sc = s.t[s.contact];
        if (tm <= ms) return ss + (tm - ms);
        if (tm >= mc) return sc + (tm - mc);
        float k = mc - ms <= 0 ? 1 : (sc - ss) / (mc - ms);
        return ss + (tm - ms) * k;
    }

    /** Points of swing s at time tt (straight line between frames); 26 numbers, NaN where not seen. */
    static float[] at(Swing s, float tt, float[] tipOut) {
        int n = s.n();
        float[] o = new float[JOINTS * 2];
        if (n == 0) {
            Arrays.fill(o, Float.NaN);
            return o;
        }
        int i = 0;
        while (i < n - 2 && s.t[i + 1] < tt) i++;
        float a;
        if (n == 1) a = 0;
        else {
            float d = s.t[i + 1] - s.t[i];
            a = d <= 0 ? 0 : (tt - s.t[i]) / d;
            a = Math.max(0, Math.min(1, a));
        }
        int j = Math.min(n - 1, i + 1);
        for (int c = 0; c < o.length; c++) o[c] = s.p[i][c] + (s.p[j][c] - s.p[i][c]) * a;
        if (tipOut != null) {
            tipOut[0] = s.tip[i][0] + (s.tip[j][0] - s.tip[i][0]) * a;
            tipOut[1] = s.tip[i][1] + (s.tip[j][1] - s.tip[i][1]) * a;
        }
        return o;
    }

    /**
     * Where to put swing s on the screen so it is the same size as the main swing and stands in
     * the same place: hip middle at the start goes to (0, 0), one torso length = 1, mirrored when
     * mirror is true (a left-handed batter compared with a right-handed one).
     */
    static float[] frameOf(Swing s) {
        float L = torso(s, 0, s.n());
        float[] h = hipMid(s, Math.max(0, s.start));
        return new float[]{h[0], h[1], Float.isNaN(L) ? 0.2f : L};
    }

    // ------------------------------------------------------------------ the live camera

    /**
     * Watches the live pose points and hands back a swing once one has happened.
     * A swing = the hands moving fast (about 4.5 torso lengths per second or more); the recording is
     * cut from 2 seconds before that to 0.8 seconds after, and then find() picks start and contact.
     */
    static final class Catcher {
        private final List<float[]> pts = new ArrayList<float[]>();
        private final List<float[]> tips = new ArrayList<float[]>();
        private final List<Float> ts = new ArrayList<Float>();
        private float trigAt = Float.NaN, lastSwingEnd = -99;
        /** 1.4.7: false = the points are only kept (for '방금 것 보기'); a swing is not looked for by itself */
        boolean autoOn = true;
        float trigger = 3.6f; // 1.3.0: a slow practice swing (child) still counts (1.4.7: 4.5 -> 3.6)
        /** 1.4.28: how many fast pictures in a row make a swing (easy: 1, with a lower trigger) */
        int minRun = 2;
        float lastSpeed;
        boolean bodySeen;

        private int fastRun;
        private float peak;
        /** 1.3.3: why the last movement did or did not count, for the status line */
        volatile String note;
        volatile long noteAtMs;

        private void note(String n) {
            note = n;
            noteAtMs = android.os.SystemClock.elapsedRealtime();
        }

        /** how far the hands went over the last 0.3 s, in trunk lengths */
        private float travelled(float t) {
            int n = ts.size(), a = n - 1;
            while (a > 0 && t - ts.get(a - 1) <= 0.3f) a--;
            if (a >= n - 1) return 0;
            Swing s = snapshot(a, n);
            float L = torso(s, 0, s.n());
            if (Float.isNaN(L) || L <= 0) return 0;
            float x0 = Float.NaN, y0 = Float.NaN, best = 0;
            for (int f = 0; f < s.n(); f++) {
                float x = handX(s, f), y = handY(s, f);
                if (Float.isNaN(x) || Float.isNaN(y)) continue;
                if (Float.isNaN(x0)) {
                    x0 = x;
                    y0 = y;
                } else {
                    best = Math.max(best, (float) Math.hypot(x - x0, y - y0));
                }
            }
            return best / L;
        }

        void clear() {
            fastRun = 0;
            peak = 0;
            pts.clear();
            tips.clear();
            ts.clear();
            trigAt = Float.NaN;
        }

        /** t in seconds; p = 26 numbers; tip = bat tip or null. Returns a swing when one is complete. */
        Swing add(float t, float[] p, float[] tip, boolean rhb) {
            ts.add(t);
            pts.add(p.clone());
            tips.add(tip == null ? new float[]{Float.NaN, Float.NaN} : tip.clone());
            while (!ts.isEmpty() && t - ts.get(0) > 4.5f) {
                ts.remove(0);
                pts.remove(0);
                tips.remove(0);
            }
            int n = ts.size();
            bodySeen = !Float.isNaN(p[LSH * 2]) && !Float.isNaN(p[LHIP * 2]) && (!Float.isNaN(p[LWR * 2]) || !Float.isNaN(p[RWR * 2]));
            lastSpeed = 0;
            if (n >= 3) {
                Swing s = snapshot(Math.max(0, n - 30), n);
                float L = torso(s, 0, s.n());
                int f = s.n() - 2;
                if (!Float.isNaN(L) && f >= 1) {
                    // 1.4.28: a blurred picture often loses the wrists in the middle of a swing; then the
                    // pictures just before and after it are used, so a real swing is not missed
                    int b = f + 1, a = f - 1;
                    if (Float.isNaN(handX(s, b))) b = f;
                    while (a >= 0 && f - a <= 3 && Float.isNaN(handX(s, a))) a--;
                    if (a >= 0 && a < b && f - a <= 3) {
                        float dt = s.t[b] - s.t[a];
                        float dx = handX(s, b) - handX(s, a), dy = handY(s, b) - handY(s, a);
                        if (dt > 0 && !Float.isNaN(dx) && !Float.isNaN(dy)) lastSpeed = (float) Math.hypot(dx, dy) / dt / L;
                    }
                }
            }
            if (!autoOn && Float.isNaN(trigAt)) {
                fastRun = 0; // 1.4.7: only kept for '방금 것 보기' (someone near the place, not picked up as the batter)
                return null;
            }
            if (Float.isNaN(trigAt)) {
                // 1.3.3: a plain-words note on the last movement that was not counted
                if (lastSpeed < 0.3f * trigger) {
                    if (peak >= 0.5f * trigger && peak < trigger) note("손이 덜 빨랐어요 (스윙으로 안 셌어요)");
                    peak = 0;
                } else {
                    peak = Math.max(peak, lastSpeed);
                }
                if (lastSpeed > trigger && t - lastSwingEnd <= 1.2f) note("방금 스윙 바로 뒤라 안 셌어요");
                // 1.3.2: a jump of the points (a sleeve or the shirt read as a wrist for one picture)
                // is not a swing: the hands must be fast on two pictures in a row and must really
                // have travelled (at least 0.6 of the body's trunk length in the last 0.3 s).
                fastRun = lastSpeed > trigger ? fastRun + 1 : 0;
                if (fastRun >= minRun && t - lastSwingEnd > 1.2f) {
                    if (travelled(t) >= 0.5f) {
                        trigAt = t;
                        peak = 0;
                    } else {
                        note("손이 짧게 움직였어요 (스윙으로 안 셌어요)");
                    }
                }
                return null;
            }
            if (t - trigAt < 0.8f) return null;
            // cut out the recording around it and look for the swing in it
            int a = 0;
            while (a < n - 1 && ts.get(a) < trigAt - 2.0f) a++;
            Swing s = snapshot(a, n);
            s.rhb = rhb;
            trigAt = Float.NaN;
            lastSwingEnd = t;
            fillGaps(s);
            if (!find(s)) {
                // 1.4.7: kept anyway, around the fastest moment of the hands, so the swing can still be seen
                if (!findLoose(s)) {
                    note("빠른 움직임은 있었지만 스윙 모양을 못 찾았어요");
                    return null;
                }
                s.note = "loose";
            }
            note("스윙 잡았어요");
            Swing o = trim(s, 0.4f, 0.4f);
            o.fps = estFps(o);
            return o;
        }

        /** 1.4.7: '방금 것 보기': the last 2.5 s as a swing, found the usual way or around the fastest moment */
        Swing lastSeconds(boolean rhb) {
            int n = ts.size();
            if (n < 4) return null;
            float t = ts.get(n - 1);
            int a = 0;
            while (a < n - 1 && ts.get(a) < t - 2.5f) a++;
            Swing s = snapshot(a, n);
            s.rhb = rhb;
            fillGaps(s);
            if (!find(s) && !findLoose(s)) return null;
            trigAt = Float.NaN;
            lastSwingEnd = t;
            Swing o = trim(s, 0.4f, 0.4f);
            o.fps = estFps(o);
            return o;
        }

        private Swing snapshot(int a, int b) {
            Swing s = new Swing();
            int m = b - a;
            s.t = new float[m];
            s.p = new float[m][];
            s.tip = new float[m][];
            for (int i = 0; i < m; i++) {
                s.t[i] = ts.get(a + i);
                s.p[i] = pts.get(a + i);
                s.tip[i] = tips.get(a + i);
            }
            return s;
        }
    }

    // ------------------------------------------------------------------ saving (plain text, one swing per line)

    static String toLine(Swing s) {
        StringBuilder b = new StringBuilder();
        b.append(s.when).append(';').append(s.side ? "s" : "").append(s.rhb ? 1 : 0).append(';').append(s.ref ? 1 : 0).append(';').append(s.best ? 1 : 0)
                .append(';').append(s.start).append(';').append(s.contact).append(';').append(s.end)
                .append(';').append(s.autoStart).append(';').append(s.autoContact).append(';').append(s.fps).append(';');
        for (int f = 0; f < s.n(); f++) {
            if (f > 0) b.append('|');
            b.append(num(s.t[f]));
            for (float v : s.p[f]) b.append(',').append(num(v));
            b.append(',').append(num(s.tip[f][0])).append(',').append(num(s.tip[f][1]));
        }
        return b.toString();
    }

    private static String num(float v) {
        if (Float.isNaN(v)) return "n";
        return String.valueOf(Math.round(v * 10000) / 10000f);
    }

    static Swing fromLine(String line) {
        try {
            String[] h = line.split(";", 11);
            Swing s = new Swing();
            s.when = Long.parseLong(h[0]);
            s.rhb = h[1].endsWith("1");
            s.side = h[1].startsWith("s"); // 1.4.30 (older lines have no mark: 45°)
            s.ref = "1".equals(h[2]);
            s.best = "1".equals(h[3]);
            s.start = Integer.parseInt(h[4]);
            s.contact = Integer.parseInt(h[5]);
            s.end = Integer.parseInt(h[6]);
            s.autoStart = Integer.parseInt(h[7]);
            s.autoContact = Integer.parseInt(h[8]);
            s.fps = Float.parseFloat(h[9]);
            String[] fr = h[10].split("\\|");
            int n = fr.length;
            s.t = new float[n];
            s.p = new float[n][];
            s.tip = new float[n][];
            for (int f = 0; f < n; f++) {
                String[] v = fr[f].split(",");
                s.t[f] = val(v[0]);
                s.p[f] = new float[JOINTS * 2];
                for (int c = 0; c < JOINTS * 2; c++) s.p[f][c] = val(v[1 + c]);
                s.tip[f] = new float[]{val(v[1 + JOINTS * 2]), val(v[2 + JOINTS * 2])};
            }
            if (s.contact < 0 || s.contact >= n || s.start < 0 || s.start >= s.contact) return null;
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    private static float val(String v) {
        return "n".equals(v) ? Float.NaN : Float.parseFloat(v);
    }
}
