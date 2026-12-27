package com.w2.pitch;

import android.media.Image;

import java.nio.ByteBuffer;
import java.util.ArrayList;

/**
 * Finds a thrown ball near the strike zone with frame-to-frame motion.
 *
 * Every frame is shrunk to half size (brightness only). Pixels that changed a
 * lot since the last frame, inside a watch area around the zone, are grouped
 * into blobs. A blob about the size of a ball starts a track; the track is
 * followed while it keeps moving and ends when it stops being seen (the ball
 * reached the catcher). The last point of the track is taken as where the
 * ball crossed, and the zone decides strike or ball. After each call it rests
 * for a moment so the throw back to the pitcher is not counted.
 *
 * Optionally the user can tap the ball once to teach its colour; then only
 * blobs of that colour count.
 */
final class BallDetector {

    interface Callback {
        /** Camera thread. u,v: where the ball ended, 0..1 of the camera picture. track: x,y pairs. */
        void onPitchDetected(float u, float v, float[] track);

        /** Camera thread. */
        void onDetectorState(int state);

        /** Camera thread. */
        void onColorSampled(int y, int u, int v);
    }

    static final int ST_WARMUP = 0;
    static final int ST_READY = 1;
    static final int ST_TRACKING = 2;
    static final int ST_REST = 3;
    static final int ST_PAUSED = 4;
    static final int ST_NO_ZONE = 5;

    private static final long REST_NS = 2_500_000_000L;
    private static final long MAX_TRACK_NS = 1_000_000_000L;
    private static final int MISS_FRAMES_TO_END = 3;

    private final Callback cb;

    // set from the main thread
    private volatile float zu0, zv0, zu1, zv1;
    private volatile boolean zoneSet;
    volatile int threshold = 23;
    volatile boolean paused;
    volatile boolean colorOn;
    volatile int ballY, ballU, ballV;
    private volatile float sampleU = -1, sampleV = -1;
    private volatile boolean resetRequested;

    // camera thread only
    private int w, h;
    private byte[] cur, prev, rowBuf;
    private int[] labels, queue;
    private int frames;
    private long restUntil;
    private boolean tracking;
    private long trackStart;
    private int miss;
    private final ArrayList<float[]> pts = new ArrayList<float[]>();
    private int state = -1;

    BallDetector(Callback cb) {
        this.cb = cb;
    }

    void setZone(float u0, float v0, float u1, float v1) {
        zu0 = Math.min(u0, u1);
        zv0 = Math.min(v0, v1);
        zu1 = Math.max(u0, u1);
        zv1 = Math.max(v0, v1);
        zoneSet = true;
    }

    /** Teach the ball colour from the next frame at this picture point (0..1). */
    void requestSample(float u, float v) {
        sampleV = v;
        sampleU = u;
    }

    /** Forget the previous frame and any half-made track (after the camera restarts). */
    void reset() {
        resetRequested = true;
    }

    /** Sensitivity 0..100 to a brightness-change threshold (higher sensitivity = smaller threshold). */
    static int thresholdFor(int sensitivity) {
        return Math.round(40 - sensitivity * 0.28f);
    }

    private void setState(int s) {
        if (s != state) {
            state = s;
            cb.onDetectorState(s);
        }
    }

    void process(Image img) {
        if (resetRequested) {
            resetRequested = false;
            frames = 0;
            tracking = false;
            pts.clear();
            restUntil = 0;
        }
        Image.Plane[] planes = img.getPlanes();
        int fw = img.getWidth() / 2;
        int fh = img.getHeight() / 2;
        if (fw != w || fh != h || cur == null) {
            w = fw;
            h = fh;
            cur = new byte[w * h];
            prev = new byte[w * h];
            labels = new int[w * h];
            queue = new int[w * h];
            frames = 0;
        }
        readLuma(planes[0]);

        if (sampleU >= 0) sampleColor(planes);

        frames++;
        long now = img.getTimestamp();
        if (frames < 15) {
            setState(ST_WARMUP);
            swap();
            return;
        }
        if (!zoneSet) {
            setState(ST_NO_ZONE);
            swap();
            return;
        }
        if (paused) {
            tracking = false;
            pts.clear();
            setState(ST_PAUSED);
            swap();
            return;
        }
        if (now < restUntil) {
            setState(ST_REST);
            swap();
            return;
        }
        detect(planes, now);
        setState(tracking ? ST_TRACKING : ST_READY);
        swap();
    }

