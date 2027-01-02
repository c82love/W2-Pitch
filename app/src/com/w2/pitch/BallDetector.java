package com.w2.pitch;

import android.media.Image;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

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

        /** Camera thread: a colour to ignore (glove, clothes) was added; n = how many there are now. */
        void onIgnoreSampled(int n);

        /** Camera thread. The camera moved away from where the zone was set (reason MOVED_*). */
        void onCameraMoved(int reason);

        /** Camera thread. The last seconds around a call (or a manual save request). */

        /**
         * Camera thread, only while debugOn. d = watch area (4 values, 0..1), then
         * x, y, radius (0..1 of width), kind (0 = not ball-like, 1 = ball-like, 2 = picked, 3 = track point).
         * why = why the last track was not counted, or null.
         */
        void onDebug(float[] d, int n, String why);

        /** Camera thread: one line of the test log (JSON), only while logOn. */
        void onLog(String line);

        /** Camera thread: a track was thrown away, with the reason in plain words. */
        void onRejected(String why);
    }

    /** One full-size grey picture, for finding the catcher (auto zone). */
    interface Snap {
        /** Camera thread. y: w*h brightness values of the camera picture. */
        void onSnap(byte[] y, int w, int h);
    }

    /** Set to get the next camera picture once. */
    volatile Snap snap;

    static final int MOVED_PLACE = 1;
    static final int MOVED_SHAKE = 2;

    static final int ST_WARMUP = 0;
    static final int ST_READY = 1;
    static final int ST_TRACKING = 2;
    static final int ST_REST = 3;
    static final int ST_PAUSED = 4;
    static final int ST_NO_ZONE = 5;
    /** Start-button mode: waiting for the button. */
    static final int ST_WAIT_BUTTON = 6;
    /** Start-button mode: the button was pressed, watching for the ball. */
    static final int ST_ARMED = 7;
    /** The phone moved too much to look for the ball. */
    static final int ST_SHAKY = 8;
    /** The camera moved from where the zone was set: stopped until the user decides. */
    static final int ST_MOVED = 9;

    /** How long one press of the start button watches for the ball. */
    static final long ARM_NS = 4_000_000_000L;

    /** After a call: no looking at all for this long. */
    private static final long REST_NS = 1_500_000_000L;
    /** Then: wait for this much stillness around the zone (at most HOLD_MAX_NS more). */
    private static final long QUIET_NS = 400_000_000L;
    /**
     * A person walking past (0.8.0 test): many moving lumps (10+) or much of the watched area moving.
     * Pitches had at most 2 such frames in the second before the call, a person passing 4 to 30.
     */
    static float BUSY_FRAC = 0.03f;
    static long BUSY_NS = 1_000_000_000L;
    static int BUSY_AREA = 3;
    /** Slowest pitch, in zone sizes per second, for strict / normal / lenient (0.8.0 test: arm 2~4, ball 9+). */
    static float[] MIN_SPEED = {4.5f, 3.5f, 2.5f};
    /** How much bigger the ball may grow before it counts as one coming back (strict / normal / lenient). */
    static float[] MAX_GROW = {2.5f, 3.5f, 5f};
    private static final long HOLD_MAX_NS = 4_000_000_000L;
    private static final long MAX_TRACK_NS = 2_200_000_000L;
    /** How long the ball may be lost (blurred, behind something) before the flight ends. */
    private static final long MISS_NS = 120_000_000L;
    private long lastSeen;
    private long lastNow;

    private final Callback cb;

    // set from the main thread
    private volatile float zu0, zv0, zu1, zv1;
    private volatile boolean zoneSet;
    volatile int threshold = 23;
    volatile boolean paused;
    volatile boolean colorOn;
    volatile int ballY, ballU, ballV;
    private volatile float sampleU = -1, sampleV = -1;
    private volatile boolean sampleIgnore;
    /** Colours that are never the ball (glove, clothes): Y, U, V each. */
    private final int[] ignY = new int[4], ignU = new int[4], ignV = new int[4];
    private volatile int ignN;
    /** Which way the pitcher is from the zone, in picture units (0..1). The ball must come from there. */
    private volatile float entryU = 0f, entryV = 1f;
    private volatile boolean resetRequested;
    /** When on, the ball is only looked for for a few seconds after the start button. */
    volatile boolean buttonMode;
    private volatile boolean armRequested;
    /** Frames per second the camera really gives (for how many track points to ask for). */
    volatile float fps = 30;

    // ---- judging options (0.8.0)
    static final int LV_STRICT = 0, LV_NORMAL = 1, LV_LENIENT = 2;
    /** How strict a track must be to count: fewer false calls (strict) or fewer missed balls (lenient). */
    volatile int level = LV_NORMAL;
    /** Judge where the ball crossed the zone box on its way, instead of where it was caught. */
    volatile boolean judgeCross;
    /**
     * Entry band: a strip along one edge of the picture where a pitch first shows up. When set
     * (depth > 0) a flight must start inside it; anything that starts elsewhere (the catcher's
     * glove, hands, a throw back) is never a pitch, whatever it does afterwards.
     * gateAxis 0 = along x (left/right edge), 1 = along y (top/bottom edge); gateLow = the edge at 0.
     */
    private volatile float gateDepth;
    private volatile int gateAxis = 1;
    /** Option (0.8.3): watch the whole picture instead of the area around the zone. */
    volatile boolean watchAll;
    /** 1.4.0: keeps small pictures for the pitch speed (null when 속도 표시 is off) */
    volatile SpeedMeter speed;
    /** 1.4.0: set just before onPitchDetected: flight start and end (ns) and the camera fps over it; 0 = none */
    volatile long lastFlightStart, lastFlightEnd;
    volatile float lastFlightFps;

    /** Trajectory check (0.8.3): fit x(t), y(t) with a parabola; returns the RMS miss in pixels, or -1 with under 4 points. */
    static float trajMiss(List<float[]> p) {
        int n = p.size();
        if (n < 4) return -1;
        double t0 = p.get(0)[3];
        double[][] A = new double[3][3];
        double[] bx = new double[3], by = new double[3];
        for (float[] q : p) {
            double t = (q[3] - t0) / 1e9;
            double[] r = {1, t, t * t};
            for (int i = 0; i < 3; i++) {
                bx[i] += r[i] * q[0];
                by[i] += r[i] * q[1];
                for (int j = 0; j < 3; j++) A[i][j] += r[i] * r[j];
            }
        }
        double[] cx = solve3(A, bx), cy = solve3(A, by);
        if (cx == null || cy == null) return -1;
        double e = 0;
        for (float[] q : p) {
            double t = (q[3] - t0) / 1e9;
            double dx = q[0] - (cx[0] + cx[1] * t + cx[2] * t * t), dy = q[1] - (cy[0] + cy[1] * t + cy[2] * t * t);
            e += dx * dx + dy * dy;
        }
        return (float) Math.sqrt(e / n);
    }

    private static double[] solve3(double[][] m, double[] b) {
        double[][] a = new double[3][4];
        for (int i = 0; i < 3; i++) {
            System.arraycopy(m[i], 0, a[i], 0, 3);
            a[i][3] = b[i];
        }
        for (int c = 0; c < 3; c++) {
            int piv = c;
            for (int r = c + 1; r < 3; r++) if (Math.abs(a[r][c]) > Math.abs(a[piv][c])) piv = r;
            double[] tmp = a[c];
            a[c] = a[piv];
            a[piv] = tmp;
            if (Math.abs(a[c][c]) < 1e-12) return null;
            for (int r = 0; r < 3; r++) {
                if (r == c) continue;
                double f = a[r][c] / a[c][c];
                for (int k = c; k < 4; k++) a[r][k] -= f * a[c][k];
            }
        }
        return new double[]{a[0][3] / a[0][0], a[1][3] / a[1][1], a[2][3] / a[2][2]};
    }
    private volatile boolean gateLow = true;
    /**
     * How much of the space between the band's edge and the zone the band may take (floor view 0.5).
     * 0.8.0 test: a band reaching the zone let the catcher's arm, starting at shoulder height
     * just above the zone, count as coming from the pitcher.
     */
    volatile float gateShare = 0.9f;
    /** The band depth used this frame, after the limit above (0..1 of the picture). */
    private float gEff;
    /** When the last busy frames were (many lumps / much area moving), newest last. */
    private final long[] busyN = new long[16], busyA = new long[16];
    private int busyNi, busyAi;
    /** Share of the watched area that moved this frame (test-log replay). */
    float lastBusyFrac;

    void setGate(float depth, int axis, boolean low) {
        gateAxis = axis;
        gateLow = low;
        gateDepth = Math.max(0f, Math.min(0.8f, depth));
    }

    void clearGate() {
        gateDepth = 0f;
    }

    /** Brightness-change threshold for each level (normal = what the test recordings used). */
    static int thresholdForLevel(int lv) {
        return lv == LV_STRICT ? 40 : lv == LV_LENIENT ? 32 : 37;
    }

    // camera thread only
    private int w, h;
    private byte[] cur, prev, rowBuf;
    private int[] labels, queue;
    private int frames;
    private long restUntil;
    // test recording: keep writing what is seen after a call too (rest), without tracking anything,
    // so where the ball really ended up can be checked against the call afterwards
    private boolean watchOnly, restLog;
    private boolean tracking;
    private long trackStart;
    private int miss;
    private final ArrayList<float[]> pts = new ArrayList<float[]>();
    private int state = -1;
    private long armUntil;
    /** Frames to skip right after the start button, so the next picture is a fresh baseline. */
    private int armSkip;
    private int shiftX, shiftY, lumaOffset;
    private int shakyFrames;

    // after a call: wait until the area around the zone is quiet again
    // (catcher moving, ball thrown back, ball rolling) before looking again
    private boolean holdQuiet;
    private long quietSince, holdUntil;
    /** Draw what the detector looks at (for finding false calls). */
    volatile boolean debugOn;
    private float[] dbg = new float[4 + 4 * 40];
    private int dbgN;
    private String why;
    /** Test recording: write what the detector saw on every frame. */
    volatile boolean logOn;
    private final StringBuilder lb = new StringBuilder(512);
    /** Slow background (luma x8), to tell what part of a moving blob is the object itself. */
    private short[] bgl;

    // guard: compare with a small picture taken when play started
    volatile boolean guardOn;
    private volatile boolean refRequested;
    private volatile boolean moved;
    private byte[] ref, tiny;
    private int tw, th;
    private long badSince, shakySince, lastCheck;

    BallDetector(Callback cb) {
        this.cb = cb;
    }

    /** What the detector works with, for the test log header (zone and entry in picture units 0..1). */
    String settingsJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("\"zone\":[").append(r3(zu0)).append(',').append(r3(zv0)).append(',').append(r3(zu1)).append(',').append(r3(zv1)).append(']');
        sb.append(",\"entry\":[").append(r3(entryU)).append(',').append(r3(entryV)).append(']');
        sb.append(",\"thr\":").append(threshold);
        sb.append(",\"color\":").append(colorOn).append(",\"ball\":[").append(ballY).append(',').append(ballU).append(',').append(ballV).append(']');
        sb.append(",\"ign\":[");
        for (int k = 0; k < ignN; k++) {
            if (k > 0) sb.append(',');
            sb.append('[').append(ignY[k]).append(',').append(ignU[k]).append(',').append(ignV[k]).append(']');
        }
        sb.append("],\"btn\":").append(buttonMode);
        sb.append(",\"level\":").append(level).append(",\"judge\":\"").append(judgeCross ? "cross" : "catch").append('"');
        sb.append(",\"gate\":[").append(r3(gateDepth)).append(',').append(gateAxis).append(',').append(gateLow ? 1 : 0).append(']');
        sb.append(",\"gs\":").append(r3(gateShare));
        sb.append(",\"half\":[").append(w).append(',').append(h).append(']');
        return sb.toString();
    }

    void setZone(float u0, float v0, float u1, float v1) {
        zu0 = Math.min(u0, u1);
        zv0 = Math.min(v0, v1);
        zu1 = Math.max(u0, u1);
        zv1 = Math.max(v0, v1);
        zoneSet = true;
    }

    /** Learn a colour to ignore (glove, clothes) from the next frame at this picture point (0..1). */
    void requestIgnoreSample(float u, float v) {
        sampleIgnore = true;
        sampleV = v;
        sampleU = u;
    }

    void clearIgnoreColors() {
        ignN = 0;
    }

    int ignoreCount() {
        return ignN;
    }

    /** {Y, U, V} of ignored colour k. */
    int[] ignoreColor(int k) {
        return new int[]{ignY[k], ignU[k], ignV[k]};
    }

    void addIgnoreColor(int y, int u, int v) {
        int k = ignN;
        if (k >= ignY.length) return;
        ignY[k] = y;
        ignU[k] = u;
        ignV[k] = v;
        ignN = k + 1;
    }

    /** Direction from the zone toward the pitcher, in picture units. */
    void setEntry(float du, float dv) {
        float l = (float) Math.hypot(du, dv);
        if (l < 1e-6f) return;
        entryU = du / l;
        entryV = dv / l;
    }

    /** Teach the ball colour from the next frame at this picture point (0..1). */
    void requestSample(float u, float v) {
        sampleIgnore = false;
        sampleV = v;
        sampleU = u;
    }

    /** The start button was pressed: watch for the next pitch. */
    void arm() {
        armRequested = true;
    }

    /** Seconds left of the current watch after the start button, 0 when not watching. Camera thread value, read anywhere. */
    volatile float armLeft;

    /** Take a new "how it should look" picture and start watching again. */
    void restartGuard() {
        moved = false;
        refRequested = true;
    }

    boolean isMoved() {
        return moved;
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

    /**
     * 0.8.4: one plane of a camera picture, from the camera's own picture (Image) or, in the
     * 120-frame mode, from the graphics chip's copy of the preview.
     */
    static final class Plane {
        final ByteBuffer buf;
        final int rowStride, pixelStride;

        Plane(ByteBuffer buf, int rowStride, int pixelStride) {
            this.buf = buf;
            this.rowStride = rowStride;
            this.pixelStride = pixelStride;
        }

        ByteBuffer getBuffer() {
            return buf;
        }

        int getRowStride() {
            return rowStride;
        }

        int getPixelStride() {
            return pixelStride;
        }
    }

    private final Plane[] imgPlanes = new Plane[3];

    void process(Image img) {
        Image.Plane[] ip = img.getPlanes();
        for (int i = 0; i < 3; i++) imgPlanes[i] = new Plane(ip[i].getBuffer(), ip[i].getRowStride(), ip[i].getPixelStride());
        process(imgPlanes, img.getWidth(), img.getHeight(), img.getTimestamp());
    }

    /** Planes are Y, U, V; U and V at half the width and height, like the camera's YUV 4:2:0 picture. */
    void process(Plane[] planes, int imgW, int imgH, long timestamp) {
        if (resetRequested) {
            resetRequested = false;
            frames = 0;
            tracking = false;
            pts.clear();
            restUntil = 0;
            armUntil = 0;
            holdQuiet = false;
            clearBusy();
        }
        int fw = imgW / 2;
        int fh = imgH / 2;
        if (fw != w || fh != h || cur == null) {
            w = fw;
            h = fh;
            cur = new byte[w * h];
            prev = new byte[w * h];
            tw = w / 4;
            th = h / 4;
            tiny = new byte[tw * th];
            ref = null;
            labels = new int[w * h];
            queue = new int[w * h];
            frames = 0;
        }
        readLuma(planes[0]);
        FrameTap ft = tap; // 1.4.33: a small copy for the pitching replay (only reads the picture)
        if (ft != null && !replay) ft.onLuma(cur, w, h, timestamp);
        SpeedMeter spd = speed;
        if (spd != null) spd.push(cur, w, h, timestamp);
        dbgN = 0;
        Snap sn = snap;
        if (sn != null) {
            snap = null;
            sn.onSnap(fullLuma(planes[0], imgW, imgH), imgW, imgH);
        }

        if (sampleU >= 0) sampleColor(planes);

        frames++;
        long now = timestamp;
        lastNow = now;
        if (armRequested) {
            armRequested = false;
            armUntil = now + ARM_NS;
            armSkip = 3;
            restUntil = 0;
            holdQuiet = false;
            tracking = false;
            pts.clear();
        }
        armLeft = buttonMode && now < armUntil ? (armUntil - now) / 1e9f : 0f;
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
        if (guardOn && guard(now)) {
            tracking = false;
            pts.clear();
            setState(ST_MOVED);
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
            if (logOn && estimateShift()) {
                watchOnly = true;
                detect(planes, now);
                watchOnly = false;
                tracking = false;
                pts.clear();
            }
            setState(ST_REST);
            swap();
            return;
        }
        boolean armed = now < armUntil;
        if (buttonMode && !armed) {
            tracking = false;
            pts.clear();
            setState(ST_WAIT_BUTTON);
            swap();
            return;
        }
        if (armSkip > 0) {
            // fresh start after the button: whatever is already moving at the zone is not the pitch
            armSkip--;
            tracking = false;
            pts.clear();
            setState(ST_ARMED);
            swap();
            return;
        }
        if (!estimateShift()) {
            // the phone itself is moving: anything that changes now is not a ball
            tracking = false;
            pts.clear();
            shakyFrames = 6;
            if (shakySince == 0) shakySince = now;
            if (guardOn && now - shakySince > 2_000_000_000L) {
                moved = true;
                shakySince = 0;
                cb.onCameraMoved(MOVED_SHAKE);
            }
            setState(ST_SHAKY);
            swap();
            return;
        }
        shakySince = 0;
        if (shakyFrames > 0) {
            // let the picture settle for a few frames after a shake
            shakyFrames--;
            setState(ST_SHAKY);
            swap();
            return;
        }
        detect(planes, now);
        setState(holdQuiet ? ST_REST : tracking ? ST_TRACKING : (buttonMode ? ST_ARMED : ST_READY));
        swap();
    }

    private void swap() {
        if (debugOn && frames > 15) {
            float[] d = new float[4 + dbgN * 4];
            System.arraycopy(dbg, 0, d, 0, d.length);
            cb.onDebug(d, dbgN, why);
        }
        byte[] t = prev;
        prev = cur;
        cur = t;
    }

    private void readLuma(Plane p) {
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

    private static byte[] fullLuma(Plane p, int fw, int fh) {
        ByteBuffer buf = p.getBuffer();
        int rs = p.getRowStride(), ps = p.getPixelStride(), cap = buf.capacity();
        byte[] out = new byte[fw * fh];
        byte[] row = new byte[rs];
        for (int y = 0; y < fh; y++) {
            int start = y * rs;
            if (start >= cap) break;
            int len = Math.min(rs, cap - start);
            buf.position(start);
            buf.get(row, 0, len);
            for (int x = 0; x < fw; x++) {
                int i = x * ps;
                out[y * fw + x] = i < len ? row[i] : 0;
            }
        }
        buf.rewind();
        return out;
    }

    private static int at(Plane p, int x, int y) {
        ByteBuffer b = p.getBuffer();
        int i = y * p.getRowStride() + x * p.getPixelStride();
        if (i < 0 || i >= b.capacity()) return 128;
        return b.get(i) & 0xff;
    }

    private void sampleColor(Plane[] planes) {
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
        if (sampleIgnore) {
            sampleIgnore = false;
            int k = ignN;
            if (k >= ignY.length) {
                // keep the newest: drop the oldest
                for (int i = 1; i < ignY.length; i++) {
                    ignY[i - 1] = ignY[i];
                    ignU[i - 1] = ignU[i];
                    ignV[i - 1] = ignV[i];
                }
                k = ignY.length - 1;
            }
            ignY[k] = sy / n;
            ignU[k] = su / n;
            ignV[k] = sv / n;
            ignN = k + 1;
            cb.onIgnoreSampled(ignN);
            return;
        }
        ballY = sy / n;
        ballU = su / n;
        ballV = sv / n;
        colorOn = true;
        cb.onColorSampled(ballY, ballU, ballV);
    }

    private boolean colorMatches(Plane[] planes, int x, int y, int lum) {
        return near(at(planes[1], x, y), at(planes[2], x, y), lum, ballY, ballU, ballV);
    }

    private static boolean near(int u, int v, int lum, int cy, int cu, int cv) {
        int chromaRef = Math.abs(cu - 128) + Math.abs(cv - 128);
        if (chromaRef > 30) {
            return Math.abs(u - cu) + Math.abs(v - cv) < 40;
        }
        // white / grey / black: similar brightness and little colour
        int chroma = Math.abs(u - 128) + Math.abs(v - 128);
        return chroma < 40 && Math.abs(lum - cy) < 50;
    }

    private boolean ignoredColor(Plane[] planes, int x, int y, int lum) {
        int n = ignN;
        if (n == 0) return false;
        int u = at(planes[1], x, y), v = at(planes[2], x, y);
        for (int k = 0; k < n; k++) {
            int cy = ignY[k];
            int chromaRef = Math.abs(ignU[k] - 128) + Math.abs(ignV[k] - 128);
            if (cy < 70 && chromaRef <= 30) {
                // a dark glove: in shade its colour means little, so anything about as dark counts
                if (lum < cy + 35) return true;
                continue;
            }
            if (near(u, v, lum, cy, ignU[k], ignV[k])) return true;
        }
        return false;
    }

    /**
     * Returns true while the camera is known to have moved. Every quarter second
     * the picture is shrunk and compared with the one taken when play started;
     * if it stays slid over or very different for 1.5 seconds (tripod knocked
     * over, phone hit by the ball), judging stops and the user is told.
     */
    private boolean guard(long now) {
        if (moved) return true;
        shrink();
        if (refRequested || ref == null) {
            refRequested = false;
            ref = tiny.clone();
            badSince = 0;
            return false;
        }
        if (now - lastCheck < 250_000_000L) return false;
        lastCheck = now;
        final int S = Math.max(3, tw / 10);
        long best = Long.MAX_VALUE;
        int bx = 0, by = 0;
        for (int sy = -S; sy <= S; sy++) {
            for (int sx = -S; sx <= S; sx++) {
                long sad = 0;
                for (int y = S; y < th - S; y++) {
                    int o = y * tw, po = (y - sy) * tw - sx;
                    for (int x = S; x < tw - S; x++) {
                        int d = (tiny[o + x] & 0xff) - (ref[po + x] & 0xff);
                        sad += d < 0 ? -d : d;
                    }
                    if (sad >= best) break;
                }
                if (sad < best) {
                    best = sad;
                    bx = sx;
                    by = sy;
                }
            }
        }
        // how much of the picture is very different even after lining up
        long sum = 0;
        int n = 0;
        for (int y = S; y < th - S; y++) {
            for (int x = S; x < tw - S; x++) {
                sum += (tiny[y * tw + x] & 0xff) - (ref[(y - by) * tw + (x - bx)] & 0xff);
                n++;
            }
        }
        int off = n > 0 ? (int) (sum / n) : 0;
        int big = 0;
        for (int y = S; y < th - S; y++) {
            for (int x = S; x < tw - S; x++) {
                int d = (tiny[y * tw + x] & 0xff) - (ref[(y - by) * tw + (x - bx)] & 0xff) - off;
                if (d > 35 || d < -35) big++;
            }
        }
        int limit = Math.max(2, Math.round(tw * 0.035f));
        boolean bad = Math.abs(bx) >= limit || Math.abs(by) >= limit || (n > 0 && big > n * 0.75f);
        if (!bad) {
            badSince = 0;
            return false;
        }
        if (badSince == 0) badSince = now;
        if (now - badSince >= 1_500_000_000L) {
            moved = true;
            badSince = 0;
            cb.onCameraMoved(MOVED_PLACE);
            return true;
        }
        return false;
    }

    private void shrink() {
        for (int ty = 0; ty < th; ty++) {
            for (int tx = 0; tx < tw; tx++) {
                int s = 0;
                for (int dy = 0; dy < 4; dy++) {
                    int o = (ty * 4 + dy) * w + tx * 4;
                    s += (cur[o] & 0xff) + (cur[o + 1] & 0xff) + (cur[o + 2] & 0xff) + (cur[o + 3] & 0xff);
                }
                tiny[ty * tw + tx] = (byte) (s >> 4);
            }
        }
    }

    /**
     * Finds how far the whole picture slid since the last frame (a small knock
     * of the phone or tripod), so the comparison lines up the two frames first.
     * Also finds an overall brightness change. Returns false when the picture
     * moved too much to trust.
     */
    private boolean estimateShift() {
        final int R = 8, step = 4;
        int x0 = w / 10 + R, x1 = w - w / 10 - R, y0 = h / 10 + R, y1 = h - h / 10 - R;
        long best = Long.MAX_VALUE;
        int bx = 0, by = 0;
        for (int sy = -R; sy <= R; sy += 2) {
            for (int sx = -R; sx <= R; sx += 2) {
                long sad = sad(sx, sy, x0, x1, y0, y1, step * 2, best);
                if (sad < best) {
                    best = sad;
                    bx = sx;
                    by = sy;
                }
            }
        }
        int cx = bx, cy = by;
        best = Long.MAX_VALUE;
        for (int sy = cy - 1; sy <= cy + 1; sy++) {
            for (int sx = cx - 1; sx <= cx + 1; sx++) {
                if (sx < -R || sx > R || sy < -R || sy > R) continue;
                long sad = sad(sx, sy, x0, x1, y0, y1, step, best);
                if (sad < best) {
                    best = sad;
                    bx = sx;
                    by = sy;
                }
            }
        }
        shiftX = bx;
        shiftY = by;
        // overall brightness change at that shift
        long sum = 0;
        int n = 0;
        for (int y = y0; y < y1; y += step) {
            for (int x = x0; x < x1; x += step) {
                sum += (cur[y * w + x] & 0xff) - (prev[(y - by) * w + (x - bx)] & 0xff);
                n++;
            }
        }
        lumaOffset = n > 0 ? (int) (sum / n) : 0;
        // at the edge of the search the real move was probably bigger
        return Math.abs(bx) < R && Math.abs(by) < R;
    }

    private long sad(int sx, int sy, int x0, int x1, int y0, int y1, int step, long stop) {
        long s = 0;
        for (int y = y0; y < y1; y += step) {
            int o = y * w, po = (y - sy) * w - sx;
            for (int x = x0; x < x1; x += step) {
                int d = (cur[o + x] & 0xff) - (prev[po + x] & 0xff);
                s += d < 0 ? -d : d;
            }
            if (s >= stop) return s;
        }
        return s;
    }

    // geometry for one frame (camera thread), shared by detect() and the test-log replay
    private float zx0, zy0, zx1, zy1, zw, zh, ex, ey, zcx, zcy, halfAlong, gStartMin, ballD, maxSpan;
    private int rx0, rx1, ry0, ry1, cx0, cx1, cy0, cy1, minA, maxA;

    /** Works out where to look this frame. False when there is nothing to look at. */
    private boolean geometry() {
        zx0 = zu0 * w; zy0 = zv0 * h; zx1 = zu1 * w; zy1 = zv1 * h;
        zw = Math.max(2, zx1 - zx0); zh = Math.max(2, zy1 - zy0);
        // pitcher side in pixels
        ex = entryU * w; ey = entryV * h;
        float el = (float) Math.hypot(ex, ey);
        ex /= el;
        ey /= el;
        // the watch area: around the zone, and stretched far toward the pitcher so the ball is seen coming
        float ext = 3.0f;
        // across the flight line look one zone size each way (high / wide balls are caught there),
        // behind the zone a little, toward the pitcher far
        boolean horiz = Math.abs(ex) > Math.abs(ey);
        float sideW = horiz ? zw * 0.5f : zw * 1.0f, sideH = horiz ? zh * 1.0f : zh * 0.4f;
        float left = sideW + (ex < -0.3f ? zw * ext : 0), right = sideW + (ex > 0.3f ? zw * ext : 0);
        float up = sideH + (ey < -0.3f ? zh * ext : 0), down = sideH + (ey > 0.3f ? zh * ext : 0);
        float gd = gateDepth;
        if (gd > 0) {
            // the band never reaches the zone: it keeps to the edge's share of the way to the zone
            float toZone;
            if (gateAxis == 1) toZone = gateLow ? zy0 / h : (h - zy1) / h;
            else toZone = gateLow ? zx0 / w : (w - zx1) / w;
            gd = Math.min(gd * (level == LV_LENIENT ? 1.3f : 1f), Math.max(0.03f, toZone * gateShare));
        }
        gEff = gd;
        if (gd > 0) {
            // reach at least halfway into the entry band, so a ball is seen while it is still in it
            // (not further: in the pitcher view the pitcher's own body is near that edge)
            float into = 0.5f * gd;
            if (gateAxis == 1 && gateLow) up = Math.max(up, zy0 - into * h);
            else if (gateAxis == 1) down = Math.max(down, h - into * h - zy1);
            else if (gateLow) left = Math.max(left, zx0 - into * w);
            else right = Math.max(right, w - into * w - zx1);
        }
        rx0 = Math.max(1, (int) (zx0 - left));
        rx1 = Math.min(w - 2, (int) (zx1 + right));
        ry0 = Math.max(1, (int) (zy0 - up));
        ry1 = Math.min(h - 2, (int) (zy1 + down));
        if (watchAll) {
            // option: look at the whole picture, so a ball far wide or high of the zone is still seen
            rx0 = 1; rx1 = w - 2; ry0 = 1; ry1 = h - 2;
        }
        if (rx1 <= rx0 || ry1 <= ry0) return false;
        // the zone and a little around it: where the catcher and glove are
        cx0 = (int) (zx0 - zw * 0.5f); cx1 = (int) (zx1 + zw * 0.5f);
        cy0 = (int) (zy0 - zh * 0.4f); cy1 = (int) (zy1 + zh * 0.4f);
        zcx = (zx0 + zx1) / 2f; zcy = (zy0 + zy1) / 2f;
        // how far the zone reaches toward the pitcher, and the size of the zone along that line
        halfAlong = Math.abs(ex) * zw / 2f + Math.abs(ey) * zh / 2f;
        gStartMin = startMin(zcx, zcy, ex, ey, halfAlong);
        // test recordings (0.7.0): the ball is about a seventh of the zone across
        ballD = Math.max(2f, Math.min(zw, zh) / 7f);
        minA = Math.max(2, Math.round(ballD * ballD * 0.15f));
        maxA = Math.max(minA * 4, Math.round(ballD * ballD * 3f));
        maxSpan = Math.max(4f, ballD * 3f);
        // keep the compared area inside both frames after the shift
        int m = Math.max(Math.abs(shiftX), Math.abs(shiftY)) + 1;
        rx0 = Math.max(rx0, m);
        rx1 = Math.min(rx1, w - 1 - m);
        ry0 = Math.max(ry0, m);
        ry1 = Math.min(ry1, h - 1 - m);
        return rx1 > rx0 && ry1 > ry0;
    }

    // blobs of one frame that could be the ball
    private static final int MAXC = 64;
    private final float[] cX = new float[MAXC], cY = new float[MAXC];
    private final int[] cN = new int[MAXC], cD = new int[MAXC];
    private final boolean[] cBall = new boolean[MAXC];
    /** the lump has the ball colour (only when 공 색 is set): supporting evidence, never needed */
    private final boolean[] cCol = new boolean[MAXC];
    private int nc;

    private void detect(Plane[] planes, long now) {
        if (!geometry()) return;
        int thr = threshold;
        dbg[0] = (float) rx0 / w;
        dbg[1] = (float) ry0 / h;
        dbg[2] = (float) rx1 / w;
        dbg[3] = (float) ry1 / h;
        int motion = 0, coreMotion = 0;
        int sh = shiftY * w + shiftX;
        boolean moved = shiftX != 0 || shiftY != 0;
        if (bgl == null || bgl.length != w * h) {
            bgl = new short[w * h];
            for (int i = 0; i < w * h; i++) bgl[i] = (short) ((cur[i] & 0xff) << 3);
        }
        for (int y = ry0; y <= ry1; y++) {
            int o = y * w;
            for (int x = rx0; x <= rx1; x++) {
                int i = o + x;
                int pi = i - sh;
                int d = (cur[i] & 0xff) - (prev[pi] & 0xff) - lumaOffset;
                if (d < 0) d = -d;
                // edges (table legs, lines on the floor) flicker when the picture shifts a little
                int gx = (prev[pi + 1] & 0xff) - (prev[pi - 1] & 0xff);
                int gy = (prev[pi + w] & 0xff) - (prev[pi - w] & 0xff);
                int g = (gx < 0 ? -gx : gx) + (gy < 0 ? -gy : gy);
                int t = thr + (g * (moved ? 6 : 3) >> 3);
                if (d > t) {
                    labels[i] = -1;
                    motion++;
                    if (x >= cx0 && x <= cx1 && y >= cy0 && y <= cy1) coreMotion++;
                } else {
                    labels[i] = 0;
                }
                bgl[i] += (short) ((((cur[i] & 0xff) << 3) - bgl[i]) >> 3);
            }
        }
        int onlyWatch = beforeBlobs(now, motion, coreMotion);
        if (onlyWatch < 0) return;

        boolean useColor = colorOn;
        int nCand = 0;
        if (logOn) {
            lb.setLength(0);
            lb.append("{\"t\":").append(now).append(",\"sh\":[").append(shiftX).append(',').append(shiftY)
                    .append("],\"m\":").append(motion).append(",\"cm\":").append(coreMotion).append(",\"c\":[");
        }
        nc = 0;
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
                    int cnt = 0, match = 0, ign = 0, fg = 0;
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
                        if (cnt <= 400) {
                            // the object itself is where this frame differs from the background
                            // (the rest of the blob is the background it just uncovered)
                            int lum = cur[i] & 0xff;
                            int db = lum - (bgl[i] >> 3);
                            if (db > 12 || db < -12) {
                                fg++;
                                if (useColor && colorMatches(planes, px, py, lum)) match++;
                                if (ignN > 0 && ignoredColor(planes, px, py, lum)) ign++;
                            }
                        }
                        if (px > rx0 && labels[i - 1] == -1) { labels[i - 1] = label; queue[tail++] = i - 1; }
                        if (px < rx1 && labels[i + 1] == -1) { labels[i + 1] = label; queue[tail++] = i + 1; }
                        if (py > ry0 && labels[i - w] == -1) { labels[i - w] = label; queue[tail++] = i - w; }
                        if (py < ry1 && labels[i + w] == -1) { labels[i + w] = label; queue[tail++] = i + w; }
                    }
                    int bw = maxx - minx + 1, bh = maxy - miny + 1;
                    float cx = (float) sx / cnt, cy = (float) sy / cnt;
                    boolean ballLike = cnt >= minA && cnt <= maxA && bw <= maxSpan && bh <= maxSpan
                            // a ball (even blurred) is a round-ish lump, not a thin line or a ragged patch
                            // (a fast ball is smeared into a short streak: allow that)
                            && Math.max(bw, bh) <= 6f * Math.min(bw, bh) + 1
                            && cnt >= 0.2f * bw * bh
                            // where the ball just was (background showing again) is not the ball
                            && fg * 2 >= Math.min(cnt, 400)
                            // glove / clothes colour (when the ball colour is set too, only if it fits better)
                            && !(fg >= 3 && ign >= fg * 0.4f && (!useColor || ign > match));
                    if (logOn && cnt >= Math.max(2, minA / 2) && nCand < 12) {
                        lb.append(nCand == 0 ? "" : ",").append('[').append(r3(cx / w)).append(',').append(r3(cy / h)).append(',')
                                .append(cnt).append(',').append(bw).append(',').append(bh).append(',').append(fg).append(',')
                                .append(match).append(',').append(ign).append(',').append(ballLike ? 1 : 0).append(']');
                        nCand++;
                    }
                    if (debugOn && cnt >= Math.max(2, minA / 2)) addDbg(cx, cy, Math.max(bw, bh) / 2f, ballLike ? 1 : 0);
                    if (nc < MAXC && cnt >= Math.max(2, minA / 2)) {
                        cX[nc] = cx;
                        cY[nc] = cy;
                        cN[nc] = cnt;
                        cD[nc] = Math.max(bw, bh);
                        cBall[nc] = ballLike;
                        // 0.8.3: the ball colour only helps. A match makes this lump the preferred one;
                        // no match is not a reason to drop it (a fast ball blurs into the background)
                        cCol[nc] = useColor && fg >= 3 && match >= fg * 0.25f;
                        nc++;
                    }
                }
            }
        }

        track(now, onlyWatch == 1);
        endLog();
    }

    /**
     * Before looking at blobs: after a call, wait for the zone to go quiet; drop frames where a person
     * or the whole picture moved. Returns -1 to stop this frame, 1 to only record it, 0 to judge it.
     */
    private int beforeBlobs(long now, int motion, int coreMotion) {
        int area = (rx1 - rx0 + 1) * (ry1 - ry0 + 1);
        int coreArea = Math.max(1, (Math.min(cx1, rx1) - Math.max(cx0, rx0) + 1) * (Math.min(cy1, ry1) - Math.max(cy0, ry0) + 1));
        boolean onlyWatch = watchOnly;
        watchOnly = false;
        if (holdQuiet && !onlyWatch) {
            // a call was just made: the catcher is still moving or throwing the ball back.
            // Look again only once the area has been still for a moment.
            if (coreMotion <= Math.max(minA * 2, coreArea / 300)) {
                if (quietSince == 0) quietSince = now;
            } else {
                quietSince = 0;
            }
            if ((quietSince != 0 && now - quietSince > QUIET_NS) || now > holdUntil) {
                holdQuiet = false;
            } else {
                tracking = false;
                pts.clear();
                if (!logOn) return -1;
                onlyWatch = true;
            }
        }
        { // share of the picture moving, measured against the narrower 0.8.1 watch area, so widening
          // the watch area for high / wide balls does not water down the 'person passing' check
          float l0 = zw * 0.5f + (ex < -0.3f ? zw * 3f : 0), r0 = zw * 0.5f + (ex > 0.3f ? zw * 3f : 0);
          float u0 = zh * 0.4f + (ey < -0.3f ? zh * 3f : 0), d0 = zh * 0.4f + (ey > 0.3f ? zh * 3f : 0);
          int ax0 = Math.max(1, (int) (zx0 - l0)), ax1 = Math.min(w - 2, (int) (zx1 + r0)), ay0 = Math.max(1, (int) (zy0 - u0)), ay1 = Math.min(h - 2, (int) (zy1 + d0));
          if (gEff > 0) { float into = 0.5f * gEff; if (gateAxis == 1 && gateLow) ay0 = Math.min(ay0, Math.max(1, (int) (into * h))); else if (gateAxis == 1) ay1 = Math.max(ay1, Math.min(h - 2, (int) (h - into * h))); else if (gateLow) ax0 = Math.min(ax0, Math.max(1, (int) (into * w))); else ax1 = Math.max(ax1, Math.min(w - 2, (int) (w - into * w))); }
          lastBusyFrac = motion / (float) Math.max(1, (ax1 - ax0 + 1) * (ay1 - ay0 + 1)); }
        if (!onlyWatch && (coreMotion > coreArea / 4 || motion > area / 3)) {
            // a person or the whole picture moved: not a ball
            if (tracking) reject("큰 움직임(사람)이라 버림");
            tracking = false;
            pts.clear();
            return -1;
        }
        return onlyWatch ? 1 : 0;
    }

    /** Follows the ball through this frame's blobs (cX..cBall, nc) and calls the pitch when it ends. */
    private void track(long now, boolean onlyWatch) {
        // keep last frame's ball-sized lumps, to tell a ball flying out through the edge band
        // (the catcher's throw back) from one flying in
        { float[] t = pX; pX = qX; qX = t; t = pY; pY = qY; qY = t; int[] u = pN; pN = qN; qN = u; pc = qc; qc = 0;
          for (int k = 0; k < nc && qc < qX.length; k++) { qX[qc] = cX[k]; qY[qc] = cY[k]; qN[qc] = cN[k]; qc++; } }
        if (nc >= 10) { busyN[busyNi] = now; busyNi = (busyNi + 1) % busyN.length; }
        if (lastBusyFrac > BUSY_FRAC) { busyA[busyAi] = now; busyAi = (busyAi + 1) % busyA.length; }
        float bestX = 0, bestY = 0, bestScore = Float.MAX_VALUE, bestSize = 0, bestDim = 0;
        // typical size of the ball on this flight so far (median), to tell it from the glove
        float trackSize = 0, trackDim = 0, jumpCap = Float.MAX_VALUE;
        if (tracking && pts.size() >= 2) {
            float[] ss = new float[pts.size()], dd = new float[pts.size()];
            for (int k = 0; k < pts.size(); k++) {
                ss[k] = pts.get(k)[2];
                dd[k] = pts.get(k)[4];
            }
            java.util.Arrays.sort(ss);
            java.util.Arrays.sort(dd);
            trackSize = ss[ss.length / 2];
            trackDim = dd[dd.length / 2];
            // the ball moves about as far each frame as before: a far jump is something else
            float[] a0 = pts.get(0), a1 = pts.get(pts.size() - 1);
            float frames = Math.max(1f, (a1[3] - a0[3]) * Math.max(15f, fps) / 1e9f);
            float avgStep = (float) Math.hypot(a1[0] - a0[0], a1[1] - a0[1]) / frames;
            float gap = Math.max(1f, (now - lastSeen) * Math.max(15f, fps) / 1e9f);
            jumpCap = (avgStep * 2.5f + ballD * 1.2f) * gap;
        }
        boolean found = false;
        float[] last = tracking && !pts.isEmpty() ? pts.get(pts.size() - 1) : null;
        float maxJump = Math.max(zw, zh) * (1.6f + (tracking && lastSeen > 0 ? Math.min(2f, (now - lastSeen) / 33_000_000f) * 0.8f : 0f));
        maxJump = Math.min(maxJump, jumpCap);
        for (int k = 0; k < nc; k++) {
            if (!cBall[k]) continue;
            float cx = cX[k], cy = cY[k];
            int cnt = cN[k], dim = cD[k];
            if (last == null) {
                // a new flight may only start on the pitcher's side, away from the zone:
                // movement that first shows up at the zone (glove, hands) is never a pitch
                if (gateDepth > 0) {
                    if (!inGate(cx, cy)) continue;
                } else {
                    float along = (cx - zcx) * ex + (cy - zcy) * ey;
                    if (along < gStartMin) continue;
                }
                // and with something ball-sized, not an arm. The ball looks bigger when it is
                // nearer the camera than the zone (behind-pitcher view): allow up to 2.5 ball sizes
                if (cnt > ballD * ballD * 4f || dim > ballD * 2.5f) continue;
            } else if (pts.size() >= 2) {
                // the ball keeps its size: a much bigger lump is the glove or a hand taking over
                if (cnt > trackSize * 2.2f + 6 || dim > trackDim * 1.9f + 2) continue;
            }
            float score;
            if (last != null) {
                float dx = cx - last[0], dy = cy - last[1];
                float dist = (float) Math.sqrt(dx * dx + dy * dy);
                if (dist > maxJump) continue;
                score = dist * (cCol[k] ? 0.6f : 1f); // the ball colour wins a close choice
            } else {
                float ideal = ballD * ballD * 0.8f;
                score = 1e6f + Math.abs(cnt - ideal) / ideal - (cCol[k] ? 0.5f : 0f); // nearest to a ball's size
            }
            if (score < bestScore) {
                bestScore = score;
                bestX = cx;
                bestY = cy;
                bestSize = cnt;
                bestDim = dim;
                found = true;
            }
        }

        if (onlyWatch) {
            // resting after a call: only recorded, never judged
            tracking = false;
            pts.clear();
            restLog = true;
            return;
        }
        boolean nearZone = found && bestX >= cx0 && bestX <= cx1 && bestY >= cy0 && bestY <= cy1;
        if (found && tracking && pts.size() >= 2 && nearZone && breaksFlight(bestX, bestY)) {
            // finish() checks that the flight reached the zone
            // the ball stopped (in the glove) or turned back: the pitch ended at the last point.
            // Call it now instead of waiting for the glove to stop moving.
            if (pts.size() >= 2) {
                finish(now, ballD);
                return;
            }
            // too short to be a pitch: drop it, and start again from here only if this is still the pitcher's side
            pts.clear();
            tracking = false;
            if (gateDepth > 0) {
                if (!inGate(bestX, bestY)) found = false;
            } else {
                float along = (bestX - zcx) * ex + (bestY - zcy) * ey;
                if (along < gStartMin) found = false;
            }
        }
        if (found) {
            if (!tracking) {
                tracking = true;
                trackStart = now;
                pts.clear();
                startOutward = false;
                float bAlong = (bestX - zcx) * ex + (bestY - zcy) * ey;
                for (int k = 0; k < pc; k++) {
                    float d = (float) Math.hypot(pX[k] - bestX, pY[k] - bestY);
                    float al = (pX[k] - zcx) * ex + (pY[k] - zcy) * ey;
                    if (d < Math.max(zw, zh) && al < bAlong - ballD * 0.1f && pN[k] < bestSize * 2.5f + 6 && pN[k] * 2.5f + 6 > bestSize) startOutward = true;
                }
            }
            pts.add(new float[]{bestX, bestY, bestSize, (float) (now - trackStart), bestDim});
            if (debugOn) {
                addDbg(bestX, bestY, ballD / 2f, 2);
                for (float[] q : pts) addDbg(q[0], q[1], 1.5f, 3);
            }
            miss = 0;
            lastSeen = now;
            if (now - trackStart > MAX_TRACK_NS) {
                // too long to be a pitch (someone fidgeting near the zone)
                reject("2초 넘게 움직여서 버림");
                tracking = false;
                pts.clear();
            }
        } else if (tracking) {
            miss++;
            // the ball vanished at the zone: it is in the glove. Call it now, before the
            // catcher moves the glove (framing) and the glove is taken for the ball.
            float[] lp = pts.isEmpty() ? null : pts.get(pts.size() - 1);
            boolean atCatch = lp != null && pts.size() >= 2
                    && lp[0] >= zx0 - zw * 0.25f && lp[0] <= zx1 + zw * 0.25f
                    && lp[1] >= zy0 - zh * 0.2f && lp[1] <= zy1 + zh * 0.2f;
            if (atCatch || now - lastSeen > MISS_NS) finish(now, ballD);
        }
    }

    // ---- test-log replay (desktop check only, never used by the app) ----

    long lastNow() {
        return lastNow;
    }

    void replayInit(int w, int h, float fps) {
        this.w = w;
        this.h = h;
        this.fps = fps;
        replay = true;
        zoneSet = true;
        tracking = false;
        pts.clear();
        restUntil = 0;
        holdQuiet = false;
        clearBusy();
    }

    private void clearBusy() {
        java.util.Arrays.fill(busyN, 0);
        java.util.Arrays.fill(busyA, 0);
        lastOutward = Long.MIN_VALUE / 2;
        pc = qc = 0;
    }

    private static int countSince(long[] r, long since) {
        int n = 0;
        for (long t : r) if (t != 0 && t > since) n++;
        return n;
    }

    /** A frame the phone did not write down (phone shaking, or a person moving): nothing is followed through it. */
    void replayGap(long now) {
        lastNow = now;
        if (tracking && now >= restUntil) reject("(기록 없는 프레임: 흔들림·큰 움직임)");
        tracking = false;
        pts.clear();
    }

    /** One frame from the test log: c = rows of x, y (0..1), pixels, boxW, boxH, ballLike (0/1). */
    void replayFrame(long now, int shx, int shy, int motion, int coreMotion, float[][] c) {
        lastNow = now;
        shiftX = shx;
        shiftY = shy;
        if (!geometry()) return;
        boolean rest = now < restUntil;
        if (rest) watchOnly = true;
        int ow = beforeBlobs(now, motion, coreMotion);
        if (ow >= 0) {
            nc = 0;
            for (float[] r : c) {
                if (nc >= MAXC) break;
                cX[nc] = r[0] * w;
                cY[nc] = r[1] * h;
                cN[nc] = (int) r[2];
                cD[nc] = (int) Math.max(r[3], r[4]);
                cBall[nc] = r[5] > 0.5f;
                cCol[nc] = false;
                nc++;
            }
            track(now, ow == 1);
        }
        if (rest) {
            tracking = false;
            pts.clear();
        }
    }

    int trackLen() {
        return tracking ? pts.size() : 0;
    }

    private void endLog() {
        if (!logOn || lb.length() == 0) return;
        lb.append("],\"tk\":").append(tracking ? pts.size() : 0);
        if (restLog) lb.append(",\"rest\":1");
        restLog = false;
        if (tracking && !pts.isEmpty()) {
            float[] q = pts.get(pts.size() - 1);
            lb.append(",\"at\":[").append(r3(q[0] / w)).append(',').append(r3(q[1] / h)).append(']');
        }
        lb.append('}');
        cb.onLog(lb.toString());
        lb.setLength(0);
    }

    static String r3(float v) {
        return String.valueOf(Math.round(v * 1000f) / 1000f);
    }

    private void reject(String reason) {
        why = reason;
        cb.onRejected(reason);
        if (logOn) cb.onLog("{\"ev\":\"reject\",\"t\":" + lastNow + ",\"why\":" + RemoteServer.q(reason) + "}");
    }

    /** Does this new point stop or turn back compared with the flight so far? */
    private boolean breaksFlight(float x, float y) {
        int n = pts.size();
        float[] a = pts.get(0), p = pts.get(n - 2), l = pts.get(n - 1);
        float sx = x - l[0], sy = y - l[1];
        float step = (float) Math.sqrt(sx * sx + sy * sy);
        float lx = l[0] - p[0], ly = l[1] - p[1];
        float lastStep = (float) Math.sqrt(lx * lx + ly * ly);
        float dx = l[0] - a[0], dy = l[1] - a[1];
        float avg = (float) Math.sqrt(dx * dx + dy * dy) / (n - 1);
        if (avg < 1f) return false;
        if (step < 0.3f * avg && step < 0.4f * lastStep) return true; // stopped
        return sx * dx + sy * dy < 0; // turned back
    }

    private void addDbg(float x, float y, float r, int kind) {
        if (4 + dbgN * 4 + 4 > dbg.length) return;
        int o = 4 + dbgN * 4;
        dbg[o] = x / w;
        dbg[o + 1] = y / h;
        dbg[o + 2] = r / w;
        dbg[o + 3] = kind;
        dbgN++;
    }

    /**
     * How far from the zone a flight must first be seen. A pitch comes in from the edge of the
     * picture; the catcher's glove and hands move near the zone, even well above it (0.7.2 test).
     */
    private float startMin(float zcx, float zcy, float ex, float ey, float halfAlong) {
        float edge = Float.MAX_VALUE;
        if (ex > 1e-4f) edge = Math.min(edge, (w - 1 - zcx) / ex);
        if (ex < -1e-4f) edge = Math.min(edge, zcx / -ex);
        if (ey > 1e-4f) edge = Math.min(edge, (h - 1 - zcy) / ey);
        if (ey < -1e-4f) edge = Math.min(edge, zcy / -ey);
        return Math.max(halfAlong * 0.8f, Math.min(halfAlong * 3f, edge * 0.7f));
    }

    /** How far a point is from the band's picture edge, 0..1 of the picture. */
    private float edgeFrac(float x, float y) {
        if (gateAxis == 1) return gateLow ? y / (h - 1) : (h - 1 - y) / (h - 1);
        return gateLow ? x / (w - 1) : (w - 1 - x) / (w - 1);
    }

    private boolean inGate(float x, float y) {
        return edgeFrac(x, y) <= gEff;
    }

    /** Drop the end of the track from where it stopped moving on (ball in the glove, glove moving). */
    private void cutAtStall() {
        int n = pts.size();
        int k = Math.min(3, n - 1);
        float[] p0 = pts.get(0);
        float dx = pts.get(k)[0] - p0[0], dy = pts.get(k)[1] - p0[1];
        float len = (float) Math.hypot(dx, dy);
        if (len < 1e-3f) return;
        dx /= len;
        dy /= len;
        float avg = len / k;
        float[] prog = new float[n];
        for (int i = 0; i < n; i++) prog[i] = (pts.get(i)[0] - p0[0]) * dx + (pts.get(i)[1] - p0[1]) * dy;
        int cut = n;
        for (int i = k; i < n - 3; i++) {
            if (prog[i + 3] - prog[i] < avg * 1.5f) {
                cut = i + 1;
                break;
            }
        }
        int best = 0;
        for (int j = 1; j < cut; j++) if (prog[j] > prog[best]) best = j;
        while (pts.size() > best + 1) pts.remove(pts.size() - 1);
    }

    /** Middle of the stretch of the track that lies inside the box, or null if it never goes in. */
    private float[] crossPoint(float x0, float y0, float x1, float y1) {
        float sx = 0, sy = 0;
        int n = 0;
        boolean was = false;
        for (int i = 1; i < pts.size(); i++) {
            float[] p = pts.get(i - 1), q = pts.get(i);
            for (int k = 0; k <= 10; k++) {
                float fx = p[0] + (q[0] - p[0]) * k / 10f, fy = p[1] + (q[1] - p[1]) * k / 10f;
                boolean in = fx >= x0 && fx <= x1 && fy >= y0 && fy <= y1;
                if (in) {
                    sx += fx;
                    sy += fy;
                    n++;
                    was = true;
                } else if (was) {
                    // only the first pass through the box
                    return new float[]{sx / n, sy / n};
                }
            }
        }
        return n > 0 ? new float[]{sx / n, sy / n} : null;
    }

    /** The last call was a guess (the ball was seen only briefly). */
    volatile boolean lastEstimated;
    /** 0.8.4: the last call's ball hit the floor before the zone (one bounce): always a ball. */
    volatile boolean lastBounce;
    /**
     * 0.8.4, side camera phone only: judge where the flight crosses the middle of the box along the
     * way it flies (the plate seen from the side), worked out between frames, so 30 fps is enough.
     */
    volatile boolean sideJudge;
    /**
     * 1.4.32, side camera only: where the flight's fitted path crosses the plate's front edge (pitcher side)
     * and back edge, in picture units 0..1 {fx, fy, bx, by}, or null when the path could not be drawn through both.
     * Set just before onPitchDetected, on the same thread.
     */
    volatile float[] lastPlanes;

    /**
     * One bounce: seen from the side (the ball crossing the picture sideways), a thrown ball only ever
     * falls faster, so its lowest point is at the end. A ball that goes down, then clearly back up, and
     * turns before reaching the zone, hit the floor. Returns false for flights that come at the camera
     * or straight away from it (up or down the picture), where up and down mix with near and far.
     */
    /** Which way the screen's down is in the picture: 0 +v, 1 -v, 2 +u, 3 -u. */
    volatile int downAxis;

    /** A turn of the picture that puts the screen's down along +y. */
    private float[] turnDown(float u, float v) {
        switch (downAxis) {
            case 1: return new float[]{-u, -v};
            case 2: return new float[]{-v, u};
            case 3: return new float[]{v, -u};
            default: return new float[]{u, v};
        }
    }

    static boolean bounced(List<float[]> p, float zcx, float zcy, float ex, float ey, float halfAlong, float zh, float ballD) {
        int n = p.size();
        if (n < 5 || Math.abs(ex) < Math.abs(ey) * 1.5f) return false;
        int k = -1;
        float maxY = -1e9f;
        for (int i = 1; i <= n - 2; i++) {
            if (p.get(i)[1] > maxY) {
                maxY = p.get(i)[1];
                k = i;
            }
        }
        if (k < 1) return false;
        float minBefore = 1e9f, minAfter = 1e9f;
        for (int i = 0; i < k; i++) minBefore = Math.min(minBefore, p.get(i)[1]);
        for (int i = k + 1; i < n; i++) minAfter = Math.min(minAfter, p.get(i)[1]);
        float need = Math.max(ballD, zh * 0.12f);
        float drop = maxY - minBefore, rise = maxY - minAfter;
        if (drop < need || rise < need) return false;
        if (n - 1 - k < 2 && rise < need * 2f) return false;
        float[] q = p.get(k), e = p.get(n - 1);
        float alongK = (q[0] - zcx) * ex + (q[1] - zcy) * ey;
        float alongE = (e[0] - zcx) * ex + (e[1] - zcy) * ey;
        // turned up before the zone, then kept going toward it
        return alongK > halfAlong * 0.5f && alongE < alongK;
    }

    /** Side camera: where the flight crosses the box's middle along its way, between frames if need be. */
    private float[] sideCross(float zcx, float zcy, float ex, float ey, float halfAlong) {
        int n = pts.size();
        float prevA = Float.NaN;
        for (int i = 0; i < n; i++) {
            float[] q = pts.get(i);
            float a = (q[0] - zcx) * ex + (q[1] - zcy) * ey;
            if (i == 0 && a <= 0) return new float[]{q[0], q[1]};
            if (i > 0 && prevA > 0 && a <= 0) {
                float[] o = pts.get(i - 1);
                float f = prevA / (prevA - a);
                return new float[]{o[0] + (q[0] - o[0]) * f, o[1] + (q[1] - o[1]) * f};
            }
            prevA = a;
        }
        // lost just before the middle: carry the last step on (no further than two box halves)
        if (n >= 2 && prevA > 0 && prevA < halfAlong * 2f) {
            float[] o = pts.get(n - 2), q = pts.get(n - 1);
            float ao = (o[0] - zcx) * ex + (o[1] - zcy) * ey;
            float step = ao - prevA;
            if (step > 1e-3f) {
                float f = prevA / step;
                if (f <= 3f) return new float[]{q[0] + (q[0] - o[0]) * f, q[1] + (q[1] - o[1]) * f};
            }
        }
        return null;
    }
    /**
     * 1.4.32 (원님's idea): the ball's place at the plate's front edge (+halfAlong, the pitcher side) and back
     * edge (-halfAlong). At 30 fps the ball is seldom seen over the plate itself, so a line (a gentle curve when
     * there are enough points) is drawn through the points seen just before and after each edge.
     */
    private float[] sidePlanes(float zcx, float zcy, float ex, float ey, float halfAlong) {
        float[] f = planeAt(zcx, zcy, ex, ey, halfAlong, halfAlong);
        float[] b = planeAt(zcx, zcy, ex, ey, -halfAlong, halfAlong);
        if (f == null || b == null) return null;
        return new float[]{f[0] / w, f[1] / h, b[0] / w, b[1] / h};
    }

    private float[] planeAt(float zcx, float zcy, float ex, float ey, float target, float halfAlong) {
        int n = pts.size();
        if (n < 2 || halfAlong < 1) return null;
        // the four points nearest the edge along the flight
        int m = Math.min(4, n);
        int[] idx = new int[m];
        float[] dist = new float[m];
        java.util.Arrays.fill(dist, Float.MAX_VALUE);
        for (int i = 0; i < n; i++) {
            float[] q = pts.get(i);
            float d = Math.abs((q[0] - zcx) * ex + (q[1] - zcy) * ey - target);
            for (int k = 0; k < m; k++) {
                if (d < dist[k]) {
                    for (int j = m - 1; j > k; j--) {
                        dist[j] = dist[j - 1];
                        idx[j] = idx[j - 1];
                    }
                    dist[k] = d;
                    idx[k] = i;
                    break;
                }
            }
        }
        int before = 0, after = 0;
        double[] a = new double[m], x = new double[m], y = new double[m];
        for (int k = 0; k < m; k++) {
            float[] q = pts.get(idx[k]);
            a[k] = (q[0] - zcx) * ex + (q[1] - zcy) * ey - target;
            x[k] = q[0];
            y[k] = q[1];
            if (a[k] >= 0) before++;
            else after++;
        }
        // all on one side: carry the path on only a short way (about two plate depths)
        if ((before == 0 || after == 0) && dist[0] > halfAlong * 4f) return null;
        // a curve only with points on both sides of the edge; otherwise a straight line
        boolean curve = m >= 4 && before >= 2 && after >= 2;
        double[] cx = fit(a, x, m, curve), cy = fit(a, y, m, curve);
        if (cx == null || cy == null) return null;
        return new float[]{(float) cx[0], (float) cy[0]};
    }

    /** least squares v = c0 + c1 a (+ c2 a^2); null when the points do not spread along the flight */
    private static double[] fit(double[] a, double[] v, int m, boolean curve) {
        int d = curve ? 3 : 2;
        double[][] A = new double[d][d + 1];
        for (int k = 0; k < m; k++) {
            double[] row = curve ? new double[]{1, a[k], a[k] * a[k]} : new double[]{1, a[k]};
            for (int i = 0; i < d; i++) {
                for (int j = 0; j < d; j++) A[i][j] += row[i] * row[j];
                A[i][d] += row[i] * v[k];
            }
        }
        for (int c = 0; c < d; c++) {
            int piv = c;
            for (int r = c + 1; r < d; r++) if (Math.abs(A[r][c]) > Math.abs(A[piv][c])) piv = r;
            if (Math.abs(A[piv][c]) < 1e-9) return curve ? fit(a, v, m, false) : null;
            double[] t = A[c];
            A[c] = A[piv];
            A[piv] = t;
            for (int r = 0; r < d; r++) {
                if (r == c) continue;
                double f = A[r][c] / A[c][c];
                for (int j = c; j <= d; j++) A[r][j] -= f * A[c][j];
            }
        }
        double[] out = new double[d];
        for (int i = 0; i < d; i++) out[i] = A[i][d] / A[i][i];
        return out;
    }

    static boolean ESTIMATE = true;
    static long EST_QUIET_NS = 1_000_000_000L;
    private long lastOutward = Long.MIN_VALUE / 2;
    private float[] pX = new float[64], pY = new float[64], qX = new float[64], qY = new float[64];
    private int[] pN = new int[64], qN = new int[64];
    private int pc, qc;
    /** the flight's first point had a ball just before it, nearer the zone: it was flying out */
    private boolean startOutward;

    /** Replay only: the points of the flight that finish() last looked at (0..1 units, time ms). */
    float[] replayTrack;
    boolean replay;

    /** 1.4.33: sees each frame's small grey picture (w x h, this class's half size), on the camera thread */
    interface FrameTap {
        void onLuma(byte[] luma, int w, int h, long t);
    }

    volatile FrameTap tap;
    /** 1.4.33: when each point of the last called flight was seen (camera clock) */
    volatile long[] lastTrackTimes;

    private void finish(long now, float ballD) {
        tracking = false;
        if (replay) {
            replayTrack = new float[pts.size() * 4];
            for (int i = 0; i < pts.size(); i++) {
                float[] q = pts.get(i);
                replayTrack[i * 4] = q[0] / w;
                replayTrack[i * 4 + 1] = q[1] / h;
                replayTrack[i * 4 + 2] = q[2];
                replayTrack[i * 4 + 3] = q[3] / 1e6f;
            }
        }
        if (pts.size() < 2) {
            reject("한 번만 보여서 버림");
            pts.clear();
            return;
        }
        long since = now - BUSY_NS;
        // a person passing = much of the picture moving (a share, so it fits any zone size / view);
        // many small lumps alone is often just the catcher reaching for the ball
        if (countSince(busyA, since) >= BUSY_AREA) {
            reject("화면 앞이 가려져서 버림");
            pts.clear();
            return;
        }
        {   // something flew away from the zone (the catcher throwing the ball back)
            float[] f0 = pts.get(0), f1 = pts.get(pts.size() - 1);
            float o0 = (f0[0] - zcx) * ex + (f0[1] - zcy) * ey, o1 = (f1[0] - zcx) * ex + (f1[1] - zcy) * ey;
            if (o1 - o0 > halfAlong * 0.5f) lastOutward = now;
        }
        // after the catch the glove often carries on (framing): keep the flight only up to where it stopped
        if (pts.size() >= 5) cutAtStall();
        float path = 0;
        for (int i = 1; i < pts.size(); i++) {
            float dx = pts.get(i)[0] - pts.get(i - 1)[0];
            float dy = pts.get(i)[1] - pts.get(i - 1)[1];
            path += (float) Math.sqrt(dx * dx + dy * dy);
        }
        int lv = level;
        boolean hiFps = fps >= 50;
        // a real pitch at 60 fps gave 5 or more points in every test recording
        int need = lv == LV_STRICT ? (hiFps ? 4 : 3) : lv == LV_NORMAL ? (hiFps ? 3 : 2) : 2;
        // A ball seen only twice: a fast one, or one crossing a busy background (0.8.0 test: 2 of 14
        // pitches). Still a pitch when it starts at the edge and jumps well toward the zone: call it,
        // marked as a guess, rather than leave the pitch without a call.
        boolean est = false;
        if (pts.size() < need && gateDepth > 0 && ESTIMATE) {
            float[] p0 = pts.get(0), p1 = pts.get(pts.size() - 1);
            float a0 = (p0[0] - zcx) * ex + (p0[1] - zcy) * ey, a1 = (p1[0] - zcx) * ex + (p1[1] - zcy) * ey;
            // not right after the catcher threw the ball back (its flight up toward the edge)
            est = inGate(p0[0], p0[1]) && a0 - a1 >= halfAlong * 1.5f && a1 <= halfAlong * 3f
                    && now - lastOutward > EST_QUIET_NS && !startOutward
                    && (a0 - a1) >= 0.7f * (float) Math.hypot(p1[0] - p0[0], p1[1] - p0[1]);
        }
        lastEstimated = est;
        if (startOutward && pts.size() <= 2) {
            reject("돌려주는 공(바깥으로 나가던 공)이라 버림");
            pts.clear();
            return;
        }
        if (!est && (pts.size() < need || path < ballD * 0.8f)) {
            reject(pts.size() < need ? "점 " + pts.size() + "개뿐이라 버림(" + need + "개 필요)" : "조금만 움직여서 버림");
            pts.clear();
            return;
        }
        // a thrown ball travels on a fairly straight line, steadily one way
        float[] a = pts.get(0), z = pts.get(pts.size() - 1);
        float disp = (float) Math.sqrt((z[0] - a[0]) * (z[0] - a[0]) + (z[1] - a[1]) * (z[1] - a[1]));
        if (disp < path * (lv == LV_STRICT ? 0.5f : lv == LV_LENIENT ? 0.3f : 0.4f)) {
            reject("곧게 날아가지 않아서 버림");
            pts.clear();
            return;
        }
        int back = 0;
        for (int i = 2; i < pts.size(); i++) {
            float ux = pts.get(i - 1)[0] - pts.get(i - 2)[0], uy = pts.get(i - 1)[1] - pts.get(i - 2)[1];
            float vx = pts.get(i)[0] - pts.get(i - 1)[0], vy = pts.get(i)[1] - pts.get(i - 1)[1];
            if (ux * vx + uy * vy < 0) back++;
        }
        if (back > 2) {
            // a clean flight that ends in glove jitter: keep it up to the first turn
            int fb = pts.size();
            for (int i = 2; i < pts.size(); i++) {
                float ux = pts.get(i - 1)[0] - pts.get(i - 2)[0], uy = pts.get(i - 1)[1] - pts.get(i - 2)[1];
                float vx = pts.get(i)[0] - pts.get(i - 1)[0], vy = pts.get(i)[1] - pts.get(i - 1)[1];
                if (ux * vx + uy * vy < 0) {
                    fb = i;
                    break;
                }
            }
            while (pts.size() > fb) pts.remove(pts.size() - 1);
            if (pts.size() < 4) {
                reject("방향이 바뀌어서 버림");
                pts.clear();
                return;
            }
            path = 0;
            for (int i = 1; i < pts.size(); i++) {
                float dx = pts.get(i)[0] - pts.get(i - 1)[0];
                float dy = pts.get(i)[1] - pts.get(i - 1)[1];
                path += (float) Math.sqrt(dx * dx + dy * dy);
            }
            a = pts.get(0);
            z = pts.get(pts.size() - 1);
        }
        // a pitch comes from the pitcher's side all the way to the zone, and fast
        float zcx = (zu0 + zu1) * 0.5f * w, zcy = (zv0 + zv1) * 0.5f * h;
        float zw = (zu1 - zu0) * w, zh = (zv1 - zv0) * h;
        float ex = entryU * w, ey = entryV * h;
        float el = (float) Math.hypot(ex, ey);
        ex /= el;
        ey /= el;
        float halfAlong = Math.abs(ex) * zw / 2f + Math.abs(ey) * zh / 2f;
        float aAlong = (a[0] - zcx) * ex + (a[1] - zcy) * ey;
        float zAlong = (z[0] - zcx) * ex + (z[1] - zcy) * ey;
        if (gateDepth > 0 ? !inGate(a[0], a[1]) : aAlong < startMin(zcx, zcy, ex, ey, halfAlong)) {
            reject(gateDepth > 0 ? "입구 띠에서 시작하지 않아서 버림(글러브·손)" : "존 근처에서 시작한 움직임(글러브·손)이라 버림");
            pts.clear();
            return;
        }
        if (aAlong - zAlong < halfAlong * 0.5f) {
            reject("투수 쪽에서 존 쪽으로 오지 않아서 버림");
            pts.clear();
            return;
        }
        // a ball caught above (or beside) the zone is a ball; only one lost far from it is dropped
        boolean far = zAlong > halfAlong * (lv == LV_LENIENT ? 4f : 3f);
        if (far && !est) {
            // 0.8.3: a flight from the pitcher's side that follows a smooth curve (4+ points) is a ball
            // thrown far wide or high, not a hand or a glove: call it (a ball, marked as a guess)
            float tm = trajMiss(pts);
            if (tm >= 0 && tm <= ballD * 0.6f) {
                est = true;
                lastEstimated = true;
                far = false;
            }
        }
        if (far) {
            reject("존까지 오지 않아서 버림");
            pts.clear();
            return;
        }
        float secs = Math.max(1f / 120f, (pts.get(pts.size() - 1)[3] - pts.get(0)[3]) / 1e9f);
        float zs = Math.max(zw, zh);
        if (!est && path / secs < zs * MIN_SPEED[lv == LV_STRICT ? 0 : lv == LV_LENIENT ? 2 : 1]) {
            reject("느리게 움직여서 버림(손·글러브)");
            pts.clear();
            return;
        }
        // a pitch flies away from the camera, so it gets smaller; a ball coming back gets bigger
        if (!est && pts.size() >= 4) {
            int half = pts.size() / 2;
            float s0 = 0, s1 = 0;
            for (int i = 0; i < half; i++) s0 += pts.get(i)[2];
            for (int i = pts.size() - half; i < pts.size(); i++) s1 += pts.get(i)[2];
            if (s1 > s0 * MAX_GROW[lv == LV_STRICT ? 0 : lv == LV_LENIENT ? 2 : 1]) {
                reject("점점 커지는 공(다가오는 공)이라 버림");
                pts.clear();
                return;
            }
        }
        if (downAxis == 0) lastBounce = bounced(pts, zcx, zcy, ex, ey, halfAlong, zh, ballD);
        else {
            // the picture is turned on the screen (0.8.5: phone upside down or standing up): look at the
            // flight with the screen's down as down, turning every point the same way
            List<float[]> rp = new ArrayList<float[]>(pts.size());
            for (float[] q : pts) rp.add(turnDown(q[0], q[1]));
            float[] zc = turnDown(zcx, zcy), ev = turnDown(ex, ey);
            lastBounce = bounced(rp, zc[0], zc[1], ev[0], ev[1], halfAlong, zh, ballD);
        }
        float[] end = pts.get(pts.size() - 1);
        lastPlanes = null;
        if (sideJudge) {
            float[] sc = sideCross(zcx, zcy, ex, ey, halfAlong);
            if (sc != null) end = sc;
            lastPlanes = sidePlanes(zcx, zcy, ex, ey, halfAlong);
        } else if (judgeCross) {
            // where the flight passed through the zone box (the middle of the part inside it);
            // a flight that never touched the box is judged where it ended
            float[] cp = crossPoint(zcx - zw / 2f, zcy - zh / 2f, zcx + zw / 2f, zcy + zh / 2f);
            if (cp != null) end = cp;
        }
        float[] track = new float[pts.size() * 2];
        long[] trackT = new long[pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            track[i * 2] = pts.get(i)[0] / w;
            track[i * 2 + 1] = pts.get(i)[1] / h;
            trackT[i] = trackStart + (long) pts.get(i)[3];
        }
        lastTrackTimes = trackT; // 1.4.33: for the pitching replay, same thread, read just after this call
        lastFlightStart = lastFlightEnd = 0;
        lastFlightFps = 0;
        SpeedMeter spd = speed;
        if (spd != null && !replay) {
            // 1.4.0: only reads the track; nothing above (the call) depends on it
            int n = pts.size();
            float[] xs = new float[n], ys = new float[n];
            long[] tt = new long[n];
            for (int i = 0; i < n; i++) {
                xs[i] = pts.get(i)[0];
                ys[i] = pts.get(i)[1];
                tt[i] = trackStart + (long) pts.get(i)[3];
            }
            try {
                long st = spd.measure(xs, ys, tt, n, ballD);
                if (st > 0) {
                    lastFlightStart = st;
                    lastFlightEnd = tt[n - 1];
                    lastFlightFps = spd.fpsBetween(Math.min(st, tt[0]), tt[n - 1]);
                }
            } catch (RuntimeException ignored) {
            }
        }
        pts.clear();
        restUntil = now + REST_NS;
        holdQuiet = true;
        quietSince = 0;
        holdUntil = restUntil + HOLD_MAX_NS;
        armUntil = 0;
        why = null;
        if (logOn) cb.onLog("{\"ev\":\"call\",\"t\":" + now + ",\"u\":" + r3(end[0] / w) + ",\"v\":" + r3(end[1] / h) + ",\"n\":" + (track.length / 2)
                + (lastBounce ? ",\"bounce\":1" : "") + "}");
        cb.onPitchDetected(end[0] / w, end[1] / h, track);
    }
}
