package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.OutputStreamWriter;
import java.util.Arrays;
import java.util.Locale;

/**
 * 1.1.3: the user's own pitcher video with the green background taken out, so the pitcher stands
 * on the drawn mound. Frames are cut out once in the pitcher setup and kept only inside the app
 * on this phone (filesDir/vidkey); the video itself is never copied anywhere else.
 *
 * Only the biggest piece of each cut-out is kept, so once the ball leaves the hand it disappears
 * from the video and the app's own ball takes over. If the ball still touches the body in a frame
 * (the picture suddenly gets bigger), the frame before is used instead.
 */
final class VidSprite {
    static final float FPS = 24f;
    static final int BEFORE_MS = 2200, AFTER_MS = 1500;
    static final int SRC_H = 360;
    /** green removal: weak, normal, strong */
    static final int[][] LEVELS = {{10, 22}, {4, 14}, {1, 9}};
    static final String[] LEVEL_NAMES = {"약하게", "보통", "세게"};

    int n, startMs, relMs, srcW, srcH;
    float footX, footY, tall, handX, handY;
    Bitmap[] frames;
    int[] ox, oy;

    private final RectF dst = new RectF();
    private final Paint fp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] tmp = new float[3];

    interface Progress {
        void at(int done, int total);
    }

    static File dir(Context c) {
        return new File(c.getFilesDir(), "vidkey");
    }

    /** the same video, release and hand as when the frames were made */
    static String stamp(String uri, int rel, float hx, float hy, int level) {
        return uri + "|" + rel + "|" + String.format(Locale.US, "%.4f|%.4f", hx, hy) + "|" + level;
    }

    static boolean ready(Context c, String stamp) {
        String[] m = readMeta(c);
        return m != null && m.length > 0 && stamp.equals(m[0]);
    }

    static void clear(Context c) {
        File d = dir(c);
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    private static String[] readMeta(Context c) {
        File f = new File(dir(c), "meta.txt");
        if (!f.exists()) return null;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String a = r.readLine(), b = r.readLine();
            r.close();
            return a == null || b == null ? null : new String[]{a, b};
        } catch (Exception e) {
            return null;
        }
    }

    /** loads the frames made earlier, or null when they are missing or for another video */
    static VidSprite load(Context c, String stamp) {
        String[] m = readMeta(c);
        if (m == null || !stamp.equals(m[0])) return null;
        try {
            String[] v = m[1].split(",");
            VidSprite s = new VidSprite();
            int k = 0;
            s.n = Integer.parseInt(v[k++]);
            s.startMs = Integer.parseInt(v[k++]);
            s.relMs = Integer.parseInt(v[k++]);
            s.srcW = Integer.parseInt(v[k++]);
            s.srcH = Integer.parseInt(v[k++]);
            s.footX = Float.parseFloat(v[k++]);
            s.footY = Float.parseFloat(v[k++]);
            s.tall = Float.parseFloat(v[k++]);
            s.handX = Float.parseFloat(v[k++]);
            s.handY = Float.parseFloat(v[k++]);
            if (s.n <= 0 || s.tall <= 4) return null;
            s.frames = new Bitmap[s.n];
            s.ox = new int[s.n];
            s.oy = new int[s.n];
            for (int i = 0; i < s.n; i++) {
                s.ox[i] = Integer.parseInt(v[k++]);
                s.oy[i] = Integer.parseInt(v[k++]);
                int same = Integer.parseInt(v[k++]);
                if (same >= 0 && same < i) {
                    s.frames[i] = s.frames[same];
                    continue;
                }
                s.frames[i] = BitmapFactory.decodeFile(new File(dir(c), String.format(Locale.US, "f%03d.png", i)).getPath());
                if (s.frames[i] == null) return null;
            }
            return s;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** seconds from the first frame to the ball leaving the hand */
    float releaseDelay() {
        return (relMs - startMs) / 1000f;
    }

    float length() {
        return (n - 1) / FPS;
    }

    /**
     * Draws the frame for t seconds after the first frame, feet on the mound, as tall as the
     * drawn pitcher. handOut gets where the hand is on the screen at the release.
     */
    void draw(Canvas c, PitcherFigure.Projector pr, float t, float boost, float[] handOut) {
        int i = Math.max(0, Math.min(n - 1, Math.round(t * FPS)));
        pr.project(0, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, tmp);
        float fx = tmp[0], fy = tmp[1], ppm = tmp[2] * boost;
        float s = Model3D.TALL * ppm / tall;
        sp.setColor(0x55000000);
        c.drawOval(fx - 0.6f * ppm, fy - 0.11f * ppm, fx + 0.6f * ppm, fy + 0.11f * ppm, sp);
        Bitmap b = frames[i];
        if (b != null) {
            dst.set(fx + (ox[i] - footX) * s, fy + (oy[i] - footY) * s, 0, 0);
            dst.right = dst.left + b.getWidth() * s;
            dst.bottom = dst.top + b.getHeight() * s;
            c.drawBitmap(b, null, dst, fp);
        }
        if (handOut != null) {
            handOut[0] = fx + (handX - footX) * s;
            handOut[1] = fy + (handY - footY) * s;
        }
    }

    // ---------------------------------------------------------------- making the frames

    /**
     * Cuts the frames out of the video (slow: run it off the main thread). Returns null when all
     * went well, else a short reason for the user.
     */
    static String build(Context c, Uri uri, String stamp, int relMs, float hx, float hy, int level, Progress prog) {
        final MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, uri);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            int len = d == null ? 0 : Integer.parseInt(d);
            return build(c, new Frames() {
                public Bitmap at(long us) {
                    return grab(r, us);
                }
            }, len, stamp, relMs, hx, hy, level, prog);
        } catch (Exception e) {
            return "영상을 열지 못했어요";
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** where the video frames come from (the phone's decoder; a test can give its own) */
    interface Frames {
        Bitmap at(long us);
    }

    static String build(Context c, Frames src0, int len, String stamp, int relMs, float hx, float hy, int level, Progress prog) {
        try {
            int start = Math.max(0, relMs - BEFORE_MS), end = Math.min(len > 0 ? len : relMs + AFTER_MS, relMs + AFTER_MS);
            int n = Math.max(2, (int) ((end - start) * FPS / 1000f) + 1);
            int[] lv = LEVELS[Math.max(0, Math.min(2, level))];
            File dir = dir(c);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            clear(c);
            int[] ox = new int[n], oy = new int[n], same = new int[n], area = new int[n];
            Arrays.fill(same, -1);
            int sw = 0, shh = 0;
            float footX = 0, footY = 0, tall = 0;
            int relIdx = Math.round((relMs - start) * FPS / 1000f);
            for (int i = 0; i < n; i++) {
                long us = (long) (start + i * 1000f / FPS) * 1000L;
                Bitmap src = src0.at(us);
                if (src == null) {
                    if (i == 0) return "영상에서 그림을 꺼내지 못했어요";
                    same[i] = same[i - 1] >= 0 ? same[i - 1] : i - 1;
                    ox[i] = ox[i - 1];
                    oy[i] = oy[i - 1];
                    area[i] = area[i - 1];
                    if (prog != null) prog.at(i + 1, n);
                    continue;
                }
                int w = src.getWidth(), h = src.getHeight();
                sw = w;
                shh = h;
                int[] px = new int[w * h];
                src.getPixels(px, 0, w, 0, 0, w, h);
                src.recycle();
                int[] box = new int[4];
                int a = key(px, w, h, lv[0], lv[1], box);
                if (a < 50) {
                    if (i == 0) return "초록 배경에서 사람을 찾지 못했어요. 세기를 약하게 해 보세요";
                    same[i] = same[i - 1] >= 0 ? same[i - 1] : i - 1;
                    ox[i] = ox[i - 1];
                    oy[i] = oy[i - 1];
                    area[i] = area[i - 1];
                    if (prog != null) prog.at(i + 1, n);
                    continue;
                }
                // the ball still touching the body: the picture suddenly grows, so use the one before
                if (i >= 5 && i >= relIdx - 1) {
                    int[] last = new int[5];
                    for (int k = 0; k < 5; k++) last[k] = area[i - 1 - k];
                    Arrays.sort(last);
                    if (a > 1.35f * last[2]) {
                        same[i] = same[i - 1] >= 0 ? same[i - 1] : i - 1;
                        ox[i] = ox[i - 1];
                        oy[i] = oy[i - 1];
                        area[i] = area[i - 1];
                        if (prog != null) prog.at(i + 1, n);
                        continue;
                    }
                }
                area[i] = a;
                if (i == 0) {
                    // the feet: the bottom of the cut-out; his height: top to bottom
                    int yb = box[3], yt = box[1];
                    long sx = 0;
                    int cnt = 0;
                    for (int y = Math.max(yt, yb - 6); y <= yb; y++)
                        for (int x = box[0]; x <= box[2]; x++)
                            if ((px[y * w + x] >>> 24) > 100) {
                                sx += x;
                                cnt++;
                            }
                    footX = cnt > 0 ? sx / (float) cnt : (box[0] + box[2]) / 2f;
                    footY = yb;
                    tall = yb - yt;
                }
                int bw = box[2] - box[0] + 1, bh = box[3] - box[1] + 1;
                Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                out.setPixels(px, box[1] * w + box[0], w, 0, 0, bw, bh);
                FileOutputStream fo = new FileOutputStream(new File(dir, String.format(Locale.US, "f%03d.png", i)));
                out.compress(Bitmap.CompressFormat.PNG, 100, fo);
                fo.close();
                out.recycle();
                ox[i] = box[0];
                oy[i] = box[1];
                if (prog != null) prog.at(i + 1, n);
            }
            if (tall < 20) return "사람이 너무 작게 잡혔어요";
            StringBuilder sb = new StringBuilder();
            sb.append(n).append(',').append(start).append(',').append(relMs).append(',').append(sw).append(',').append(shh).append(',')
                    .append(footX).append(',').append(footY).append(',').append(tall).append(',')
                    .append(hx * sw).append(',').append(hy * shh);
            for (int i = 0; i < n; i++) sb.append(',').append(ox[i]).append(',').append(oy[i]).append(',').append(same[i]);
            OutputStreamWriter wr = new OutputStreamWriter(new FileOutputStream(new File(dir, "meta.txt")), "UTF-8");
            wr.write(stamp + "\n" + sb + "\n");
            wr.close();
            return null;
        } catch (OutOfMemoryError e) {
            clear(c);
            return "메모리가 모자라요";
        } catch (Exception e) {
            clear(c);
            return "영상을 처리하지 못했어요";
        }
    }

    private static Bitmap grab(MediaMetadataRetriever r, long us) {
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                String ws = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String hs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                int vw = ws == null ? 0 : Integer.parseInt(ws), vh = hs == null ? 0 : Integer.parseInt(hs);
                if (rot != null && (rot.equals("90") || rot.equals("270"))) {
                    int t = vw;
                    vw = vh;
                    vh = t;
                }
                if (vw > 0 && vh > 0) {
                    int h = Math.min(SRC_H, vh), w = Math.round(vw * h / (float) vh);
                    Bitmap b = r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, w, h);
                    if (b != null) return b.getConfig() == Bitmap.Config.ARGB_8888 ? b : b.copy(Bitmap.Config.ARGB_8888, false);
                }
            }
            Bitmap b = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST);
            if (b == null) return null;
            if (b.getHeight() > SRC_H) {
                Bitmap s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * SRC_H / (float) b.getHeight()), SRC_H, true);
                b.recycle();
                b = s;
            }
            return b.getConfig() == Bitmap.Config.ARGB_8888 ? b : b.copy(Bitmap.Config.ARGB_8888, false);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Takes the green out of px (ARGB), keeps only the biggest piece, and returns its size in
     * pixels; box gets its bounds (left, top, right, bottom).
     */
    static int key(int[] px, int w, int h, int lo, int hi, int[] box) {
        int n = w * h;
        for (int i = 0; i < n; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int m = Math.max(r, b);
            int d = g - m;
            int a;
            if (d >= hi) a = 0;
            else if (d <= lo) a = 255;
            else a = (hi - d) * 255 / (hi - lo);
            if (a == 0) {
                px[i] = 0;
                continue;
            }
            if (g > m + 2) g = m + 2; // no green tint on the edges
            px[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        // the biggest piece (pixels that are mostly solid, joined side by side)
        int[] lab = new int[n];
        int[] stack = new int[n];
        int best = 0, bestLab = 0, cur = 0;
        for (int i = 0; i < n; i++) {
            if (lab[i] != 0 || (px[i] >>> 24) < 60) continue;
            cur++;
            int sp = 0, cnt = 0;
            stack[sp++] = i;
            lab[i] = cur;
            while (sp > 0) {
                int q = stack[--sp];
                cnt++;
                int x = q % w, y = q / w;
                if (x > 0 && lab[q - 1] == 0 && (px[q - 1] >>> 24) >= 60) {
                    lab[q - 1] = cur;
                    stack[sp++] = q - 1;
                }
                if (x < w - 1 && lab[q + 1] == 0 && (px[q + 1] >>> 24) >= 60) {
                    lab[q + 1] = cur;
                    stack[sp++] = q + 1;
                }
                if (y > 0 && lab[q - w] == 0 && (px[q - w] >>> 24) >= 60) {
                    lab[q - w] = cur;
                    stack[sp++] = q - w;
                }
                if (y < h - 1 && lab[q + w] == 0 && (px[q + w] >>> 24) >= 60) {
                    lab[q + w] = cur;
                    stack[sp++] = q + w;
                }
            }
            if (cnt > best) {
                best = cnt;
                bestLab = cur;
            }
        }
        if (best == 0) return 0;
        // keep that piece and the soft edge right next to it
        int l = w, t = h, rr = -1, bb = -1;
        for (int i = 0; i < n; i++) {
            if (px[i] == 0) continue;
            boolean keep = lab[i] == bestLab;
            if (!keep && lab[i] == 0) {
                int x = i % w, y = i / w;
                keep = (x > 0 && lab[i - 1] == bestLab) || (x < w - 1 && lab[i + 1] == bestLab)
                        || (y > 0 && lab[i - w] == bestLab) || (y < h - 1 && lab[i + w] == bestLab);
            }
            if (!keep) {
                px[i] = 0;
                continue;
            }
            int x = i % w, y = i / w;
            if (x < l) l = x;
            if (x > rr) rr = x;
            if (y < t) t = y;
            if (y > bb) bb = y;
        }
        box[0] = l;
        box[1] = t;
        box[2] = rr;
        box[3] = bb;
        return best;
    }
}