    private void swap() {
        byte[] t = prev;
        prev = cur;
        cur = t;
    }

    private void readLuma(Image.Plane p) {
        ByteBuffer buf = p.getBuffer();
        int rs = p.getRowStride();
        int ps = p.getPixelStride();
        if (rowBuf == null || rowBuf.length < rs) rowBuf = new byte[rs];
        int cap = buf.capacity();
        for (int y = 0; y < h; y++) {
            int start = 2 * y * rs;
            if (start >= cap) break;
            int len = Math.min(rs, cap - start);
            buf.position(start);
            buf.get(rowBuf, 0, len);
            int o = y * w;
            for (int x = 0; x < w; x++) {
                int i = 2 * x * ps;
                cur[o + x] = i < len ? rowBuf[i] : 0;
            }
        }
    }

    private static int at(Image.Plane p, int x, int y) {
        ByteBuffer b = p.getBuffer();
        int i = y * p.getRowStride() + x * p.getPixelStride();
        if (i < 0 || i >= b.capacity()) return 128;
        return b.get(i) & 0xff;
    }

    private void sampleColor(Image.Plane[] planes) {
        int cx = Math.round(sampleU * (w - 1));
        int cy = Math.round(sampleV * (h - 1));
        sampleU = -1;
        int sy = 0, su = 0, sv = 0, n = 0;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int x = cx + dx, y = cy + dy;
                if (x < 0 || y < 0 || x >= w || y >= h) continue;
                sy += cur[y * w + x] & 0xff;
                su += at(planes[1], x, y);
                sv += at(planes[2], x, y);
                n++;
            }
        }
        if (n == 0) return;
        ballY = sy / n;
        ballU = su / n;
        ballV = sv / n;
        colorOn = true;
        cb.onColorSampled(ballY, ballU, ballV);
    }

    private boolean colorMatches(Image.Plane[] planes, int x, int y, int lum) {
        int u = at(planes[1], x, y);
        int v = at(planes[2], x, y);
        int chromaBall = Math.abs(ballU - 128) + Math.abs(ballV - 128);
        if (chromaBall > 30) {
            return Math.abs(u - ballU) + Math.abs(v - ballV) < 40;
        }
        // white / grey ball: similar brightness and little colour
        int chroma = Math.abs(u - 128) + Math.abs(v - 128);
        return chroma < 40 && Math.abs(lum - ballY) < 50;
    }

    private void detect(Image.Plane[] planes, long now) {
        float zx0 = zu0 * w, zy0 = zv0 * h, zx1 = zu1 * w, zy1 = zv1 * h;
        float zw = Math.max(2, zx1 - zx0), zh = Math.max(2, zy1 - zy0);
        int rx0 = Math.max(1, (int) (zx0 - zw * 0.8f));
        int rx1 = Math.min(w - 2, (int) (zx1 + zw * 0.8f));
        int ry0 = Math.max(1, (int) (zy0 - zh * 0.6f));
        int ry1 = Math.min(h - 2, (int) (zy1 + zh * 0.6f));
        if (rx1 <= rx0 || ry1 <= ry0) return;

        float ballD = Math.max(2f, Math.min(zw, zh) / 5f);
        int minA = Math.max(2, Math.round(ballD * ballD * 0.15f));
        int maxA = Math.max(minA * 4, Math.round(ballD * ballD * 6f));
        float maxSpan = Math.max(4f, ballD * 5f);
        int thr = threshold;

        int motion = 0;
        for (int y = ry0; y <= ry1; y++) {
            int o = y * w;
            for (int x = rx0; x <= rx1; x++) {
                int i = o + x;
                int d = (cur[i] & 0xff) - (prev[i] & 0xff);
                if (d < 0) d = -d;
                if (d > thr) {
                    labels[i] = -1;
                    motion++;
                } else {
                    labels[i] = 0;
                }
            }
        }
        int area = (rx1 - rx0 + 1) * (ry1 - ry0 + 1);
        if (motion > area / 5) {
            // a person or the whole picture moved: not a ball
            tracking = false;
            pts.clear();
            return;
        }

        boolean useColor = colorOn;
        float bestX = 0, bestY = 0, bestScore = Float.MAX_VALUE;
        boolean found = false;
        float[] last = tracking && !pts.isEmpty() ? pts.get(pts.size() - 1) : null;
        float maxJump = Math.max(zw, zh) * 1.2f;
        int label = 0;

        if (motion > 0) {
            for (int y = ry0; y <= ry1; y++) {
                for (int x = rx0; x <= rx1; x++) {
                    int start = y * w + x;
                    if (labels[start] != -1) continue;
                    label++;
                    int head = 0, tail = 0;
                    queue[tail++] = start;
                    labels[start] = label;
                    int cnt = 0, match = 0;
                    long sx = 0, sy = 0;
                    int minx = x, maxx = x, miny = y, maxy = y;
                    while (head < tail) {
                        int i = queue[head++];
                        int px = i % w, py = i / w;
                        cnt++;
                        sx += px;
                        sy += py;
                        if (px < minx) minx = px;
                        if (px > maxx) maxx = px;
                        if (py < miny) miny = py;
                        if (py > maxy) maxy = py;
                        if (useColor && cnt <= 400 && colorMatches(planes, px, py, cur[i] & 0xff)) match++;
                        if (px > rx0 && labels[i - 1] == -1) { labels[i - 1] = label; queue[tail++] = i - 1; }
                        if (px < rx1 && labels[i + 1] == -1) { labels[i + 1] = label; queue[tail++] = i + 1; }
                        if (py > ry0 && labels[i - w] == -1) { labels[i - w] = label; queue[tail++] = i - w; }
                        if (py < ry1 && labels[i + w] == -1) { labels[i + w] = label; queue[tail++] = i + w; }
                    }
                    if (cnt < minA || cnt > maxA) continue;
                    if (maxx - minx + 1 > maxSpan || maxy - miny + 1 > maxSpan) continue;
                    if (useColor && match < Math.min(cnt, 400) * 0.25f) continue;
                    float cx = (float) sx / cnt, cy = (float) sy / cnt;
                    float score;
                    if (last != null) {
                        float dx = cx - last[0], dy = cy - last[1];
                        float dist = (float) Math.sqrt(dx * dx + dy * dy);
                        if (dist > maxJump) continue;
                        score = dist;
                    } else {
                        score = -cnt; // biggest moving blob first
                    }
                    if (score < bestScore) {
                        bestScore = score;
                        bestX = cx;
                        bestY = cy;
                        found = true;
                    }
                }
            }
        }

        if (found) {
            if (!tracking) {
                tracking = true;
                trackStart = now;
                pts.clear();
            }
            pts.add(new float[]{bestX, bestY});
            miss = 0;
            if (now - trackStart > MAX_TRACK_NS) {
                // too long to be a pitch (someone fidgeting near the zone)
                tracking = false;
                pts.clear();
            }
        } else if (tracking) {
            miss++;
            if (miss >= MISS_FRAMES_TO_END) finish(now, ballD);
        }
    }

    private void finish(long now, float ballD) {
        tracking = false;
        if (pts.size() < 2) {
            pts.clear();
            return;
        }
        float path = 0;
        for (int i = 1; i < pts.size(); i++) {
            float dx = pts.get(i)[0] - pts.get(i - 1)[0];
            float dy = pts.get(i)[1] - pts.get(i - 1)[1];
            path += (float) Math.sqrt(dx * dx + dy * dy);
        }
        if (path < ballD * 0.8f) {
            pts.clear();
            return;
        }
        float[] end = pts.get(pts.size() - 1);
        float[] track = new float[pts.size() * 2];
        for (int i = 0; i < pts.size(); i++) {
            track[i * 2] = pts.get(i)[0] / w;
            track[i * 2 + 1] = pts.get(i)[1] / h;
        }
        pts.clear();
        restUntil = now + REST_NS;
        cb.onPitchDetected(end[0] / w, end[1] / h, track);
    }
}
