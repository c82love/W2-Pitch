package com.w2.pitch;

import android.graphics.PointF;

import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.android.gms.tasks.Task;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

/**
 * 1.4.0: a rough pitch speed, for fun (about ±5 km/h).
 * <p>
 * Speed = pitching distance ÷ flight time. The flight ends where the judging track ends (the catch at the
 * plate). Where it starts depends on the setting:
 * <ul>
 * <li>공이 처음 보일 때 (default): the judging only looks near the zone, so after a call this class looks back
 * through the last second of small pictures it kept, following the ball toward the pitcher frame by frame,
 * until it is lost or melts into the pitcher's arm. The earliest frame it is still seen in is the start.</li>
 * <li>투수 팔 동작: the person engine (ML Kit, about 15 times a second) follows the pitcher's wrists; the
 * moment the faster wrist moves fastest, just before the ball is first seen, is the release.</li>
 * </ul>
 * None of this changes the judging: it only reads the track after the call.
 * <p>
 * Camera thread for {@link #push} and {@link #measure}.
 */
final class SpeedMeter {
    /** how many small pictures are kept (about 1.3 s at 120 fps) */
    private static final int CAP = 160;
    private int sw, sh;
    private byte[][] ring;
    private final long[] ts = new long[CAP];
    private int head = -1, count;

    /** 1 = start at the pitcher's arm (the person engine runs), 0 = when the ball is first seen */
    volatile int startMode;
    /** sensor picture to upright, for the person engine */
    volatile int rotation;

    // the person engine (only for startMode 1)
    private PoseDetector pose;
    private volatile boolean poseBusy;
    private long lastPoseAt;
    private byte[] nv21;
    private static final int POSE_CAP = 48;
    private final long[] pT = new long[POSE_CAP];
    private final float[] pL = new float[POSE_CAP * 2], pR = new float[POSE_CAP * 2];
    private int pHead = -1, pCount;

    /** after measure(): how the start was found (0 ball first seen, 1 arm, 2 the ball reached the hand) */
    int lastStartKind;

    /** Camera thread: the detector's half-size luma picture of this frame. */
    void push(byte[] luma, int w, int h, long t) {
        int nw = w / 2, nh = h / 2;
        if (ring == null || nw != sw || nh != sh) {
            sw = nw;
            sh = nh;
            ring = new byte[CAP][sw * sh];
            head = -1;
            count = 0;
        }
        head = (head + 1) % CAP;
        byte[] d = ring[head];
        for (int y = 0; y < sh; y++) {
            int src = (y * 2) * w, dst = y * sw;
            for (int x = 0; x < sw; x++) d[dst + x] = luma[src + x * 2];
        }
        ts[head] = t;
        if (count < CAP) count++;
        if (startMode == 1) offerPose(luma, w, h, t);
    }

    void close() {
        PoseDetector p = pose;
        pose = null;
        if (p != null) {
            try {
                p.close();
            } catch (Exception ignored) {
            }
        }
        ring = null;
    }

    /** frames per second the camera really delivered between t0 and t1 (ns) */
    float fpsBetween(long t0, long t1) {
        if (count < 2 || t1 <= t0) return 0;
        int n = 0;
        for (int k = 0; k < count; k++) {
            long t = ts[(head - k + CAP) % CAP];
            if (t >= t0 && t <= t1) n++;
        }
        return n <= 1 ? 0 : (n - 1) / ((t1 - t0) / 1e9f);
    }

    /**
     * Camera thread, right after a call. xs, ys: the track in the detector's half-size picture; tt: each
     * point's time (ns). ballD: the ball's size there. Returns the flight's start time (ns), or 0 when it
     * can't tell.
     */
    long measure(float[] xs, float[] ys, long[] tt, int n, float ballD) {
        lastStartKind = 0;
        if (n < 3 || ring == null || count < 10) return 0;
        long tFirst = tt[0];
        long tBack = backTrack(xs, ys, tt, n, ballD);
        long start = tBack > 0 ? tBack : tFirst;
        if (startMode == 1) {
            long rel = releaseFromPose(start);
            if (rel > 0) {
                lastStartKind = 1;
                return rel;
            }
        }
        return start;
    }

    // ------------------------------------------------------------------ following the ball back in time

    private boolean reachedHand;

