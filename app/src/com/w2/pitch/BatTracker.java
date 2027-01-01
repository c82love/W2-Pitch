package com.w2.pitch;

import android.media.Image;

import java.nio.ByteBuffer;

/**
 * 1.0.0 batting: finds the bright tape on the bat tip by its colour in each camera frame.
 * Runs on the camera thread. All positions are 0..1 of the camera's own picture (buffer u, v).
 *
 * The colour is picked by tapping the tape on the screen. A spot of that colour that does not
 * move for a long time (a cone, a shirt on a chair) is left out until it moves.
 */
final class BatTracker {
    static final int GW = 32, GH = 24, CELLS = GW * GH;
    /** a cell that matches without a break this long is left out (stays out until 0.5 s without a match) */
    static final long STATIC_NS = 8_000_000_000L, UNMASK_NS = 500_000_000L;
    /** 1.4.31: with moveOnly, a spot of the colour that stays still this long is left out (a yellow floor) */
    static final long QUICK_STATIC_NS = 1_500_000_000L;

    // target colour (U-128, V-128) and brightness
    private volatile float tu, tv, ty;
    private volatile boolean hasColor;
    // tap waiting for the next frame to take the colour
    private volatile float pickU = -1, pickV = -1;
    private volatile boolean picked;

    // result of the last frame
    volatile boolean found;
    volatile float u, v;
    volatile int strength;
    volatile float luma;
    /** 1.0.2: the whole bat is one colour. Then u, v is the end of the coloured patch farthest from the anchor (the batter's body), grip the nearest end. */
    volatile boolean wholeBat;
    volatile float anchorU = 0.5f, anchorV = 0.5f;
    /**
     * 1.3.2: when nearR > 0 only colour within nearR (a share of the picture's long side) of
     * (nearU, nearV) counts, so a shirt or a cushion of the same colour elsewhere is left out.
     */
    volatile float nearU = 0.5f, nearV = 0.5f, nearR = -1f;
    /**
     * 1.3.4: the cells that are a person (from PoseHelper's mask, nanoTime when made). While it is
     * fresh, colour on the person (a shirt, trousers) is not taken for the bat.
     */
    volatile boolean[] personCell;
    volatile long personAt;
    /**
     * 1.4.31: only moving colour is the bat. A still patch is left out after QUICK_STATIC_NS, unless it is
     * joined to the batter's hands (handU, handV, fresh by handAt): a bat held still in the stance stays.
     */
    volatile boolean moveOnly;
    volatile float handU = -1, handV = -1, handR = 0.07f;
    volatile long handAt;
    volatile float gripU, gripV;
    volatile boolean gripFound;
    /** 32 x 24 average brightness, for the TV lag test */
    final float[] cellLuma = new float[CELLS];

    private final int[] count = new int[CELLS];
    private final float[] sumX = new float[CELLS], sumY = new float[CELLS];
    private final long[] matchSince = new long[CELLS], lastMatch = new long[CELLS];
    private final boolean[] masked = new boolean[CELLS];
    /** 1.4.31: matching cells joined to the hands, and the cells left out this frame (masked and not held) */
    private final boolean[] held = new boolean[CELLS], out = new boolean[CELLS];
    private final int[] hstack = new int[CELLS];
    private final float[] lumaSum = new float[CELLS];
    private final int[] lumaN = new int[CELLS];
    private float prevU = -1, prevV = -1;
    private long prevTs;

    private byte[] yb, ub, vb;

    boolean hasColor() {
        return hasColor;
    }

    float[] color() {
        return new float[]{ty, tu, tv};
    }

    void setColor(float y, float u0, float v0) {
        ty = y;
        tu = u0;
        tv = v0;
        hasColor = Math.sqrt(u0 * u0 + v0 * v0) >= 10;
        clearMask();
    }

    /** Take the colour at this picture point on the next frame. */
    void pick(float u0, float v0) {
        pickU = u0;
        pickV = v0;
        picked = true;
    }

    void clearMask() {
        for (int i = 0; i < CELLS; i++) {
            masked[i] = false;
            matchSince[i] = 0;
        }
    }

    private static byte[] grab(ByteBuffer b, byte[] arr) {
        b.rewind();
        int n = b.remaining();
        if (arr == null || arr.length < n) arr = new byte[n];
        b.get(arr, 0, n);
        return arr;
    }

