package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/**
 * 1.0.0 batting: the picture that goes to the TV. A field seen from behind the plate, the
 * pitcher (the plain 3D figure, or the user's own video drawn under this view), the ball, the
 * zone, and after each pitch a result card with a timing bar.
 */
final class BatView extends View implements PitcherFigure.Projector {
    final PitcherFigure figure = new PitcherFigure();

    // ---- set by the activity (main thread)
    boolean videoPitcher;
    /** where the video is drawn, and the hand at the release in it (0..1 of that rect) */
    final RectF videoRect = new RectF();
    float vidHandX = 0.5f, vidHandY = 0.4f;
    boolean showZone = true;
    /** the pitch in the air (null = none) */
    BatPitch pitch;
    /** when the 3D pitcher starts his motion (0 = standing) */
    long windStart;
    /** when the ball leaves the hand (0 = not yet) */
    long tRelease;
    /** after the result: where the ball crossed, and the bat tip's height (NaN = no swing) */
    boolean showMark;
    /** 1.4.8: show when the ball reaches the plate (a frame closing on the zone and a bar at the bottom) */
    boolean arriveOn = true;
    /** 1.4.8: seconds before or after the arrival that still hit, and that hit square (easy mode: wider) */
    float hitWin = 0.11f, goodWin = 0.035f;
    float batHeight = Float.NaN;
    /** 1.4.9: the bat held level right now, as a height in the zone (0 bottom, 1 top); NaN = none */
    float liveBat = Float.NaN;
    boolean liveBarOn = true;
    private long liveBatAt;

    void setLiveBat(float h) {
        boolean was = !Float.isNaN(liveBat);
        if (Float.isNaN(h) && !was) return;
        liveBat = h;
        liveBatAt = System.nanoTime();
        if (!animating()) invalidate();
        if (!Float.isNaN(h)) {
            removeCallbacks(liveBatGone);
            postDelayed(liveBatGone, 600);
        }
    }

    private final Runnable liveBatGone = new Runnable() {
        public void run() {
            if (System.nanoTime() - liveBatAt >= 550_000_000L && !Float.isNaN(liveBat)) {
                liveBat = Float.NaN;
                invalidate();
            }
        }
    };
    // the card
    String cardTitle, cardLine1, cardLine2;
    int cardColor = Ui.GREEN;
    /** swing timing in seconds (minus = early), NaN = no bar */
    float timing = Float.NaN;
    // top line
    String topLeft = "", topRight = "", center, preview;
    /** the TV lag test: 0 off, 1 dark, 2 white */
    int flash;
    /** small dot: the camera sees the tape (for the user standing at the plate) */
    boolean tipSeen;
    boolean camUsed;