    private long backTrack(float[] xs, float[] ys, long[] tt, int n, float ballD) {
        reachedHand = false;
        // the ball's speed in the picture over the first few points (small-picture pixels per ns)
        int k = Math.min(4, n - 1);
        double dtk = tt[k] - tt[0];
        if (dtk <= 0) return 0;
        double vx = (xs[k] - xs[0]) / 2.0 / dtk, vy = (ys[k] - ys[0]) / 2.0 / dtk;
        double bx = xs[0] / 2.0, by = ys[0] / 2.0;
        double bd = Math.max(1.5, ballD / 2.0);
        // the small picture taken at the first track point
        int at = -1;
        long best = Long.MAX_VALUE;
        for (int q = 0; q < count; q++) {
            int i = (head - q + CAP) % CAP;
            long d = Math.abs(ts[i] - tt[0]);
            if (d < best) {
                best = d;
                at = q;
            }
        }
        if (at < 0 || best > 20_000_000L) return 0;
        long found = 0;
        int misses = 0;
        long tPrev = tt[0];
        double ballArea = Math.max(4, bd * bd);
        for (int q = at + 1; q + 1 < count; q++) {
            int i = (head - q + CAP) % CAP, newer = (head - q + 1 + CAP) % CAP, older = (head - q - 1 + CAP) % CAP;
            long t = ts[i];
            if (tPrev - t > 60_000_000L || tt[0] - t > 1_500_000_000L) break;
            double dt = t - tPrev; // negative
            double px = bx + vx * dt, py = by + vy * dt;
            double step = Math.hypot(vx * dt, vy * dt);
            int r = (int) Math.ceil(Math.max(bd * 3, step * 1.8 + bd * 2));
            if (px < -r || py < -r || px > sw + r || py > sh + r) break;
            float[] hit = blob(ring[i], ring[newer], ring[older], (int) px, (int) py, r, bd);
            if (hit == null) {
                if (++misses > 3) break;
                bx = px;
                by = py;
                tPrev = t;
                continue;
            }
            if (hit[2] > ballArea * 7) {
                // a big moving lump: the pitcher's hand and arm. The ball left it about here.
                reachedHand = true;
                found = t;
                break;
            }
            // must lie roughly on the way back (not some other movement beside it)
            double ax = hit[0] - bx, ay = hit[1] - by;
            double back = -(ax * vx + ay * vy) / Math.max(1e-12, Math.hypot(vx, vy));
            if (back < -bd * 2) {
                if (++misses > 3) break;
                bx = px;
                by = py;
                tPrev = t;
                continue;
            }
            misses = 0;
            // update the picture speed gently (it changes with distance)
            double nvx = (bx - hit[0]) / -dt, nvy = (by - hit[1]) / -dt;
            vx = vx * 0.6 + nvx * 0.4;
            vy = vy * 0.6 + nvy * 0.4;
            bx = hit[0];
            by = hit[1];
            tPrev = t;
            found = t;
            if (hit[0] < 1 || hit[1] < 1 || hit[0] > sw - 2 || hit[1] > sh - 2) break;
        }
        if (reachedHand) lastStartKind = 2;
        return found;
    }

    /**
     * The moving lump nearest (cx, cy) in frame f: the part that differs from both the frame before and
     * the frame after (so only where it is now). Returns x, y, area in small-picture pixels, or null.
     */
    private float[] blob(byte[] f, byte[] a, byte[] b, int cx, int cy, int r, double bd) {
        int x0 = Math.max(1, cx - r), x1 = Math.min(sw - 2, cx + r), y0 = Math.max(1, cy - r), y1 = Math.min(sh - 2, cy + r);
        if (x1 <= x0 || y1 <= y0) return null;
        int peak = 0, pxi = -1, pyi = -1;
        double bestScore = -1;
        for (int y = y0; y <= y1; y++) {
            int row = y * sw;
            for (int x = x0; x <= x1; x++) {
                int v = f[row + x] & 255;
                int d = Math.min(Math.abs(v - (a[row + x] & 255)), Math.abs(v - (b[row + x] & 255)));
                if (d < 14) continue;
                // nearer the expected place wins a little
                double dist = Math.hypot(x - cx, y - cy) / (r + 1.0);
                double sc = d * (1.2 - 0.5 * dist);
                if (sc > bestScore) {
                    bestScore = sc;
                    peak = d;
                    pxi = x;
                    pyi = y;
                }
            }
        }
        if (pxi < 0) return null;
        int thr = Math.max(10, peak / 2);
        int rr = (int) Math.ceil(Math.max(3, bd * 4));
        double sx = 0, sy = 0;
        int n = 0;
        for (int y = Math.max(1, pyi - rr); y <= Math.min(sh - 2, pyi + rr); y++) {
            int row = y * sw;
            for (int x = Math.max(1, pxi - rr); x <= Math.min(sw - 2, pxi + rr); x++) {
                int v = f[row + x] & 255;
                int d = Math.min(Math.abs(v - (a[row + x] & 255)), Math.abs(v - (b[row + x] & 255)));
                if (d >= thr) {
                    sx += x;
                    sy += y;
                    n++;
                }
            }
        }
        if (n == 0) return null;
        // a lump that fills the whole box around the peak is bigger than the box: count it as big
        double boxArea = (2 * rr + 1.0) * (2 * rr + 1.0);
        float area = n > boxArea * 0.5 ? (float) (n * 4) : n;
        return new float[]{(float) (sx / n), (float) (sy / n), area};
    }