    /** Returns true if a new colour was taken from a tap on this frame. */
    boolean process(Image img, long ts) {
        Image.Plane[] pl = img.getPlanes();
        int w = img.getWidth(), h = img.getHeight();
        yb = grab(pl[0].getBuffer(), yb);
        ub = grab(pl[1].getBuffer(), ub);
        vb = grab(pl[2].getBuffer(), vb);
        int yrs = pl[0].getRowStride(), yps = pl[0].getPixelStride();
        int urs = pl[1].getRowStride(), ups = pl[1].getPixelStride();
        int vrs = pl[2].getRowStride(), vps = pl[2].getPixelStride();

        boolean took = false;
        if (picked) {
            picked = false;
            took = takeColor(w, h, yrs, yps, urs, ups, vrs, vps);
        }

        for (int i = 0; i < CELLS; i++) {
            count[i] = 0;
            sumX[i] = 0;
            sumY[i] = 0;
            lumaSum[i] = 0;
            lumaN[i] = 0;
        }
        float cu = tu, cv = tv;
        float tc2 = cu * cu + cv * cv;
        float minC = Math.max(14f, 0.35f * (float) Math.sqrt(tc2));
        float minC2 = minC * minC;
        boolean col = hasColor;
        long total = 0;
        int nl = 0;
        for (int y = 0; y < h; y += 2) {
            int cy = y * GH / h;
            int yrow = y * yrs, urow = (y >> 1) * urs, vrow = (y >> 1) * vrs;
            for (int x = 0; x < w; x += 2) {
                int Y = yb[yrow + x * yps] & 255;
                int cell = cy * GW + x * GW / w;
                if ((x & 6) == 0 && (y & 6) == 0) {
                    lumaSum[cell] += Y;
                    lumaN[cell]++;
                    total += Y;
                    nl++;
                }
                if (!col || Y < 40) continue;
                int du = (ub[urow + (x >> 1) * ups] & 255) - 128;
                int dv = (vb[vrow + (x >> 1) * vps] & 255) - 128;
                float c2 = du * du + dv * dv;
                if (c2 < minC2) continue;
                float dot = du * cu + dv * cv;
                if (dot <= 0 || dot * dot < 0.82f * c2 * tc2) continue; // within about 25 degrees of hue
                count[cell]++;
                sumX[cell] += x;
                sumY[cell] += y;
            }
        }
        luma = nl > 0 ? total / (float) nl : 0;
        for (int i = 0; i < CELLS; i++) cellLuma[i] = lumaN[i] > 0 ? lumaSum[i] / lumaN[i] : 0;

        if (!col) {
            found = false;
            return took;
        }
        // leave out spots that never move
        // (the quick rule only while the hands are seen, so a bat held still is kept by markHeld)
        boolean handsSeen = handV >= 0 && handAt != 0 && System.nanoTime() - handAt < 300_000_000L;
        long still = moveOnly && handsSeen ? QUICK_STATIC_NS : STATIC_NS;
        for (int i = 0; i < CELLS; i++) {
            if (count[i] >= 2) {
                if (matchSince[i] == 0) matchSince[i] = ts;
                lastMatch[i] = ts;
                if (ts - matchSince[i] > still) masked[i] = true;
            } else if (lastMatch[i] != 0 && ts - lastMatch[i] > UNMASK_NS) {
                matchSince[i] = 0;
                masked[i] = false;
            }
        }
        // 1.4.31: before the person and distance filters, so the bat's grip over the hands still counts
        markHeld(w, h);
        float nr = nearR;
        if (nr > 0) {
            float nx = nearU * w, ny = nearV * h, rr = nr * Math.max(w, h);
            rr *= rr;
            for (int i = 0; i < CELLS; i++) {
                if (count[i] == 0) continue;
                float ccx = (i % GW + 0.5f) * w / GW - nx, ccy = (i / GW + 0.5f) * h / GH - ny;
                if (ccx * ccx + ccy * ccy > rr) count[i] = 0;
            }
        }
        boolean[] pc = personCell;
        if (pc != null && personAt != 0 && System.nanoTime() - personAt < 250_000_000L) {
            for (int i = 0; i < CELLS && i < pc.length; i++) if (pc[i]) count[i] = 0;
        }
        if (wholeBat) {
            wholeBatResult(w, h, ts);
            return took;
        }
        int best = -1, bestScore = 0, near = -1, nearScore = 0;
        boolean havePrev = prevU >= 0 && ts - prevTs < 150_000_000L;
        for (int cy = 0; cy < GH; cy++) {
            for (int cx = 0; cx < GW; cx++) {
                int i = cy * GW + cx;
                if (count[i] == 0 || out[i]) continue;
                int s = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = cy + dy;
                    if (yy < 0 || yy >= GH) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = cx + dx;
                        if (xx < 0 || xx >= GW) continue;
                        int j = yy * GW + xx;
                        if (!out[j]) s += count[j];
                    }
                }
                if (s > bestScore) {
                    bestScore = s;
                    best = i;
                }
                if (havePrev) {
                    float ddx = (cx + 0.5f) / GW - prevU, ddy = (cy + 0.5f) / GH - prevV;
                    if (ddx * ddx + ddy * ddy < 0.2f * 0.2f && s > nearScore) {
                        nearScore = s;
                        near = i;
                    }
                }
            }
        }
        if (near >= 0 && nearScore * 2 >= bestScore) {
            best = near;
            bestScore = nearScore;
        }
        if (best < 0 || bestScore < 3) {
            found = false;
            strength = 0;
            return took;
        }
        int bx = best % GW, by = best / GW;
        float sx = 0, sy = 0;
        int n = 0;
        for (int dy = -1; dy <= 1; dy++) {
            int yy = by + dy;
            if (yy < 0 || yy >= GH) continue;
            for (int dx = -1; dx <= 1; dx++) {
                int xx = bx + dx;
                if (xx < 0 || xx >= GW) continue;
                int j = yy * GW + xx;
                if (out[j]) continue;
                sx += sumX[j];
                sy += sumY[j];
                n += count[j];
            }
        }
        u = sx / n / w;
        v = sy / n / h;
        strength = n;
        found = true;
        prevU = u;
        prevV = v;
        prevTs = ts;
        return took;
    }

    /**
     * 1.4.31: held = matching cells that touch the hands (and the cells joined to them), so a bat held
     * still is never left out as "not moving". out = the cells left out this frame.
     */
    private void markHeld(int w, int h) {
        java.util.Arrays.fill(held, false);
        float hu = handU, hv = handV;
        boolean fresh = moveOnly && hu >= 0 && handAt != 0 && System.nanoTime() - handAt < 300_000_000L;
        if (fresh) {
            float rr = handR * Math.max(w, h);
            rr *= rr;
            float hx = hu * w, hy = hv * h;
            // never further from the hands than the bat search reaches (about a bat's length)
            float nr = nearR, lim = nr > 0 ? nr * Math.max(w, h) : 1e9f;
            float lx = nearU * w, ly = nearV * h;
            lim *= lim;
            int sp = 0;
            for (int i = 0; i < CELLS; i++) {
                if (count[i] == 0) continue;
                float dx = (i % GW + 0.5f) * w / GW - hx, dy = (i / GW + 0.5f) * h / GH - hy;
                if (dx * dx + dy * dy <= rr) {
                    held[i] = true;
                    hstack[sp++] = i;
                }
            }
            while (sp > 0) {
                int i = hstack[--sp];
                int cx = i % GW, cy = i / GW;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = cy + dy;
                    if (yy < 0 || yy >= GH) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = cx + dx;
                        if (xx < 0 || xx >= GW) continue;
                        int j = yy * GW + xx;
                        if (held[j] || count[j] == 0) continue;
                        float ex = (xx + 0.5f) * w / GW - lx, ey = (yy + 0.5f) * h / GH - ly;
                        if (ex * ex + ey * ey <= lim) {
                            held[j] = true;
                            hstack[sp++] = j;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < CELLS; i++) out[i] = masked[i] && !held[i];
    }

    private final int[] comp = new int[CELLS];
    private final int[] stack = new int[CELLS];

    /**
     * Whole-bat mode: group the matching cells into patches that touch, take the patch nearest the
     * last bat (or the biggest), and read its two ends along the line from the batter's body:
     * the far end is the tip, the near end the grip.
     */
    private void wholeBatResult(int w, int h, long ts) {
        java.util.Arrays.fill(comp, 0);
        int nComp = 0, bestC = 0;
        float bestScore = 0;
        boolean havePrev = prevU >= 0 && ts - prevTs < 150_000_000L;
        float ax = anchorU * w, ay = anchorV * h;
        for (int start = 0; start < CELLS; start++) {
            if (comp[start] != 0 || count[start] < 2 || out[start]) continue;
            nComp++;
            int sp = 0, total = 0;
            float nearest = 1e9f;
            stack[sp++] = start;
            comp[start] = nComp;
            while (sp > 0) {
                int i = stack[--sp];
                total += count[i];
                if (havePrev && count[i] > 0) {
                    float dx = sumX[i] / count[i] / w - prevU, dy = sumY[i] / count[i] / h - prevV;
                    nearest = Math.min(nearest, dx * dx + dy * dy);
                }
                int cx = i % GW, cy = i / GW;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = cy + dy;
                    if (yy < 0 || yy >= GH) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = cx + dx;
                        if (xx < 0 || xx >= GW) continue;
                        int j = yy * GW + xx;
                        if (comp[j] == 0 && count[j] >= 2 && !out[j]) {
                            comp[j] = nComp;
                            stack[sp++] = j;
                        }
                    }
                }
            }
            float score = total;
            if (havePrev && nearest < 0.25f * 0.25f) score *= 2.5f; // keep following the same bat
            if (score > bestScore) {
                bestScore = score;
                bestC = nComp;
            }
        }
        int total = 0;
        float dMax = -1, dMin = 1e18f;
        if (bestC != 0) {
            for (int i = 0; i < CELLS; i++) {
                if (comp[i] != bestC) continue;
                total += count[i];
                float x = sumX[i] / count[i], y = sumY[i] / count[i];
                float d = (x - ax) * (x - ax) + (y - ay) * (y - ay);
                dMax = Math.max(dMax, d);
                dMin = Math.min(dMin, d);
            }
        }
        if (bestC == 0 || total < 6) {
            found = false;
            gripFound = false;
            strength = 0;
            return;
        }
        // the ends: cells within about one and a half cells of the farthest / nearest distance
        float cell = 1.5f * Math.max(w / (float) GW, h / (float) GH);
        float fMax = (float) Math.sqrt(dMax), fMin = (float) Math.sqrt(dMin);
        float tx = 0, ty0 = 0, gx = 0, gy = 0;
        int tn = 0, gn = 0;
        for (int i = 0; i < CELLS; i++) {
            if (comp[i] != bestC) continue;
            float x = sumX[i] / count[i], y = sumY[i] / count[i];
            float d = (float) Math.sqrt((x - ax) * (x - ax) + (y - ay) * (y - ay));
            if (d >= fMax - cell) {
                tx += sumX[i];
                ty0 += sumY[i];
                tn += count[i];
            }
            if (d <= fMin + cell) {
                gx += sumX[i];
                gy += sumY[i];
                gn += count[i];
            }
        }
        u = tx / tn / w;
        v = ty0 / tn / h;
        gripU = gx / gn / w;
        gripV = gy / gn / h;
        gripFound = fMax - fMin > 2 * cell;
        strength = total;
        found = true;
        prevU = u;
        prevV = v;
        prevTs = ts;
    }

    /** colour around the tap: the most colourful half of the pixels in a small square */
    private boolean takeColor(int w, int h, int yrs, int yps, int urs, int ups, int vrs, int vps) {
        int px = Math.round(pickU * w), py = Math.round(pickV * h);
        int r = Math.max(4, w / 60);
        int n = 0;
        float[] us = new float[(2 * r + 1) * (2 * r + 1)], vs = new float[us.length], ys = new float[us.length], cs = new float[us.length];
        for (int y = py - r; y <= py + r; y++) {
            if (y < 0 || y >= h) continue;
            for (int x = px - r; x <= px + r; x++) {
                if (x < 0 || x >= w) continue;
                int Y = yb[y * yrs + x * yps] & 255;
                int du = (ub[(y >> 1) * urs + (x >> 1) * ups] & 255) - 128;
                int dv = (vb[(y >> 1) * vrs + (x >> 1) * vps] & 255) - 128;
                ys[n] = Y;
                us[n] = du;
                vs[n] = dv;
                cs[n] = du * du + dv * dv;
                n++;
            }
        }
        if (n == 0) return false;
        float[] sorted = new float[n];
        System.arraycopy(cs, 0, sorted, 0, n);
        java.util.Arrays.sort(sorted);
        float cut = sorted[n / 2];
        float su = 0, sv = 0, sy = 0;
        int m = 0;
        for (int i = 0; i < n; i++) {
            if (cs[i] < cut) continue;
            su += us[i];
            sv += vs[i];
            sy += ys[i];
            m++;
        }
        if (m == 0) return false;
        setColor(sy / m, su / m, sv / m);
        return true;
    }
}