    // ---- 1.1.3
    /** the 3D model pitcher (null = not in this build: the plain figure is drawn) */
    Model3D model;
    /** the user's video with the green taken out, standing on the mound (null = not used) */
    VidSprite sprite;
    /** when the model or the cut-out video started the motion (0 = set position) */
    long poseStart;
    /** the batted ball on the raised camera (null = none) */
    BatHit hit;
    long hitAt;
    boolean hitView = true;
    String hitLine;
    private int hitLand = -1;
    private final Ballpark park = new Ballpark();
    private Bitmap plateBg, fieldBg;
    private int bgW, bgH;
    private float[] modelHand;
    private boolean modelHandRH;
    private final float[] spriteHand = new float[2];

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] o = new float[3], o2 = new float[3], ball = new float[3];
    private final float[] hand = new float[2];
    private float W, H, cx, f, hy;

    static final float CZ = 5.0f, CH = 1.55f;
    /** 1.1.2: the 3D pitcher is drawn this many times bigger around his feet, so he reads on a TV */
    static final float BOOST = 2.6f;

    BatView(Context c) {
        super(c);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
    }

    @Override
    public void project(float x, float y, float z, float[] out) {
        float d = Math.max(0.3f, z + CZ);
        out[0] = cx + f * x / d;
        out[1] = hy - f * (y - CH) / d;
        out[2] = f / d;
    }

    /** true while something moves on the picture (the activity keeps redrawing) */
    boolean animating() {
        long now = System.nanoTime();
        if (pitch != null || windStart != 0 || flash != 0) return true;
        if (poseStart != 0 && (now - poseStart) / 1e9f < motionEnd() + 0.2f) return true;
        return hit != null && hitView && (now - hitAt) / 1e9f < hit.seconds() + 1.2f;
    }

    /** seconds after the start of the motion when he is back in the set position */
    private float motionEnd() {
        if (sprite != null) return sprite.length() + 0.6f;
        if (model != null) return model.motionLength() + 0.8f;
        return PitcherFigure.WINDUP * 1.6f;
    }

    /** the moving pitcher (model or cut-out video) starts now; returns seconds to the release */
    float startMotion(long now) {
        poseStart = now;
        if (sprite != null) return sprite.releaseDelay();
        if (model != null) return model.releaseDelay();
        return PitcherFigure.RELEASE_AT * PitcherFigure.WINDUP;
    }

    /** the ball at the release in field metres for the model, so the pitch starts near his hand */
    float[] modelRelease() {
        boolean rh = figure.rightHanded;
        if (model != null && (modelHand == null || modelHandRH != rh)) {
            modelHand = model.ballPoint(model.rel, rh);
            modelHandRH = rh;
        }
        return modelHand;
    }

    /** a new batted ball to fly (null clears it) */
    void setHit(BatHit h, long at) {
        hit = h;
        hitAt = at;
        hitLand = -1;
        if (h == null) return;
        float[][] P = h.path;
        if (h.kind == BatHit.GROUND) {
            // a ground ball rolls on: mark where it stops (or is picked up), not the first bounce
            hitLand = P.length - 1;
            return;
        }
        for (int i = 1; i < P.length; i++) {
            if (P[i][1] < 0.3f && P[i - 1][1] >= 0.3f && P[i - 1][1] > P[i][1]) {
                hitLand = i;
                break;
            }
        }
    }

    private void backgrounds() {
        int w = (int) W, h = (int) H;
        if (plateBg != null && bgW == w && bgH == h) return;
        plateBg = null;
        fieldBg = null;
        bgW = w;
        bgH = h;
        try {
            park.plate(W, H);
            plateBg = park.picture();
        } catch (OutOfMemoryError e) {
            plateBg = null;
        }
    }

    private Bitmap fieldPicture() {
        if (fieldBg == null) {
            try {
                park.field(W, H);
                fieldBg = park.picture();
            } catch (OutOfMemoryError e) {
                fieldBg = null;
            }
        }
        return fieldBg;
    }

    /**
     * 1.4.7: on a phone held upright, the game is drawn in a TV-shaped band (16:9) a little above the middle,
     * the same band the pitcher video is put in, so the field, the plate and the video match (before, the
     * field was stretched over the whole tall screen and the plate fell below the video, under the camera box).
     * The line of counts goes above the band, the camera box and the buttons below it. On a TV or a phone
     * lying down nothing changes. Returns {top, height}.
     */
    static float[] stageOf(float w, float h) {
        if (h > w * 0.8f) {
            float sh = Math.round(w * 9f / 16f);
            return new float[]{Math.round(Math.max(0, (h - sh) * 0.38f)), sh};
        }
        return new float[]{0, h};
    }

    /** 1.4.7: where the game band starts (0 when it fills the view) */
    float stageTop;

    @Override
    protected void onDraw(Canvas c) {
        W = getWidth();
        float fullH = getHeight();
        if (W <= 0 || fullH <= 0) return;
        float[] st = stageOf(W, fullH);
        stageTop = st[0];
        H = st[1];
        if (flash != 0) {
            c.drawColor(flash == 2 ? 0xFFFFFFFF : 0xFF000000);
            return;
        }
        boolean tall = H < fullH;
        if (tall) {
            if (videoPitcher) {
                // 1.4.26: the video plays under this view inside the band: black only above and below it,
                // or the whole video is covered (the AI video showed as a black screen on an upright phone)
                p.setShader(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFF000000);
                c.drawRect(0, 0, W, stageTop, p);
                c.drawRect(0, stageTop + H, W, fullH, p);
            } else c.drawColor(0xFF000000);
            c.save();
            c.translate(0, stageTop);
            c.clipRect(0, 0, W, H);
        }
        cx = W / 2f;
        // fit the plate area on any screen shape
        // 1.1.2: a little wider view and a lower horizon, so the bigger pitcher fits under the top line
        f = Math.min(1.7f * H, 2.2f * W);
        hy = 0.42f * H;
        long now = System.nanoTime();
        if (hit != null && hitView && hit.path.length > 0 && (now - hitAt) / 1e9f >= 0.15f) {
            drawHit(c, now);
            if (center != null) drawCenter(c, center);
            if (tall) c.restore();
            drawTop(c);
            if (animating()) postInvalidateOnAnimation();
            return;
        }
        if (videoPitcher) drawVideoGround(c);
        else {
            backgrounds();
            if (plateBg != null) c.drawBitmap(plateBg, 0, 0, null);
            else drawField(c);
        }
        drawZone(c, false);

        float s = -1;
        if (pitch != null && tRelease != 0) s = (now - tRelease) / 1e9f / pitch.flight;

        // pitcher
        float since = poseStart == 0 ? -1 : (now - poseStart) / 1e9f;
        if (since > motionEnd()) since = -1; // back to the set position
        if (videoPitcher) {
            // the whole video is under this view
        } else if (sprite != null) {
            sprite.draw(c, this, Math.max(0, since), BOOST, spriteHand);
        } else if (model != null) {
            boolean ballIn = since < 0 || since < model.releaseDelay();
            model.draw(c, this, model.animTime(Math.max(0, since)), BOOST, figure.rightHanded, ballIn, CH, -CZ);
        } else {
            float k = 0;
            if (windStart != 0) k = (now - windStart) / 1e9f / PitcherFigure.WINDUP;
            if (k > 1.6f) k = 0; // back to the set position
            boolean inHand = pitch == null || tRelease == 0 || now < tRelease;
            figure.draw(c, this, Math.min(1f, k), BOOST, inHand && windStart != 0 && k < PitcherFigure.RELEASE_AT, hand);
        }

        // the ball
        if (pitch != null && s >= 0) {
            float ss = Math.min(s, 1.06f);
            ballAt(ss, bs);
            float bx = bs[0], by = bs[1], r = bs[2];
            // shadow on the ground
            project(ball[0], 0, ball[2], o2);
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x44000000);
            c.drawOval(o2[0] - r * 1.2f, o2[1] - r * 0.35f, o2[0] + r * 1.2f, o2[1] + r * 0.35f, p);
            // 1.1.4: a short fading tail so the eye can follow the ball on the TV
            for (int k = 3; k >= 1; k--) {
                float sp = ss - k * 0.035f;
                if (sp < 0) continue;
                ballAt(sp, bt);
                p.setColor(((int) (70 - k * 18) << 24) | 0xFFFFFF);
                c.drawCircle(bt[0], bt[1], bt[2] * (1f - k * 0.12f), p);
            }
            ballAt(ss, bs);
            p.setShader(new RadialGradient(bx - r * 0.35f, by - r * 0.35f, r * 1.3f,
                    new int[]{0xFFFFFFFF, 0xFFF4F4EF, 0xFFC4C4BC}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(bx, by, r, p);
            p.setShader(null);
            // thin dark rim: keeps the ball visible against a white shirt or bright sky
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.2f, r * 0.14f));
            p.setColor(0x99202830);
            c.drawCircle(bx, by, r, p);
            p.setStyle(Paint.Style.FILL);
        }
        drawZone(c, true);
        if (arriveOn && pitch != null && hit == null && cardTitle == null && s <= 1.4f) drawArrive(c, s);
        if (liveBarOn && !Float.isNaN(liveBat) && hit == null && cardTitle == null && now - liveBatAt < 600_000_000L) drawLiveBat(c);
        if (hit != null && hitView && hit.path.length > 0) {
            // the moment of contact, just before the raised camera
            park.plate(W, H);
            park.flash(c, hit.path[0][0], hit.path[0][1], hit.path[0][2]);
        }

        if (showMark && pitch != null) drawMark(c);
        if (cardTitle != null) drawCard(c);
        if (center != null) drawCenter(c, center);
        if (tall) c.restore();
        drawTop(c);
        if (animating()) postInvalidateOnAnimation();
    }

    /** the batted ball seen from high behind home plate, with the result card */
    private void drawHit(Canvas c, long now) {
        Bitmap bg = fieldPicture();
        park.field(W, H);
        if (bg != null) c.drawBitmap(bg, 0, 0, null);
        else c.drawColor(0xFF3C8A43);
        float[][] P = hit.path;
        float e = (now - hitAt) / 1e9f - 0.15f;
        int i = Math.max(0, Math.min(P.length - 1, (int) (e * 30f)));
        park.fielders(c, hit, P, i);
        park.trail(c, P, i);
        if (hitLand > 0 && i >= hitLand) park.marker(c, P[hitLand][0], P[hitLand][2]);
        boolean gone = hit.over && i >= P.length - 1;
        if (!gone) park.ball(c, P[i][0], P[i][1], P[i][2]);
        float fade = Math.max(0f, Math.min(1f, (i - (P.length - 12)) / 6f));
        if (i >= P.length - 1) fade = Math.min(1f, Math.max(fade, 1f));
        if (fade > 0) drawHitCard(c, fade);
    }

    private void drawHitCard(Canvas c, float fade) {
        float s = H / 540f;
        int bg;
        String r = hit.result;
        if (r.equals("홈런")) bg = 0xE6C8961E;
        else if (hit.isHit()) bg = 0xE62E8B4E;
        else if (r.equals("파울")) bg = 0xE6B8862A;
        else bg = 0xE6B23A36;
        int a = (int) (((bg >>> 24) & 0xFF) * fade);
        float cw = Math.min(W * 0.92f, 560 * s);
        float top = Math.max(H * 0.13f, 70 * s);
        RectF rr = new RectF(W / 2 - cw / 2, top, W / 2 + cw / 2, top + 128 * s);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor((a << 24) | (bg & 0xFFFFFF));
        c.drawRoundRect(rr, 16 * s, 16 * s, p);
        int ta = (int) (255 * fade);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setColor((ta << 24) | 0xFFFFFF);
        tp.setTextSize(46 * s);
        c.drawText(r + (r.equals("홈런") ? "!" : ""), W / 2, top + 54 * s, tp);
        tp.setTextSize(19 * s);
        c.drawText(fit(hit.detail, cw * 0.92f), W / 2, top + 84 * s, tp);
        tp.setTextSize(15 * s);
        tp.setColor(((int) (ta * 0.85f) << 24) | 0xFFFFFF);
        String tm = Math.abs(hit.dtMs) < 8 ? "타이밍 딱 맞음" : String.format(java.util.Locale.US, "타이밍 %d ms %s", Math.round(Math.abs(hit.dtMs)), hit.dtMs < 0 ? "빠름" : "늦음");
        String ht = Math.abs(hit.dhCm) < 1 ? "높이 맞음" : String.format(java.util.Locale.US, "배트가 공보다 %d cm %s", Math.round(Math.abs(hit.dhCm)), hit.dhCm > 0 ? "위" : "아래");
        String line = tm + "  ·  " + ht;
        String full = hitLine != null ? line + "  ·  " + hitLine : line;
        // drop the pitch name before cutting the timing/height words
        c.drawText(tp.measureText(full) <= cw * 0.94f ? full : fit(line, cw * 0.94f), W / 2, top + 112 * s, tp);
    }

    private void drawField(Canvas c) {
        // sky
        p.setShader(new LinearGradient(0, 0, 0, hy, 0xFF2B4C7E, 0xFF7FA7D8, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, hy + 1, p);
        // stands far away
        p.setShader(null);
        p.setColor(0xFF263445);
        c.drawRect(0, hy - 0.06f * H, W, hy, p);
        // grass
        p.setShader(new LinearGradient(0, hy, 0, H, 0xFF2E6B35, 0xFF3F8A45, Shader.TileMode.CLAMP));
        c.drawRect(0, hy, W, H, p);
        p.setShader(null);
        // mowing stripes
        p.setColor(0x14FFFFFF);
        for (int i = 0; i < 12; i += 2) {
            float z0 = 6 + i * 6, z1 = z0 + 6;
            project(-60, 0, z0, o);
            project(60, 0, z1, o2);
            c.drawRect(0, o2[1], W, o[1], p);
        }
        // infield dirt around the plate and the mound
        p.setColor(0xFFB58357);
        ovalOnGround(c, 0, 0.4f, 3.2f, 2.4f);
        ovalOnGround(c, 0, PitcherFigure.RUBBER_Z, 2.7f, 2.7f);
        p.setColor(0xFFC28F62);
        ovalOnGround(c, 0, PitcherFigure.RUBBER_Z, 1.6f, 1.6f);
        // rubber
        p.setColor(0xFFF4F4F0);
        project(-0.3f, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, o);
        project(0.3f, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z - 0.15f, o2);
        c.drawRect(o[0], o[1] - 1, o2[0], o2[1] + 1, p);
        // foul lines
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, H / 260f));
        p.setColor(0xDDFFFFFF);
        project(0, 0, 0, o);
        project(-40, 0, 40, o2);
        c.drawLine(o[0], o[1], o2[0], o2[1], p);
        project(40, 0, 40, o2);
        c.drawLine(o[0], o[1], o2[0], o2[1], p);
        // batter's boxes
        p.setColor(0x99FFFFFF);
        boxOnGround(c, -0.35f - 1.22f, -0.35f, -0.9f, 0.9f);
        boxOnGround(c, 0.35f, 0.35f + 1.22f, -0.9f, 0.9f);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawVideoGround(Canvas c) {
        // the video is under this view; only darken the part below it a little so the zone reads
        p.setShader(null);
        p.setColor(0x33000000);
        c.drawRect(0, Math.max(videoRect.bottom, 0), W, H, p);
    }

    private void ovalOnGround(Canvas c, float x, float z, float rx, float rz) {
        project(x - rx, 0, z, o);
        project(x + rx, 0, z, o2);
        float l = o[0], r = o2[0];
        project(x, 0, z + rz, o);
        project(x, 0, z - rz, o2);
        c.drawOval(l, o[1], r, o2[1], p);
    }

    private void boxOnGround(Canvas c, float x0, float x1, float z0, float z1) {
        float[] a = new float[3], b = new float[3], d = new float[3], e = new float[3];
        project(x0, 0, z0, a);
        project(x1, 0, z0, b);
        project(x1, 0, z1, d);
        project(x0, 0, z1, e);
        Path path = new Path();
        path.moveTo(a[0], a[1]);
        path.lineTo(b[0], b[1]);
        path.lineTo(d[0], d[1]);
        path.lineTo(e[0], e[1]);
        path.close();
        c.drawPath(path, p);
    }

    /** the zone: plate on the ground, and the box at the front of the plate */
    private void drawZone(Canvas c, boolean front) {
        if (!front) {
            // home plate
            float[] a = new float[3];
            Path path = new Path();
            project(-0.215f, 0, 0, a);
            path.moveTo(a[0], a[1]);
            project(0.215f, 0, 0, a);
            path.lineTo(a[0], a[1]);
            project(0.215f, 0, -0.215f, a);
            path.lineTo(a[0], a[1]);
            project(0, 0, -0.43f, a);
            path.lineTo(a[0], a[1]);
            project(-0.215f, 0, -0.215f, a);
            path.lineTo(a[0], a[1]);
            path.close();
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFF4F4F0);
            c.drawPath(path, p);
            return;
        }
        if (!showZone) return;
        project(-BatPitch.ZW, BatPitch.ZT, 0, o);
        project(BatPitch.ZW, BatPitch.ZB, 0, o2);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x14FFFFFF);
        c.drawRect(o[0], o[1], o2[0], o2[1], p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, H / 300f));
        p.setColor(0xCCFFFFFF);
        c.drawRect(o[0], o[1], o2[0], o2[1], p);
        p.setStrokeWidth(Math.max(1f, H / 700f));
        p.setColor(0x55FFFFFF);
        float w3 = (o2[0] - o[0]) / 3f, h3 = (o2[1] - o[1]) / 3f;
        for (int i = 1; i < 3; i++) {
            c.drawLine(o[0] + w3 * i, o[1], o[0] + w3 * i, o2[1], p);
            c.drawLine(o[0], o[1] + h3 * i, o2[0], o[1] + h3 * i, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private final float[] bs = new float[3], bt = new float[3];

    /**
     * 1.4.8: when the ball gets to the plate. A frame closes in on the zone and meets it the moment the ball
     * arrives, and a bar at the bottom fills up to a green mark; inside the green, a swing is in time.
     * s is the share of the flight gone (below 0 before the release). On the TV this is late by the same TV
     * delay as the ball, so it matches what the batter sees.
     */
    private void drawArrive(Canvas c, float s) {
        float fl = Math.max(0.2f, pitch.flight);
        float w = hitWin / fl, g = goodWin / fl;
        boolean now = s >= 1f - w && s <= 1f + w;
        project(-BatPitch.ZW, BatPitch.ZT, 0, o);
        project(BatPitch.ZW, BatPitch.ZB, 0, o2);
        float zx = (o[0] + o2[0]) / 2f, zy = (o[1] + o2[1]) / 2f, hw = Math.abs(o2[0] - o[0]) / 2f, hh = Math.abs(o2[1] - o[1]) / 2f;
        p.setShader(null);
        if (s < 1f + w) {
            float k = 1f + 2.4f * Math.max(0f, Math.min(1f, 1f - Math.max(0f, s)));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(3f, H / (now ? 110f : 170f)));
            p.setColor(now ? 0xFF3DDC84 : s < 0 ? 0x55FFC93C : 0xDDFFC93C);
            float rr = Math.max(4f, hw * 0.12f);
            c.drawRoundRect(new RectF(zx - hw * k, zy - hh * k, zx + hw * k, zy + hh * k), rr, rr, p);
            p.setStyle(Paint.Style.FILL);
        }
        if (now) {
            tp.setTextSize(Math.max(20f, H * 0.075f));
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setColor(0xFF3DDC84);
            c.drawText("지금!", zx, zy - hh - Math.max(10f, H * 0.03f), tp);
        }
        // the bar: start of the flight on the left, the arrival at the green mark
        float bw = Math.min(W * 0.6f, H * 1.1f), bh = Math.max(6f, H * 0.016f);
        float x0 = W / 2f - bw / 2f, y0 = H - bh * 3.2f, span = 1.3f;
        p.setColor(0x88000000);
        c.drawRoundRect(new RectF(x0 - bh, y0 - bh, x0 + bw + bh, y0 + bh * 2), bh, bh, p);
        p.setColor(0xFF2A313B);
        c.drawRoundRect(new RectF(x0, y0, x0 + bw, y0 + bh), bh / 2, bh / 2, p);
        p.setColor(0x993DDC84);
        c.drawRect(x0 + bw * Math.max(0f, 1f - w) / span, y0, x0 + bw * Math.min(span, 1f + w) / span, y0 + bh, p);
        p.setColor(0xFF3DDC84);
        c.drawRect(x0 + bw * (1f - g) / span, y0 - bh * 0.4f, x0 + bw * (1f + g) / span, y0 + bh * 1.4f, p);
        if (s >= 0) {
            float m = x0 + bw * Math.min(span, s) / span;
            p.setColor(now ? 0xFF3DDC84 : 0xFFFFC93C);
            c.drawRect(x0, y0, m, y0 + bh, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(m, y0 + bh / 2f, bh * 0.95f, p);
        }
    }

    /** where the pitched ball is on screen at flight share ss (x, y, radius); also leaves the 3D point in ball[] */
    private void ballAt(float ss, float[] out) {
        pitch.at(ss, ball);
        project(ball[0], ball[1], ball[2], o);
        // start from the hand that is drawn, then follow the real path
        float hx, hyy;
        if (videoPitcher) {
            hx = videoRect.left + vidHandX * videoRect.width();
            hyy = videoRect.top + vidHandY * videoRect.height();
        } else if (sprite != null) {
            hx = spriteHand[0];
            hyy = spriteHand[1];
        } else {
            float[] rp = model != null ? modelRelease() : figure.releasePoint();
            project(rp[0], rp[1], rp[2], rs);
            // the pitcher is drawn BOOST times bigger around his feet
            project(0, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, feet);
            hx = feet[0] + (rs[0] - feet[0]) * BOOST;
            hyy = feet[1] + (rs[1] - feet[1]) * BOOST;
        }
        project(pitch.rx, pitch.ry, BatPitch.D, o2);
        float blend = (1 - Math.min(1, ss)) * (1 - Math.min(1, ss));
        out[0] = o[0] + (hx - o2[0]) * blend;
        out[1] = o[1] + (hyy - o2[1]) * blend;
        // 1.1.4: a real-size ball is only a few pixels on a TV. Draw it about twice its size,
        // and as big as the enlarged pitcher near his hand, shrinking to that near the plate.
        float grow = BALL_GROW + 1.2f * (BOOST - 1f) * blend;
        out[2] = Math.max(H * 0.012f, 0.037f * o[2] * grow);
    }

    private final float[] rs = new float[3], feet = new float[3];
    static final float BALL_GROW = 2.4f;

    private void drawMark(Canvas c) {
        project(pitch.tx, pitch.ty, 0, o);
        float r = Math.max(5f, 0.037f * o[2]);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(pitch.isStrike() ? 0xFFFFC93C : 0xFF6FB3FF);
        c.drawCircle(o[0], o[1], r, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, r / 4));
        p.setColor(0xFF000000);
        c.drawCircle(o[0], o[1], r, p);
        if (!Float.isNaN(batHeight)) {
            // where the bat tip went through, as a short bar at that height
            float y = BatPitch.ZB + batHeight * (BatPitch.ZT - BatPitch.ZB);
            project(-BatPitch.ZW * 1.6f, y, 0, o);
            project(BatPitch.ZW * 1.6f, y, 0, o2);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Math.max(4f, H / 120f));
            p.setColor(0xCCFF7A00);
            c.drawLine(o[0], o[1], o2[0], o2[1], p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    /** 1.4.9: the bat held level, as a bar across the zone at that height */
    private void drawLiveBat(Canvas c) {
        float y = BatPitch.ZB + liveBat * (BatPitch.ZT - BatPitch.ZB);
        project(-BatPitch.ZW * 1.5f, y, 0, o);
        project(BatPitch.ZW * 1.5f, y, 0, o2);
        boolean in = liveBat >= 0 && liveBat <= 1;
        float sw = Math.max(6f, H / 70f);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(sw + 4);
        p.setColor(0x99000000);
        c.drawLine(o[0], o[1], o2[0], o2[1], p);
        p.setStrokeWidth(sw);
        p.setColor(in ? 0xFF7CF5FF : 0xFFB0BEC5);
        c.drawLine(o[0], o[1], o2[0], o2[1], p);
        p.setStyle(Paint.Style.FILL);
        String lab = !in ? (liveBat < 0 ? "배트 · 존보다 낮아요" : "배트 · 존보다 높아요")
                : liveBat < 1 / 3f ? "배트 · 낮은 칸" : liveBat < 2 / 3f ? "배트 · 가운데 칸" : "배트 · 높은 칸";
        float ts = Math.max(14f, H * 0.032f);
        tp.setTextSize(ts);
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setColor(in ? 0xFF7CF5FF : 0xFFB0BEC5);
        tp.setShadowLayer(3, 0, 0, 0xFF000000);
        c.drawText(lab, o2[0] + sw, o2[1] + ts * 0.35f, tp);
        tp.clearShadowLayer();
    }

    /**
     * The line of counts. 1.4.7: the three parts (counts, last pitch, next pitch) no longer run into each
     * other on a narrow screen: when they do not fit on one line they go on two or three lines. On a phone
     * held upright the line sits above the game band, sized by the screen width.
     */
    private void drawTop(Canvas c) {
        boolean tall = stageTop > 0;
        float th = tall ? Math.max(16f, W * 0.042f) : Math.max(16f, H * 0.045f);
        tp.setTextSize(th);
        p.setShader(null);
        String L = topLeft == null ? "" : topLeft, R = topRight == null ? "" : topRight;
        float pad = th * 0.7f, dotW = camUsed ? th * 1.1f : 0, avail = W - 2 * pad;
        float lw = tp.measureText(L), rw = tp.measureText(R), pw = preview == null ? 0 : tp.measureText(preview);
        boolean one = lw + rw + (preview != null ? pw + th * 2 : 0) + th * 1.5f + dotW <= avail;
        float row = th * 1.35f;
        if (one) {
            p.setColor(0xAA0E1116);
            c.drawRect(0, 0, W, th * 1.9f, p);
            tp.setColor(0xFFFFFFFF);
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText(L, pad, th * 1.3f, tp);
            tp.setTextAlign(Paint.Align.RIGHT);
            tp.setColor(0xFFFFC93C);
            c.drawText(R, W - pad - dotW, th * 1.3f, tp);
            if (preview != null) {
                tp.setTextAlign(Paint.Align.CENTER);
                tp.setColor(0xFFBFE3FF);
                c.drawText(preview, W / 2f, th * 1.3f, tp);
            }
            if (camUsed) {
                p.setColor(tipSeen ? 0xFF3DDC84 : 0x66FFFFFF);
                c.drawCircle(W - pad - th * 0.4f, th * 0.95f, th * 0.28f, p);
            }
            return;
        }
        boolean pvSame = preview != null && rw + pw + th * 1.5f <= avail;
        int rows = 2 + (preview != null && !pvSame ? 1 : 0);
        float barH = th * 0.45f + rows * row;
        p.setColor(0xAA0E1116);
        c.drawRect(0, 0, W, barH, p);
        tp.setTextAlign(Paint.Align.LEFT);
        float y = th * 0.25f + th * 1.05f;
        tp.setColor(0xFFFFFFFF);
        c.drawText(fit(L, avail - dotW), pad, y, tp);
        if (camUsed) {
            p.setColor(tipSeen ? 0xFF3DDC84 : 0x66FFFFFF);
            c.drawCircle(W - pad - th * 0.4f, y - th * 0.35f, th * 0.28f, p);
        }
        y += row;
        tp.setColor(0xFFFFC93C);
        c.drawText(fit(R, avail), pad, y, tp);
        if (preview != null) {
            tp.setColor(0xFFBFE3FF);
            if (pvSame) {
                tp.setTextAlign(Paint.Align.RIGHT);
                c.drawText(preview, W - pad, y, tp);
            } else {
                y += row;
                c.drawText(fit(preview, avail), pad, y, tp);
            }
        }
    }

    private void drawCard(Canvas c) {
        float cw = Math.min(W * 0.42f, H * 0.95f), pad = cw * 0.06f;
        float t1 = cw * 0.15f, t2 = cw * 0.068f;
        boolean bar = !Float.isNaN(timing);
        float ch = pad * 2 + t1 + t2 * 1.5f * ((cardLine1 != null ? 1 : 0) + (cardLine2 != null ? 1 : 0)) + (bar ? t2 * 3.2f : 0);
        float x0 = W - cw - pad, y0 = H * 0.16f;
        RectF r = new RectF(x0, y0, x0 + cw, y0 + ch);
        p.setShader(null);
        p.setColor(0xE60E1116);
        c.drawRoundRect(r, pad, pad, p);
        p.setColor(cardColor);
        c.drawRect(x0, y0 + pad, x0 + pad * 0.35f, y0 + ch - pad, p);
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTextSize(t1);
        tp.setColor(cardColor);
        float y = y0 + pad + t1 * 0.85f;
        c.drawText(cardTitle, x0 + pad * 1.2f, y, tp);
        tp.setTextSize(t2);
        tp.setColor(0xFFFFFFFF);
        if (cardLine1 != null) {
            y += t2 * 1.6f;
            c.drawText(fit(cardLine1, cw - pad * 2.2f), x0 + pad * 1.2f, y, tp);
        }
        if (cardLine2 != null) {
            y += t2 * 1.45f;
            tp.setColor(0xFFB8C0CC);
            c.drawText(fit(cardLine2, cw - pad * 2.2f), x0 + pad * 1.2f, y, tp);
        }
        if (bar) {
            float bx0 = x0 + pad * 1.2f, bx1 = x0 + cw - pad, by = y + t2 * 1.6f;
            float range = 0.15f;
            p.setColor(0xFF2A313B);
            c.drawRoundRect(new RectF(bx0, by, bx1, by + t2 * 0.6f), t2 * 0.3f, t2 * 0.3f, p);
            float mid = (bx0 + bx1) / 2f, half = (bx1 - bx0) / 2f;
            p.setColor(0xFF3DDC84);
            float g = half * 0.035f / range;
            c.drawRect(mid - g, by, mid + g, by + t2 * 0.6f, p);
            float m = mid + half * Math.max(-1f, Math.min(1f, timing / range));
            p.setColor(0xFFFFFFFF);
            c.drawCircle(m, by + t2 * 0.3f, t2 * 0.45f, p);
            tp.setTextSize(t2 * 0.8f);
            tp.setColor(0xFF9AA4B2);
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText("빠름", bx0, by + t2 * 1.75f, tp);
            tp.setTextAlign(Paint.Align.RIGHT);
            c.drawText("늦음", bx1, by + t2 * 1.75f, tp);
        }
    }

    private String fit(String s, float maxW) {
        if (tp.measureText(s) <= maxW) return s;
        while (s.length() > 2 && tp.measureText(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private void drawCenter(Canvas c, String s) {
        float th = Math.max(18f, H * 0.06f);
        tp.setTextSize(th);
        tp.setTextAlign(Paint.Align.CENTER);
        float w = tp.measureText(s) + th * 1.4f;
        p.setShader(null);
        p.setColor(0xCC0E1116);
        RectF r = new RectF(W / 2f - w / 2f, H * 0.82f - th * 1.1f, W / 2f + w / 2f, H * 0.82f + th * 0.6f);
        c.drawRoundRect(r, th * 0.5f, th * 0.5f, p);
        tp.setColor(0xFFFFFFFF);
        c.drawText(s, W / 2f, H * 0.82f, tp);
    }
}
