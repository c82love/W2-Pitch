package com.w2.pitch;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * 1.1.3: the 3D pitcher model with its own pitching motion. The file (pitcher3d.w2m) is made at
 * build time from the user's private model by tools/glb2w2m.py and is never in the public code.
 * When the file is not in the app, the activity keeps the code-drawn PitcherFigure.
 *
 * Drawn with Canvas.drawVertices: the bones move the vertices on the CPU, triangles are sorted
 * far to near and filled with a flat light, so it sits in the same picture as the field.
 */
final class Model3D {
    static final String ASSET = "pitcher3d.w2m";

    int nMat, nVert, nTri, nSlot, nFrame, ballMat;
    float fps, start, rel, foot, height;
    int[] mats;
    float[] px, py, pz, nx, ny, nz;
    byte[] ji;
    float[] jw;
    int[] tri, tmat;
    float[][] frames;

    /** the motion starts a little after the set position, so he stands still first */
    static final float LEAD = 0.25f;
    /** standing height on the field before the TV boost (same as the code-drawn pitcher) */
    static final float TALL = 1.85f;

    // work arrays
    private float[] M;
    private float[] wx, wy, wz, wnx, wny, wnz, sx, sy;
    private long[] order;
    private float[] verts;
    private int[] cols, outCols;
    private final float[] tmp = new float[3];
    private final Paint paint = new Paint();
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap off;
    private Canvas offC;

