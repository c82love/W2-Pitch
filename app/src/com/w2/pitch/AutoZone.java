package com.w2.pitch;

import android.graphics.Bitmap;
import android.graphics.PointF;
import android.media.FaceDetector;

/**
 * Auto zone (0.8.1, option, off by default): finds the catcher's face in one camera picture with the
 * phone's own face finder (no extra library), so the zone can be drawn from the face's place and size.
 * The zone is then fixed by hand as before, and the hand-fixed shape is remembered as multiples of the
 * distance between the eyes.
 */
final class AutoZone {

    /** A face on the picture as shown upright: middle between the eyes and eye distance, in pixels of an upright w x h picture. */
    static final class Face {
        float x, y, eyes;
        int w, h;
        float conf;
    }

    /**
     * Zone edges as multiples of the eye distance from the middle between the eyes: left, top, right, bottom.
     * Floor view taken from the 0.8.0 test recording, where the zone ran from eye height to below the
     * folded knees; behind the pitcher the catcher is far and crouched, so the zone starts lower.
     */
    static float[] defaultK(boolean pitcherView) {
        return pitcherView ? new float[]{-3f, 1.5f, 3f, 6.5f} : new float[]{-3.3f, -0.1f, 3.3f, 6.5f};
    }

    private AutoZone() {
    }

    /**
     * y: w x h brightness of the camera picture. rot: how the picture is turned on the screen (0/90/180/270).
     * hint: where on the upright picture to look closer if no face shows at first (0..1), or null.
     * Returns the biggest clear face, or null.
     */
    static Face find(byte[] y, int w, int h, int rot, PointF hint) {
        int uw = rot % 180 == 90 ? h : w, uh = rot % 180 == 90 ? w : h;
        // first the whole picture, at most 640 wide
        float s = Math.min(1f, 640f / Math.max(uw, uh));
        Face f = detect(y, w, h, rot, uw, uh, 0, 0, uw, uh, Math.max(2, Math.round(uw * s) & ~1), Math.max(2, Math.round(uh * s)));
        if (f != null) return f;
        // a small face (the camera far away or zoomed out): look again at a part around the hint, twice as big
        float hx = hint != null ? hint.x : 0.5f, hy = hint != null ? hint.y : 0.4f;
        int cw = uw / 2, ch = uh / 2;
        int cx = Math.max(0, Math.min(uw - cw, Math.round(hx * uw - cw / 2f)));
        int cy = Math.max(0, Math.min(uh - ch, Math.round(hy * uh - ch * 0.6f)));
        return detect(y, w, h, rot, uw, uh, cx, cy, cw, ch, Math.max(2, Math.round(cw * 2 * s) & ~1), Math.max(2, Math.round(ch * 2 * s)));
    }

    /** Looks for faces in the upright part (cx, cy, cw, ch), drawn at ow x oh; the result is in upright pixels. */
    private static Face detect(byte[] y, int w, int h, int rot, int uw, int uh, int cx, int cy, int cw, int ch, int ow, int oh) {
        int[] px = new int[ow * oh];
        for (int j = 0; j < oh; j++) {
            float q = (cy + (j + 0.5f) * ch / oh) / uh;
            for (int i = 0; i < ow; i++) {
                float p = (cx + (i + 0.5f) * cw / ow) / uw;
                float u, v;
                switch (rot) {
                    case 90: u = q; v = 1 - p; break;
                    case 180: u = 1 - p; v = 1 - q; break;
                    case 270: u = 1 - q; v = p; break;
                    default: u = p; v = q; break;
                }
                int bx = Math.min(w - 1, Math.max(0, (int) (u * w)));
                int by = Math.min(h - 1, Math.max(0, (int) (v * h)));
                int g = y[by * w + bx] & 0xff;
                px[j * ow + i] = 0xFF000000 | (g << 16) | (g << 8) | g;
            }
        }
        Bitmap argb = Bitmap.createBitmap(px, ow, oh, Bitmap.Config.ARGB_8888);
        Bitmap bmp = argb.copy(Bitmap.Config.RGB_565, false);
        argb.recycle();
        FaceDetector.Face[] faces = new FaceDetector.Face[4];
        int n;
        try {
            n = new FaceDetector(ow, oh, faces.length).findFaces(bmp, faces);
        } catch (RuntimeException e) {
            n = 0;
        }
        bmp.recycle();
        Face best = null;
        float sx = (float) cw / ow, sy = (float) ch / oh;
        PointF m = new PointF();
        for (int k = 0; k < n; k++) {
            FaceDetector.Face fd = faces[k];
            if (fd == null || fd.confidence() < 0.3f) continue;
            fd.getMidPoint(m);
            float eyes = fd.eyesDistance() * sx;
            if (best == null || eyes > best.eyes) {
                best = new Face();
                best.x = cx + m.x * sx;
                best.y = cy + m.y * sy;
                best.eyes = eyes;
                best.conf = fd.confidence();
                best.w = uw;
                best.h = uh;
            }
        }
        return best;
    }
}