    // ------------------------------------------------------------------ the pitcher's arm (person engine)

    private void offerPose(byte[] luma, int w, int h, long t) {
        if (poseBusy || t - lastPoseAt < 60_000_000L) return;
        if (pose == null) {
            try {
                pose = PoseDetection.getClient(new PoseDetectorOptions.Builder()
                        .setDetectorMode(PoseDetectorOptions.STREAM_MODE).build());
            } catch (Throwable e) {
                startMode = 0;
                return;
            }
        }
        lastPoseAt = t;
        int need = w * h * 3 / 2;
        if (nv21 == null || nv21.length != need) {
            nv21 = new byte[need];
            java.util.Arrays.fill(nv21, w * h, need, (byte) 128);
        }
        System.arraycopy(luma, 0, nv21, 0, w * h);
        final int rot = rotation;
        final boolean side = rot == 90 || rot == 270;
        final float uw = side ? h : w, uh = side ? w : h;
        final long tf = t;
        poseBusy = true;
        try {
            Task<Pose> task = pose.process(InputImage.fromByteArray(nv21, w, h, rot, InputImage.IMAGE_FORMAT_NV21));
            task.addOnSuccessListener(new OnSuccessListener<Pose>() {
                public void onSuccess(Pose p) {
                    PoseLandmark l = p.getPoseLandmark(PoseLandmark.LEFT_WRIST), r = p.getPoseLandmark(PoseLandmark.RIGHT_WRIST);
                    if (l == null || r == null) return;
                    PointF a = l.getPosition(), b = r.getPosition();
                    synchronized (SpeedMeter.this) {
                        pHead = (pHead + 1) % POSE_CAP;
                        pT[pHead] = tf;
                        pL[pHead * 2] = a.x / uh;
                        pL[pHead * 2 + 1] = a.y / uh;
                        pR[pHead * 2] = b.x / uh;
                        pR[pHead * 2 + 1] = b.y / uh;
                        if (pCount < POSE_CAP) pCount++;
                    }
                }
            });
            task.addOnCompleteListener(new OnCompleteListener<Pose>() {
                public void onComplete(Task<Pose> tk) {
                    poseBusy = false;
                }
            });
        } catch (Throwable e) {
            poseBusy = false;
        }
    }

    /** The moment the faster wrist moved fastest in the 0.8 s before the ball was first seen, or 0. */
    private synchronized long releaseFromPose(long seen) {
        if (pCount < 3) return 0;
        double bestV = 0;
        long bestT = 0;
        for (int k = 0; k + 1 < pCount; k++) {
            int i = (pHead - k + POSE_CAP) % POSE_CAP, j = (pHead - k - 1 + POSE_CAP) % POSE_CAP;
            long t1 = pT[i], t0 = pT[j];
            if (t1 > seen + 30_000_000L || t1 <= t0) continue;
            if (seen - t1 > 800_000_000L) break;
            double dt = (t1 - t0) / 1e9;
            double vl = Math.hypot(pL[i * 2] - pL[j * 2], pL[i * 2 + 1] - pL[j * 2 + 1]) / dt;
            double vr = Math.hypot(pR[i * 2] - pR[j * 2], pR[i * 2 + 1] - pR[j * 2 + 1]) / dt;
            double v = Math.max(vl, vr);
            if (v > bestV) {
                bestV = v;
                bestT = (t0 + t1) / 2;
            }
        }
        // a real throw moves the wrist well over a body height per second
        return bestV > 1.2 ? bestT : 0;
    }
}