    static Model3D load(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 1 << 16));
        byte[] all = readAll(in);
        ByteBuffer b = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        if (all.length < 60 || b.get() != 'W' || b.get() != '2' || b.get() != 'M' || b.get() != '1') return null;
        Model3D m = new Model3D();
        m.nMat = b.getInt();
        m.nVert = b.getInt();
        m.nTri = b.getInt();
        m.nSlot = b.getInt();
        m.nFrame = b.getInt();
        m.ballMat = b.getInt();
        m.fps = b.getFloat();
        m.start = b.getFloat();
        m.rel = b.getFloat();
        m.foot = b.getFloat();
        m.height = b.getFloat();
        if (m.nVert <= 0 || m.nTri <= 0 || m.nFrame <= 0 || m.nSlot <= 0 || m.nSlot > 255 || m.height <= 0) return null;
        m.mats = new int[m.nMat];
        for (int i = 0; i < m.nMat; i++) m.mats[i] = b.getInt();
        int n = m.nVert;
        m.px = new float[n];
        m.py = new float[n];
        m.pz = new float[n];
        m.nx = new float[n];
        m.ny = new float[n];
        m.nz = new float[n];
        m.ji = new byte[n * 4];
        m.jw = new float[n * 4];
        for (int i = 0; i < n; i++) {
            m.px[i] = b.getFloat();
            m.py[i] = b.getFloat();
            m.pz[i] = b.getFloat();
            m.nx[i] = b.getFloat();
            m.ny[i] = b.getFloat();
            m.nz[i] = b.getFloat();
            b.get(m.ji, i * 4, 4);
            for (int k = 0; k < 4; k++) m.jw[i * 4 + k] = b.getFloat();
        }
        m.tri = new int[m.nTri * 3];
        m.tmat = new int[m.nTri];
        for (int i = 0; i < m.nTri; i++) {
            m.tri[i * 3] = b.getInt();
            m.tri[i * 3 + 1] = b.getInt();
            m.tri[i * 3 + 2] = b.getInt();
            m.tmat[i] = b.getInt();
        }
        m.frames = new float[m.nFrame][m.nSlot * 12];
        for (int f = 0; f < m.nFrame; f++) for (int k = 0; k < m.nSlot * 12; k++) m.frames[f][k] = b.getFloat();
        for (int i = 0; i < m.nTri * 3; i++) if (m.tri[i] < 0 || m.tri[i] >= n) return null;
        for (int i = 0; i < n * 4; i++) if ((m.ji[i] & 0xFF) >= m.nSlot) return null;
        m.alloc();
        return m;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(1 << 20);
        byte[] buf = new byte[1 << 16];
        int r;
        while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
        return o.toByteArray();
    }

    private void alloc() {
        M = new float[nSlot * 12];
        wx = new float[nVert];
        wy = new float[nVert];
        wz = new float[nVert];
        wnx = new float[nVert];
        wny = new float[nVert];
        wnz = new float[nVert];
        sx = new float[nVert];
        sy = new float[nVert];
        order = new long[nTri];
        verts = new float[nTri * 6];
        cols = new int[nTri * 3];
        outCols = new int[nTri * 3];
        shadow.setColor(0x55000000);
    }

    /** seconds from the start of the motion to the release */
    float releaseDelay() {
        return rel - (start + LEAD);
    }

    /** the motion time for seconds since the motion began (0 = set position) */
    float animTime(float sinceStart) {
        return Math.min(start + LEAD + Math.max(0, sinceStart), start + (nFrame - 1) / fps);
    }

    /** seconds from the start of the motion to the end of the follow-through */
    float motionLength() {
        return start + (nFrame - 1) / fps - (start + LEAD);
    }

    private void pose(float t) {
        float fi = (t - start) * fps;
        if (fi < 0) fi = 0;
        if (fi > nFrame - 1) fi = nFrame - 1;
        int i0 = (int) fi;
        int i1 = Math.min(nFrame - 1, i0 + 1);
        float a = fi - i0;
        float[] f0 = frames[i0], f1 = frames[i1];
        for (int k = 0; k < M.length; k++) M[k] = f0[k] + (f1[k] - f0[k]) * a;
    }

    /** moves the vertices to motion time t and into field metres (x right, y up, z toward the pitcher's back) */
    private void skin(float t, boolean rightHanded) {
        pose(t);
        float s = TALL / height, side = rightHanded ? 1f : -1f;
        for (int i = 0; i < nVert; i++) {
            float x = 0, y = 0, z = 0, ax = 0, ay = 0, az = 0;
            float vx = px[i], vy = py[i], vz = pz[i], qx = nx[i], qy = ny[i], qz = nz[i];
            for (int k = 0; k < 4; k++) {
                float w = jw[i * 4 + k];
                if (w == 0) continue;
                int o = (ji[i * 4 + k] & 0xFF) * 12;
                x += w * (M[o] * vx + M[o + 1] * vy + M[o + 2] * vz + M[o + 3]);
                y += w * (M[o + 4] * vx + M[o + 5] * vy + M[o + 6] * vz + M[o + 7]);
                z += w * (M[o + 8] * vx + M[o + 9] * vy + M[o + 10] * vz + M[o + 11]);
                ax += w * (M[o] * qx + M[o + 1] * qy + M[o + 2] * qz);
                ay += w * (M[o + 4] * qx + M[o + 5] * qy + M[o + 6] * qz);
                az += w * (M[o + 8] * qx + M[o + 9] * qy + M[o + 10] * qz);
            }
            // the model throws toward its +z; on the field that is toward the plate (-z).
            // A left-hander is the same model seen in a mirror.
            wx[i] = side * x * s;
            wy[i] = PitcherFigure.MOUND + (y - foot) * s;
            wz[i] = PitcherFigure.RUBBER_Z - z * s;
            wnx[i] = side * ax;
            wny[i] = ay;
            wnz[i] = -az;
        }
    }

    /** the ball at motion time t, in field metres (before the TV boost) */
    float[] ballPoint(float t, boolean rightHanded) {
        skin(t, rightHanded);
        float x = 0, y = 0, z = 0;
        int n = 0;
        for (int i = 0; i < nTri; i++) {
            if (tmat[i] != ballMat) continue;
            for (int k = 0; k < 3; k++) {
                int v = tri[i * 3 + k];
                x += wx[v];
                y += wy[v];
                z += wz[v];
                n++;
            }
        }
        if (n == 0) return new float[]{rightHanded ? -0.45f : 0.45f, 1.9f, PitcherFigure.RUBBER_Z - 1.2f};
        return new float[]{x / n, y / n, z / n};
    }

    /**
     * Draws him at motion time t, boost times bigger around his feet (like the code-drawn
     * pitcher). camY/camZ: the camera, for leaving out the backs of triangles.
     */
    void draw(Canvas c, PitcherFigure.Projector pr, float t, float boost, boolean rightHanded, boolean showBall, float camY, float camZ) {
        skin(t, rightHanded);
        pr.project(0, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, tmp);
        float ax = tmp[0], ay = tmp[1], ppm = tmp[2] * boost;
        for (int i = 0; i < nVert; i++) {
            pr.project(wx[i], wy[i], wz[i], tmp);
            sx[i] = ax + (tmp[0] - ax) * boost;
            sy[i] = ay + (tmp[1] - ay) * boost;
        }
        // shadow on the mound
        c.drawOval(ax - 0.6f * ppm, ay - 0.11f * ppm, ax + 0.6f * ppm, ay + 0.11f * ppm, shadow);

        // light from above and from the camera side, a little from the left
        final float lx = -0.37f, ly = 0.74f, lz = -0.56f;
        int n = 0;
        for (int i = 0; i < nTri; i++) {
            if (!showBall && tmat[i] == ballMat) continue;
            int a = tri[i * 3], b = tri[i * 3 + 1], d = tri[i * 3 + 2];
            float qx = wnx[a] + wnx[b] + wnx[d], qy = wny[a] + wny[b] + wny[d], qz = wnz[a] + wnz[b] + wnz[d];
            float ql = (float) Math.sqrt(qx * qx + qy * qy + qz * qz);
            if (ql < 1e-6f) continue;
            qx /= ql;
            qy /= ql;
            qz /= ql;
            float cx = (wx[a] + wx[b] + wx[d]) / 3f, cy = (wy[a] + wy[b] + wy[d]) / 3f, cz = (wz[a] + wz[b] + wz[d]) / 3f;
            float vx = -cx, vy = camY - cy, vz = camZ - cz;
            float vl = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
            if ((qx * vx + qy * vy + qz * vz) < -0.3f * vl) continue; // clearly facing away
            float lam = qx * lx + qy * ly + qz * lz;
            float sh = 0.45f + 0.62f * Math.max(0f, lam);
            int col = mats[Math.max(0, Math.min(nMat - 1, tmat[i]))];
            int r = Math.min(255, (int) (((col >> 16) & 0xFF) * sh));
            int g = Math.min(255, (int) (((col >> 8) & 0xFF) * sh));
            int bl = Math.min(255, (int) ((col & 0xFF) * sh));
            int rgb = 0xFF000000 | (r << 16) | (g << 8) | bl;
            // far first: the key holds the distance (bigger = farther) and the triangle
            int dk = (int) Math.max(0, Math.min(0x7FFFFFFF, (cz - camZ) * 100000f));
            order[n++] = ((long) dk << 32) | (i & 0xFFFFFFFFL);
            cols[i * 3] = rgb; // keep the colour with the triangle for now
        }
        Arrays.sort(order, 0, n);
        int v = 0;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        int[] out = outCols;
        for (int q = n - 1; q >= 0; q--) {
            int i = (int) (order[q] & 0xFFFFFFFFL);
            int rgb = cols[i * 3];
            for (int k = 0; k < 3; k++) {
                int p = tri[i * 3 + k];
                float x = sx[p], y = sy[p];
                verts[v * 2] = x;
                verts[v * 2 + 1] = y;
                out[v] = rgb;
                v++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (v == 0) return;
        boolean direct = Build.VERSION.SDK_INT >= 29 || !c.isHardwareAccelerated();
        if (direct) {
            c.drawVertices(Canvas.VertexMode.TRIANGLES, v * 2, verts, 0, null, 0, out, 0, null, 0, 0, paint);
            return;
        }
        // older phones cannot draw vertices on the screen's canvas: draw on a small picture first
        int bw = (int) Math.ceil(maxX - minX) + 2, bh = (int) Math.ceil(maxY - minY) + 2;
        if (bw <= 2 || bh <= 2 || bw > 4096 || bh > 4096) return;
        if (off == null || off.getWidth() < bw || off.getHeight() < bh) {
            off = Bitmap.createBitmap(Math.max(bw, off == null ? 0 : off.getWidth()), Math.max(bh, off == null ? 0 : off.getHeight()), Bitmap.Config.ARGB_8888);
            offC = new Canvas(off);
        }
        off.eraseColor(0);
        for (int k = 0; k < v; k++) {
            verts[k * 2] -= minX - 1;
            verts[k * 2 + 1] -= minY - 1;
        }
        offC.drawVertices(Canvas.VertexMode.TRIANGLES, v * 2, verts, 0, null, 0, out, 0, null, 0, 0, paint);
        c.drawBitmap(off, minX - 1, minY - 1, null);
    }
}
