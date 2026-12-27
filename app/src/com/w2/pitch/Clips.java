package com.w2.pitch;

import android.media.Image;

import java.nio.ByteBuffer;

/**
 * Keeps the last couple of seconds of the camera as small colour frames, so a
 * pitch can be played back slowly right after the call and saved as a video.
 */
final class Clips {

    /** A copied stretch of frames, owned by whoever holds it. */
    static final class Clip {
        int w, h;          // frame size in pixels (multiples of 16)
        float uScale, vScale; // frame pixel -> 0..1 of the camera picture
        byte[][] y, uv;    // brightness, then half-size u/v pairs
        long[] ts;         // nanoseconds
        int n;
        long markTs;       // when the ball was called (0 for a manual clip)
        float[] track;     // x,y pairs, 0..1 of the camera picture (null for a manual clip)
        float u = Float.NaN, v = Float.NaN;
        boolean strike;
        boolean manual;

        /** One frame as ARGB pixels. */
        void toArgb(int i, int[] out) {
            byte[] yy = y[i], cc = uv[i];
            int hw = w / 2;
            for (int r = 0; r < h; r++) {
                int co = (r >> 1) * hw * 2;
                int o = r * w;
                for (int c = 0; c < w; c++) {
                    int Y = yy[o + c] & 0xff;
                    int ci = co + (c >> 1) * 2;
                    int U = (cc[ci] & 0xff) - 128;
                    int V = (cc[ci + 1] & 0xff) - 128;
                    int R = Y + ((359 * V) >> 8);
                    int G = Y - ((88 * U + 183 * V) >> 8);
                    int B = Y + ((454 * U) >> 8);
                    R = R < 0 ? 0 : (R > 255 ? 255 : R);
                    G = G < 0 ? 0 : (G > 255 ? 255 : G);
                    B = B < 0 ? 0 : (B > 255 ? 255 : B);
                    out[o + c] = 0xFF000000 | (R << 16) | (G << 8) | B;
                }
            }
        }

        float seconds() {
            return n > 1 ? (ts[n - 1] - ts[0]) / 1e9f : 0f;
        }
    }

    private static final int CAP = 160;   // about 2.7 s at 60 fps
    private static final int MAX_W = 400;

    private int srcW, srcH, step, w, h;
    private byte[][] ys, uvs;
    private long[] ts;
    private int head, count;
    private long lastTs;
    private byte[] row;

    /** Camera thread, every frame. */
    void record(Image img, Image.Plane[] planes, long now, float fps) {
        int W = img.getWidth(), H = img.getHeight();
        if (W != srcW || H != srcH || ys == null) {
            srcW = W;
            srcH = H;
            step = Math.max(1, (W + MAX_W - 1) / MAX_W);
            w = (W / step) & ~15;
            h = (H / step) & ~15;
            if (w < 16 || h < 16) {
                ys = null;
                return;
            }
            try {
                ys = new byte[CAP][w * h];
                uvs = new byte[CAP][w * h / 2];
            } catch (OutOfMemoryError e) {
                ys = null;
                uvs = null;
                return;
            }
            ts = new long[CAP];
            head = 0;
            count = 0;
        }
        // above 70 fps keep every other frame, so the buffer still covers a few seconds
        if (fps > 70 && now - lastTs < 12_000_000L) return;
        lastTs = now;
        byte[] yy = ys[head], cc = uvs[head];
        Image.Plane py = planes[0];
        ByteBuffer by = py.getBuffer();
        int rs = py.getRowStride(), ps = py.getPixelStride();
        int need = rs;
        if (row == null || row.length < need) row = new byte[need];
        for (int r = 0; r < h; r++) {
            int sr = r * step;
            int pos = sr * rs;
            int len = Math.min(rs, by.capacity() - pos);
            if (len <= 0) break;
            by.position(pos);
            by.get(row, 0, len);
            int o = r * w;
            for (int c = 0; c < w; c++) {
                int si = c * step * ps;
                yy[o + c] = si < len ? row[si] : 0;
            }
        }
        Image.Plane pu = planes[1], pv = planes[2];
        ByteBuffer bu = pu.getBuffer(), bv = pv.getBuffer();
        int urs = pu.getRowStride(), ups = pu.getPixelStride();
        int vrs = pv.getRowStride(), vps = pv.getPixelStride();
        int hw = w / 2, hh = h / 2;
        for (int r = 0; r < hh; r++) {
            int sr = r * step; // chroma rows are already half
            int o = r * hw * 2;
            for (int c = 0; c < hw; c++) {
                int sc = c * step;
                int iu = sr * urs + sc * ups, iv = sr * vrs + sc * vps;
                cc[o + c * 2] = iu < bu.capacity() ? bu.get(iu) : (byte) 128;
                cc[o + c * 2 + 1] = iv < bv.capacity() ? bv.get(iv) : (byte) 128;
            }
        }
        by.rewind();
        ts[head] = now;
        head = (head + 1) % CAP;
        if (count < CAP) count++;
    }

    /** Camera thread. Copies the frames between two times, or null when there are none. */
    Clip copy(long from, long to) {
        if (ys == null || count == 0) return null;
        int first = (head - count + CAP) % CAP;
        int n = 0;
        for (int k = 0; k < count; k++) {
            long t = ts[(first + k) % CAP];
            if (t >= from && t <= to) n++;
        }
        if (n < 2) return null;
        Clip c = new Clip();
        c.w = w;
        c.h = h;
        c.uScale = (float) step / srcW;
        c.vScale = (float) step / srcH;
        try {
            c.y = new byte[n][];
            c.uv = new byte[n][];
        } catch (OutOfMemoryError e) {
            return null;
        }
        c.ts = new long[n];
        int j = 0;
        try {
            for (int k = 0; k < count; k++) {
                int i = (first + k) % CAP;
                long t = ts[i];
                if (t < from || t > to) continue;
                c.y[j] = ys[i].clone();
                c.uv[j] = uvs[i].clone();
                c.ts[j] = t;
                j++;
            }
        } catch (OutOfMemoryError e) {
            return null;
        }
        c.n = j;
        return c;
    }
}
