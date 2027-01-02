package com.w2.pitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.List;

/** Draws the strike zone, pitch marks and the last ball path over the camera picture. */
final class OverlayView extends View {

    interface Host {
        CameraController camera();

        /** Zone on the view, or null when it can't be placed yet. */
        RectF zoneOnView();

        void setZoneFromView(RectF r, boolean done);

        List<Game.Pitch> currentAtBat();

        void onSampleTap(float x, float y);

        /** Side of the zone the ball comes from, on the screen: 0 below, 1 above, 2 left, 3 right. */
        int entrySide();

        /** Two fingers: zoom by factor around the focus, and slide by how far the focus moved. */
        void onPinch(float factor, float focusX, float focusY, float prevFocusX, float prevFocusY);

        /** Entry band depth (part of the shown picture from the pitcher's edge), or below 0 when off. */
        float gateDepth();

        /** How much of the gap between the picture's edge and the zone the band may take (0..1). */
        float gateShare();

        void setGateDepth(float d, boolean done);

        /** Saved glove top and bottom on the screen, or null. */
        float[] calLinesOnView();
    }

    static final int MODE_ZONE = 1;
    static final int MODE_LIVE = 2;

    private final Host host;
    int mode = MODE_ZONE;
    boolean sampling;
    /** True while picking a colour to ignore (glove, clothes) instead of the ball colour. */
    boolean samplingIgnore;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();

    private float[] trackView; // x,y pairs on the view
    // debug view: what the detector looked at in the last frame
    private float[] dbg;
    private int dbgN;
    private String dbgWhy;
    private long dbgAt;
    boolean debugOn;
    private long trackAt;

    // 0.8.5 set by the activity
    /** Screen height of the camera's own level line (its centre), or NaN: shown on the zone screen as a placing guide. */
    float guideY = Float.NaN;
    /** Side camera: also mark where the plate should sit across the picture. */
    boolean guideSide;
    /**
     * 1.3.0 플레이트 보이기 on the zone screen: -1 off, else the camera spot (0 behind the pitcher, 1 on the
     * floor in front of the catcher, 2 above the catcher's head). Only a drawing to place the phone by.
     */
    int plateCam = -1;
    /** 1.3.4: how high the zone's bottom is over the floor (m), which makes the gap to the plate */
    float plateGapM = 0.4f;
    /**
     * 1.4.22 people to place the phone by (원님's pictures, see FieldFigure): -1 off, else the spot
     * (0 behind the pitcher, 1 on the floor, 2 behind the catcher, 3 the side camera)
     */
    int figCam = -1;
    /** the pitcher throws right-handed (behind the catcher) */
    boolean figRightHand = true;
    /** side camera: the pitcher is on the left of the picture */
    boolean figPitcherLeft = true;
    /** 1.4.32 side camera: the batter bats right-handed */
    boolean figBatterRhb = true;
    /** pitching distance (m), for the pitcher's size behind the catcher */
    float figPitchM = 4.5f;
    /** the phone's tilt down (degrees) and the good range, or NaN for no bar */
    float tiltNow = Float.NaN, tiltLo, tiltHi;
    /** Glove height check: 0 off, 1 picture locked (taking shots), 2 moving the yellow line on a still picture. */
    int calMode;
    float calLineY = Float.NaN;
    String calLabel = "";
    private final Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static final int DRAG_NONE = 0, DRAG_MOVE = 1, DRAG_SIZE = 2, DRAG_GATE = 3;
    private int drag = DRAG_NONE;
    private float downX, downY;
    private final RectF startRect = new RectF();
    private final ScaleGestureDetector scaler;
    private boolean pinching;
    private float lastFx, lastFy;

    OverlayView(Context c, Host host) {
        super(c);
        this.host = host;
        stroke.setStyle(Paint.Style.STROKE);
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(Ui.dp(1));
        dash.setColor(0x66FFFFFF);
        dash.setPathEffect(new DashPathEffect(new float[]{Ui.dp(4), Ui.dp(4)}, 0));
        txt.setTextAlign(Paint.Align.CENTER);
        guide.setStyle(Paint.Style.STROKE);
        guide.setStrokeWidth(Ui.dp(2));
        guide.setColor(0xE64FD1E8);
        guide.setPathEffect(new DashPathEffect(new float[]{Ui.dp(8), Ui.dp(6)}, 0));
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                pinching = true;
                drag = DRAG_NONE;
                lastFx = d.getFocusX();
                lastFy = d.getFocusY();
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                OverlayView.this.host.onPinch(d.getScaleFactor(), d.getFocusX(), d.getFocusY(), lastFx, lastFy);
                lastFx = d.getFocusX();
                lastFy = d.getFocusY();
                return true;
            }
        });
        scaler.setQuickScaleEnabled(false);
    }

    /** 1.4.32: the side camera's two judging planes (the plate's front and back edge) drawn on the zone */
    boolean sidePlanes;
    private float pfY = Float.NaN, pbY = Float.NaN;
    private boolean pfIn, pbIn;
    private long planesAt;

    /** where the last ball crossed the front and back planes, and whether each was within the zone's height */
    void showPlanes(float fx, float fy, boolean fin, float bx, float by, boolean bin) {
        pfY = fy;
        pbY = by;
        pfIn = fin;
        pbIn = bin;
        planesAt = SystemClock.uptimeMillis();
        invalidate();
        postInvalidateDelayed(2600);
    }

    /** 1.4.33: glowing ball path, and the slow replay box after a pitch */
    boolean glowOn = true;
    private PitchReplay.Clip clip;
    private long clipAt;
    private final RectF clipBox = new RectF();

    void showClip(PitchReplay.Clip c) {
        if (clip != null && clip != c) clip.recycle();
        clip = c;
        clipAt = SystemClock.uptimeMillis();
        invalidate();
    }

    /** the replay box in a corner away from the zone, about 40% of the screen's width */
    private void drawClip(Canvas c, RectF z) {
        PitchReplay.Clip k = clip;
        if (k == null) return;
        if (mode != MODE_LIVE || !glowOn) {
            k.recycle();
            clip = null;
            return;
        }
        float W = getWidth(), H = getHeight();
        float bw = Math.min(W * 0.42f, Ui.dp(260)), bh = bw / Math.max(0.3f, k.aspect);
        if (bh > H * 0.45f) {
            bh = H * 0.45f;
            bw = bh * k.aspect;
        }
        boolean zoneRight = z == null || z.centerX() > W / 2f, zoneLow = z == null || z.centerY() > H / 2f;
        float m = Ui.dp(8);
        float left = zoneRight ? m : W - bw - m;
        float top = zoneLow ? Ui.dp(64) : H - bh - Ui.dp(120);
        clipBox.set(left, top, left + bw, top + bh);
        if (!k.draw(c, fill, txt, clipBox, SystemClock.uptimeMillis() - clipAt)) {
            k.recycle();
            clip = null;
            return;
        }
        postInvalidateOnAnimation();
    }

    void showTrack(float[] track) {
        trackView = track;
        trackAt = SystemClock.uptimeMillis();
        invalidate();
        postInvalidateDelayed(2600);
    }

    void showDebug(float[] d, int n, String why) {
        dbg = d;
        dbgN = n;
        dbgWhy = why;
        dbgAt = SystemClock.uptimeMillis();
        invalidate();
    }

    private void drawDebug(Canvas c) {
        CameraController cam = host.camera();
        if (cam == null || !cam.mapReady()) return;
        float[] d = dbg;
        if (d != null && SystemClock.uptimeMillis() - dbgAt < 500) {
            android.graphics.PointF a = cam.toView(d[0], d[1]), b = cam.toView(d[2], d[3]);
            tmp.set(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.max(a.x, b.x), Math.max(a.y, b.y));
            dash.setColor(0x9966C2FF);
            c.drawRect(tmp, dash);
            dash.setColor(0x66FFFFFF);
            for (int i = 0; i < dbgN; i++) {
                int o = 4 + i * 4;
                android.graphics.PointF p = cam.toView(d[o], d[o + 1]);
                android.graphics.PointF q = cam.toView(d[o] + d[o + 2], d[o + 1]);
                float r = Math.max(Ui.dp(4), (float) Math.hypot(q.x - p.x, q.y - p.y));
                int kind = (int) d[o + 3];
                if (kind == 3) {
                    fill.setColor(0xFFFFC93C);
                    c.drawCircle(p.x, p.y, Ui.dp(3), fill);
                    continue;
                }
                stroke.setStrokeWidth(Ui.dp(kind == 2 ? 3 : 1.5f));
                stroke.setColor(kind == 2 ? 0xFFFFC93C : (kind == 1 ? 0xFF66C2FF : 0x99FF6B5E));
                c.drawCircle(p.x, p.y, r + Ui.dp(kind == 2 ? 4 : 2), stroke);
            }
        }
        // legend and the last reason a track was thrown away
        txt.setTextAlign(Paint.Align.LEFT);
        txt.setTypeface(Typeface.DEFAULT);
        txt.setTextSize(Ui.dp(12));
        float x = Ui.dp(10), y = getHeight() - Ui.dp(12);
        String legend = "감지 확인: 노랑=공으로 봄  파랑=공 후보  빨강=공 아님  점선=보는 범위";
        fill.setColor(0xB30E1116);
        c.drawRect(0, y - Ui.dp(16), Math.min(getWidth(), txt.measureText(legend) + Ui.dp(20)), y + Ui.dp(6), fill);
        txt.setColor(Ui.SUB2);
        c.drawText(legend, x, y, txt);
        if (dbgWhy != null) {
            float y2 = y - Ui.dp(22);
            String w = "마지막: " + dbgWhy;
            c.drawRect(0, y2 - Ui.dp(16), txt.measureText(w) + Ui.dp(20), y2 + Ui.dp(6), fill);
            txt.setColor(0xFFFF6B5E);
            c.drawText(w, x, y2, txt);
        }
        txt.setTextAlign(Paint.Align.CENTER);
    }

    /** The entry band on the view (null when off or not placed yet); handle = its inner edge's handle point. */
    private RectF gateRect(float[] handle) {
        float d = host.gateDepth();
        CameraController cam = host.camera();
        if (d <= 0 || cam == null || !cam.mapReady()) return null;
        float l = cam.offX, t = cam.offY, w = cam.dispW, h = cam.dispH;
        RectF r;
        switch (host.entrySide()) {
            case 1: r = new RectF(l, t, l + w, t + d * h); if (handle != null) { handle[0] = l + w * 0.2f; handle[1] = r.bottom; } break;
            case 2: r = new RectF(l, t, l + d * w, t + h); if (handle != null) { handle[0] = r.right; handle[1] = t + h * 0.2f; } break;
            case 3: r = new RectF(l + w - d * w, t, l + w, t + h); if (handle != null) { handle[0] = r.left; handle[1] = t + h * 0.2f; } break;
            default: r = new RectF(l, t + h - d * h, l + w, t + h); if (handle != null) { handle[0] = l + w * 0.2f; handle[1] = r.top; } break;
        }
        return r;
    }

    private void drawGate(Canvas c) {
        float[] hp = new float[2];
        RectF g = gateRect(hp);
        if (g == null) return;
        int side = host.entrySide();
        boolean zoneMode = mode == MODE_ZONE;
        if (zoneMode) {
            fill.setColor(0x2E3DDC84);
            c.drawRect(g, fill);
        }
        stroke.setColor(zoneMode ? Ui.GREEN : 0x803DDC84);
        stroke.setStrokeWidth(Ui.dp(zoneMode ? 2 : 1));
        switch (side) {
            case 1: c.drawLine(g.left, g.bottom, g.right, g.bottom, stroke); break;
            case 2: c.drawLine(g.right, g.top, g.right, g.bottom, stroke); break;
            case 3: c.drawLine(g.left, g.top, g.left, g.bottom, stroke); break;
            default: c.drawLine(g.left, g.top, g.right, g.top, stroke); break;
        }
        if (!zoneMode) return;
        fill.setColor(Ui.GREEN);
        c.drawCircle(hp[0], hp[1], Ui.dp(10), fill);
        stroke.setColor(Ui.BG);
        stroke.setStrokeWidth(Ui.dp(2.5f));
        c.drawCircle(hp[0], hp[1], Ui.dp(8.5f), stroke);
        txt.setTextSize(Ui.dp(12));
        txt.setTypeface(Typeface.DEFAULT_BOLD);
        txt.setTextAlign(Paint.Align.LEFT);
        String label = "입구 띠: 공이 여기서 나타나야 해요 (선을 끌어 맞추기)";
        float tw = txt.measureText(label);
        float lx = hp[0] + Ui.dp(16), ly = hp[1] + (side == 1 ? Ui.dp(22) : -Ui.dp(12));
        if (side >= 2) {
            lx = side == 2 ? hp[0] + Ui.dp(16) : hp[0] - Ui.dp(16) - tw;
            ly = hp[1] + Ui.dp(5);
        }
        lx = Math.max(Ui.dp(4), Math.min(getWidth() - tw - Ui.dp(4), lx));
        tmp.set(lx - Ui.dp(6), ly - Ui.dp(15), lx + tw + Ui.dp(6), ly + Ui.dp(6));
        fill.setColor(0xC70E1116);
        c.drawRoundRect(tmp, Ui.dp(6), Ui.dp(6), fill);
        txt.setColor(Ui.GREEN);
        c.drawText(label, lx, ly, txt);
        txt.setTextAlign(Paint.Align.CENTER);
    }

    @Override
    protected void onDraw(Canvas c) {
        drawGate(c);
        RectF z = host.zoneOnView();
        if (mode == MODE_ZONE && calMode == 0 && figCam >= 0) drawFigures(c, z);
        if (z != null) drawZone(c, z);
        if (mode == MODE_ZONE && calMode == 0) drawGuide(c);
        if (mode == MODE_ZONE && calMode == 0 && !Float.isNaN(tiltNow)) drawTilt(c);
        if (mode == MODE_ZONE && calMode == 0 && plateCam >= 0 && z != null) drawPlate(c, z);
        float[] cl = mode == MODE_ZONE || calMode != 0 ? host.calLinesOnView() : null;
        if (cl != null && z != null) drawCalLines(c, z, cl);
        if (calMode == 2 && !Float.isNaN(calLineY)) drawCalEdit(c);
        if (debugOn && mode == MODE_LIVE) drawDebug(c);

        if (trackView != null && SystemClock.uptimeMillis() - trackAt < 2500) {
            if (glowOn && trackView.length >= 4) {
                // 1.4.33: the path as a glowing trail under the dots
                android.graphics.Path tp = new android.graphics.Path();
                tp.moveTo(trackView[0], trackView[1]);
                for (int i = 2; i + 1 < trackView.length; i += 2) tp.lineTo(trackView[i], trackView[i + 1]);
                Glow.haloPath(c, stroke, tp, 0xFFFFD166, Ui.dp(3));
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(Ui.dp(2));
                stroke.setColor(0xCCFFD166);
                c.drawPath(tp, stroke);
            }
            fill.setColor(0xCCFFFFFF);
            float r = Ui.dp(3);
            for (int i = 0; i + 1 < trackView.length; i += 2) {
                c.drawCircle(trackView[i], trackView[i + 1], r, fill);
            }
            int n = trackView.length;
            if (n >= 2) {
                stroke.setColor(0xFFFFFFFF);
                stroke.setStrokeWidth(Ui.dp(2));
                c.drawCircle(trackView[n - 2], trackView[n - 1], Ui.dp(9), stroke);
            }
        }

        drawClip(c, z);

        if (sampling) {
            fill.setColor(0x99000000);
            c.drawRect(0, 0, getWidth(), getHeight(), fill);
            txt.setColor(Ui.TEXT);
            txt.setTextSize(Ui.dp(17));
            txt.setTypeface(Typeface.DEFAULT_BOLD);
            c.drawText(samplingIgnore ? "화면에서 글러브(또는 옷)를 눌러 주세요" : "화면에서 공을 눌러 주세요",
                    getWidth() / 2f, getHeight() / 2f, txt);
            txt.setTypeface(Typeface.DEFAULT);
            txt.setTextSize(Ui.dp(13));
            txt.setColor(Ui.SUB2);
            c.drawText(samplingIgnore ? "누른 곳의 색은 공으로 보지 않아요" : "공을 존 근처에 들고 있으면 잘 돼요",
                    getWidth() / 2f, getHeight() / 2f + Ui.dp(26), txt);
        }
    }

    /** A small label with a dark back, left-aligned at x. */
    private void tag(Canvas c, String s, float x, float y, int color) {
        txt.setTextAlign(Paint.Align.LEFT);
        txt.setTypeface(Typeface.DEFAULT);
        txt.setTextSize(Ui.dp(11));
        float tw = txt.measureText(s);
        x = Math.max(Ui.dp(4), Math.min(getWidth() - tw - Ui.dp(10), x));
        tmp.set(x - Ui.dp(5), y - Ui.dp(13), x + tw + Ui.dp(5), y + Ui.dp(5));
        fill.setColor(0xC70E1116);
        c.drawRoundRect(tmp, Ui.dp(5), Ui.dp(5), fill);
        txt.setColor(color);
        c.drawText(s, x, y, txt);
        txt.setTextAlign(Paint.Align.CENTER);
    }

    /** the plain camera seen from each spot: height over the floor and distance to the plate's front edge (m), as drawPlate */
    private static float[] spotModel(int cam) {
        if (cam == 0) return new float[]{1.2f, 12f};
        if (cam == 2) return new float[]{1.6f, 1.1f};
        return new float[]{0.15f, 2.0f};
    }

    /**
     * 1.4.22: the people as each spot should see them, placed from the zone like the plate drawing
     * (through the same plain camera), so they line up with real people when the phone is in the right place.
     */
    private void drawFigures(Canvas c, RectF z) {
        int w = getWidth(), h = getHeight();
        if (w < 10 || h < 10) return;
        if (figCam == 3) {
            int k = figPitcherLeft ? FieldFigure.CATCHER_SIDE_LEFT : FieldFigure.CATCHER_SIDE_RIGHT;
            if (z != null && z.height() > Ui.dp(8)) {
                // 1.4.32: the batter across the plate, chest to the phone, sized so his knees and the middle of
                // his shoulders and hips meet the zone's bottom and top (where the zone comes from his body)
                float bh = Math.min(z.height() / 0.32f, h * 0.92f);
                float feet = z.bottom + 0.28f * bh;
                BatterFigure.draw(c, z.centerX(), feet, bh, figPitcherLeft ? 1 : -1, BatterFigure.VIEW_FRONT, figBatterRhb, 110);
                txt.setTextSize(Ui.dp(11));
                txt.setTypeface(Typeface.DEFAULT_BOLD);
                tagCentered(c, "타자 자리 · " + (figBatterRhb ? "우타" : "좌타") + " · 가슴이 폰 쪽",
                        z.centerX(), Math.max(Ui.dp(14), feet - bh - Ui.dp(6)), 0xFFE0E6EE);
            }
            if (z != null && z.width() > Ui.dp(8)) {
                float pxPerM = z.width() / 0.432f;
                float fh = Math.min(1.1f * pxPerM, h * 0.6f);
                float foot = Math.min(h - Ui.dp(8), z.bottom + Math.max(0f, plateGapM) * pxPerM);
                float half = FieldFigure.widthAt(k, fh) / 2;
                float cx = figPitcherLeft ? z.right + 0.2f * pxPerM + half * 0.6f : z.left - 0.2f * pxPerM - half * 0.6f;
                FieldFigure.draw(c, k, cx, foot, fh);
            } else {
                FieldFigure.draw(c, k, w * (figPitcherLeft ? 0.62f : 0.38f), h * 0.72f, h * 0.24f);
            }
            return;
        }
        if (figCam == 2) {
            // the catcher's back at the bottom left (the phone looks over his throwing-arm shoulder)
            int kb = FieldFigure.CATCHER_BACK_CLOSE;
            float bw = Math.min(w * 0.8f, h * 0.45f / FieldFigure.aspect(kb));
            FieldFigure.drawCorner(c, kb, 0, h, bw);
        }
        float[] m = spotModel(figCam);
        float camH = m[0], dZone = m[1];
        if (z == null || z.width() < Ui.dp(8)) {
            // no zone yet: where they sit when the phone is in the usual place
            if (figCam == 2) FieldFigure.draw(c, figRightHand ? FieldFigure.PITCHER_RIGHT : FieldFigure.PITCHER_LEFT, w * 0.5f, h * 0.43f, h * 0.23f);
            else {
                FieldFigure.draw(c, FieldFigure.CATCHER_FRONT, w * 0.5f, h * 0.66f, h * 0.22f);
            }
            return;
        }
        float pxPerM = z.width() / 0.432f;
        float front = z.bottom + Math.max(0f, plateGapM) * pxPerM;
        float horizon = front - camH * pxPerM;
        float cx = z.centerX();
        if (figCam == 2) {
            float d = dZone + Math.max(1f, figPitchM) + 0.3f, k = dZone / d;
            float foot = horizon + camH * pxPerM * k;
            float fh = 1.6f * pxPerM * k;
            FieldFigure.draw(c, figRightHand ? FieldFigure.PITCHER_RIGHT : FieldFigure.PITCHER_LEFT, cx, foot, fh);
        } else {
            // the catcher crouched behind the plate's point (about 0.7 m behind its front edge), 1.1 m tall
            float d = dZone + 0.7f, k = dZone / d;
            float foot = horizon + camH * pxPerM * k;
            float fh = 1.1f * pxPerM * k;
            if (fh > h * 0.8f) fh = h * 0.8f;
            FieldFigure.draw(c, FieldFigure.CATCHER_FRONT, cx, foot, fh);
        }
    }


    /** the phone's tilt on a short bar at the right edge, with the good range in green */
    private void drawTilt(Canvas c) {
        int w = getWidth(), h = getHeight();
        float x0 = w - Ui.dp(22), y0 = h * 0.30f, y1 = h * 0.62f, bw = Ui.dp(10);
        tmp.set(x0, y0, x0 + bw, y1);
        fill.setColor(0x99000000);
        c.drawRoundRect(tmp, bw / 2, bw / 2, fill);
        float span = 30f;
        float lo = y0 + (Math.max(-15f, tiltLo) + 15f) / span * (y1 - y0);
        float hi = y0 + (Math.min(15f, tiltHi) + 15f) / span * (y1 - y0);
        tmp.set(x0 + Ui.dp(2), lo, x0 + bw - Ui.dp(2), hi);
        fill.setColor(0xAA3DDC84);
        c.drawRect(tmp, fill);
        float t = Math.max(-15f, Math.min(15f, tiltNow));
        float y = y0 + (t + 15f) / span * (y1 - y0);
        boolean ok = tiltNow >= tiltLo && tiltNow <= tiltHi;
        fill.setColor(ok ? Ui.GREEN : Ui.YELLOW);
        android.graphics.Path p = new android.graphics.Path();
        p.moveTo(x0 - Ui.dp(10), y - Ui.dp(7));
        p.lineTo(x0 - Ui.dp(10), y + Ui.dp(7));
        p.lineTo(x0 - Ui.dp(1), y);
        p.close();
        c.drawPath(p, fill);
        txt.setTextAlign(Paint.Align.CENTER);
        txt.setTypeface(Typeface.DEFAULT);
        txt.setTextSize(Ui.dp(11));
        txt.setColor(0xFFE8EDF3);
        c.drawText("숙임", x0 + bw / 2, y1 + Ui.dp(14), txt);
    }

    /** The camera's level line (and for the side camera where the plate goes), to help place the phone. */
    private void drawGuide(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (!Float.isNaN(guideY) && guideY > Ui.dp(4) && guideY < h - Ui.dp(4)) {
            c.drawLine(0, guideY, w, guideY, guide);
            tag(c, "폰 높이선: 존 가운데가 이 선 가까이 오게", Ui.dp(10), guideY - Ui.dp(6), 0xFF4FD1E8);
        }
        if (guideSide) {
            float x0 = w * 0.3f, x1 = w * 0.7f;
            c.drawLine(x0, Ui.dp(110), x0, h - Ui.dp(80), guide);
            c.drawLine(x1, Ui.dp(110), x1, h - Ui.dp(80), guide);
            tag(c, "홈플레이트는 이 사이 가운데, 앞뒤 1m씩 보이게", x0, Ui.dp(128), 0xFF4FD1E8);
        }
    }

    /**
     * The home plate as each camera spot sees it, placed from the zone box (the zone stands on the plate):
     * behind the pitcher: far away, so a thin pentagon under the knees, the flat front edge toward the
     * camera and the point away; above the catcher's head: seen from above, the point toward the
     * camera; on the floor: right in front of the phone, the point toward the camera. 1.3.3: one real
     * plate shape through a pinhole camera for all three. Rough on purpose: it helps put the phone in
     * the same place each time.
     */
    private void drawPlate(Canvas c, RectF z) {
        // 1.3.4: a real home plate (43.2 cm wide edge toward the pitcher, 21.6 cm sides, 30.5 cm
        // slants) as one plain pinhole camera sees it from each spot. The zone stands right over the
        // plate's front edge and is as wide as the plate, which gives the size. The zone's bottom is
        // plateGapM above the floor (the knee), so at that same distance the floor is plateGapM
        // lower on the picture: that is the gap between the zone and the plate, set with －/＋.
        float pxPerM = z.width() / 0.432f;
        float gap = Math.max(0f, plateGapM) * pxPerM;
        float camH, dZone;
        boolean fromPitcher;
        if (plateCam == 0) {          // behind the pitcher, on a tripod
            camH = 1.2f;
            dZone = 12f;
            fromPitcher = true;
        } else if (plateCam == 2) {   // above the catcher's head
            camH = 1.6f;
            dZone = 1.1f;
            fromPitcher = false;
        } else {                      // 1.4.4: on the floor between the pitcher and the catcher, looking at the catcher
            camH = 0.15f;             // a small tripod
            dZone = 2.0f;             // about 2 m in front of the plate
            fromPitcher = true;       // the flat edge (pitcher side) is nearest the phone, the point toward the catcher
        }
        float cx = z.centerX(), front = z.bottom + gap;
        float horizon = front - camH * pxPerM;
        // plate corners: x across, d from the front edge (pitcher side) toward the point (catcher side)
        float[][] pc = {{-0.216f, 0f}, {0.216f, 0f}, {0.216f, 0.216f}, {0f, 0.432f}, {-0.216f, 0.216f}};
        float[] xs = new float[5], ys = new float[5];
        for (int i = 0; i < 5; i++) {
            float depth = fromPitcher ? dZone + pc[i][1] : dZone - pc[i][1];
            float k = dZone / depth;
            xs[i] = cx + pc[i][0] * pxPerM * k;
            ys[i] = horizon + camH * pxPerM * k;
        }
        float top = Float.MAX_VALUE, bot = -Float.MAX_VALUE, left = Float.MAX_VALUE, right = -Float.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            top = Math.min(top, ys[i]);
            bot = Math.max(bot, ys[i]);
            left = Math.min(left, xs[i]);
            right = Math.max(right, xs[i]);
        }
        // from far away (behind the pitcher) the plate is almost a line: open it up a little so the
        // five-sided shape can still be seen (the width and the front edge stay where they are)
        float minH = 0.28f * (right - left);
        if (bot - top < minH && bot > top) {
            float k = minH / (bot - top), at = fromPitcher ? bot : top;
            for (int i = 0; i < 5; i++) ys[i] = at + (ys[i] - at) * k;
            if (fromPitcher) top = bot - minH;
            else bot = top + minH;
        }
        // keep it on the picture: the front edge stays at its gap, only the far part is pressed
        float maxB = getHeight() - Ui.dp(16);
        if (bot > maxB) {
            float edge = fromPitcher ? bot : top;
            if (edge > maxB - Ui.dp(12)) {
                float up = edge - (maxB - Ui.dp(12));
                for (int i = 0; i < 5; i++) ys[i] -= up;
                top -= up;
                bot -= up;
                edge -= up;
            }
            if (bot > maxB && bot > edge) {
                float k = (maxB - edge) / (bot - edge);
                for (int i = 0; i < 5; i++) ys[i] = edge + (ys[i] - edge) * k;
            }
        }
        // the gap: a thin dashed line from the zone down to the plate's front edge
        float fy = fromPitcher ? Math.max(ys[0], ys[1]) : Math.min(ys[0], ys[1]);
        if (fy - z.bottom > Ui.dp(8)) {
            stroke.setColor(0x99E8EDF3);
            stroke.setStrokeWidth(Ui.dp(1));
            float dash = Ui.dp(4);
            for (float yy = z.bottom + dash; yy < fy - dash; yy += dash * 2) {
                c.drawLine(z.left, yy, z.left, Math.min(yy + dash, fy), stroke);
                c.drawLine(z.right, yy, z.right, Math.min(yy + dash, fy), stroke);
            }
        }
        android.graphics.Path pl = new android.graphics.Path();
        pl.moveTo(xs[0], ys[0]);
        for (int i = 1; i < 5; i++) pl.lineTo(xs[i], ys[i]);
        pl.close();
        fill.setColor(0x40E8EDF3);
        c.drawPath(pl, fill);
        stroke.setColor(0xFFE8EDF3);
        stroke.setStrokeWidth(Ui.dp(2));
        c.drawPath(pl, stroke);
        // a short name beside the plate (the zone already has its own labels above it)
        RectF pb = new RectF();
        pl.computeBounds(pb, true);
        float tx = pb.right + Ui.dp(6);
        if (tx > getWidth() - Ui.dp(70)) tx = pb.left - Ui.dp(66);
        tag(c, "플레이트", tx, pb.centerY() + Ui.dp(4), Ui.TEXT);
    }

    /** Saved glove heights: where the top and bottom of the zone are at the catch spot. */
    private void drawCalLines(Canvas c, RectF z, float[] calLines) {
        float ext = z.width() * 0.6f;
        float l = Math.max(0, z.left - ext), r = Math.min(getWidth(), z.right + ext);
        stroke.setColor(0xFF4FD1E8);
        stroke.setStrokeWidth(Ui.dp(1.5f));
        for (int i = 0; i < 2; i++) {
            float y = calLines[i];
            c.drawLine(l, y, r, y, stroke);
            tag(c, i == 0 ? "미트 위" : "미트 아래", r + Ui.dp(6) > getWidth() - Ui.dp(60) ? l : r + Ui.dp(6), y + Ui.dp(4), 0xFF4FD1E8);
        }
    }

    /** The line being placed on a still picture: drag it or tap the glove. */
    private void drawCalEdit(Canvas c) {
        stroke.setColor(Ui.YELLOW);
        stroke.setStrokeWidth(Ui.dp(3));
        c.drawLine(0, calLineY, getWidth(), calLineY, stroke);
        fill.setColor(Ui.YELLOW);
        c.drawCircle(getWidth() - Ui.dp(26), calLineY, Ui.dp(12), fill);
        tag(c, calLabel, Ui.dp(10), calLineY - Ui.dp(8), Ui.YELLOW);
    }

    /**
     * 1.4.32 (원님's sketch): the zone as a box over the plate, with the plate's front edge (pitcher side, orange)
     * and back edge (blue) as two upright bands. The ball must be within the zone's height at both for a strike.
     */
    private void drawSidePlanes(Canvas c, RectF z, boolean zoneMode) {
        float bw = Math.max(Ui.dp(6), z.width() * 0.09f);
        float frontX = figPitcherLeft ? z.left : z.right, backX = figPitcherLeft ? z.right : z.left;
        // the box's far side (across the plate, away from the phone): a little smaller and higher
        float k = 0.86f, fcx = z.centerX(), fcy = z.centerY() - z.height() * 0.07f;
        float l2 = fcx - z.width() * k / 2, r2 = fcx + z.width() * k / 2, t2 = fcy - z.height() * k / 2, b2 = fcy + z.height() * k / 2;
        stroke.setStrokeWidth(Ui.dp(1.2f));
        stroke.setColor(0x99FFFFFF);
        c.drawRect(l2, t2, r2, b2, stroke);
        c.drawLine(z.left, z.top, l2, t2, stroke);
        c.drawLine(z.right, z.top, r2, t2, stroke);
        c.drawLine(z.left, z.bottom, l2, b2, stroke);
        c.drawLine(z.right, z.bottom, r2, b2, stroke);
        fill.setColor(0x73FF9F43);
        c.drawRect(frontX - bw / 2, z.top, frontX + bw / 2, z.bottom, fill);
        fill.setColor(0x735AA9E6);
        c.drawRect(backX - bw / 2, z.top, backX + bw / 2, z.bottom, fill);
        if (zoneMode) {
            txt.setTextSize(Ui.dp(11));
            txt.setTypeface(Typeface.DEFAULT_BOLD);
            float ly = Math.max(Ui.dp(14), z.top - Ui.dp(8));
            tagCentered(c, "앞끝", frontX, ly, 0xFFFFB067);
            tagCentered(c, "뒤끝", backX, ly, 0xFF8CC4F0);
        }
        if (SystemClock.uptimeMillis() - planesAt < 2500) {
            float r = Math.max(Ui.dp(7), Math.min(Ui.dp(12), z.width() / 9f));
            planeDot(c, frontX, pfY, pfIn, r);
            planeDot(c, backX, pbY, pbIn, r);
        }
    }

    private void planeDot(Canvas c, float x, float y, boolean in, float r) {
        if (Float.isNaN(y)) return;
        y = Math.max(r + Ui.dp(2), Math.min(getHeight() - r - Ui.dp(2), y));
        fill.setColor(0xE6000000);
        c.drawCircle(x, y, r + Ui.dp(2), fill);
        fill.setColor(in ? 0xFF3DDC84 : 0xFFFF5A4F);
        c.drawCircle(x, y, r, fill);
    }

    private void tagCentered(Canvas c, String s, float x, float y, int color) {
        float tw = txt.measureText(s) + Ui.dp(10);
        tmp.set(x - tw / 2, y - Ui.dp(13), x + tw / 2, y + Ui.dp(4));
        fill.setColor(0xC70E1116);
        c.drawRoundRect(tmp, Ui.dp(5), Ui.dp(5), fill);
        txt.setColor(color);
        txt.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y, txt);
    }

    private void drawZone(Canvas c, RectF z) {
        boolean zoneMode = mode == MODE_ZONE;
        fill.setColor(zoneMode ? 0x24FFC93C : 0x0DFFFFFF);
        c.drawRect(z, fill);
        for (int i = 1; i <= 2; i++) {
            float x = z.left + z.width() * i / 3f;
            float y = z.top + z.height() * i / 3f;
            c.drawLine(x, z.top, x, z.bottom, dash);
            c.drawLine(z.left, y, z.right, y, dash);
        }
        stroke.setStrokeWidth(Ui.dp(2));
        stroke.setColor(zoneMode ? Ui.YELLOW : 0xD9FFFFFF);
        c.drawRect(z, stroke);
        if (sidePlanes) drawSidePlanes(c, z, zoneMode);

        if (zoneMode) {
            fill.setColor(Ui.YELLOW);
            c.drawCircle(z.right, z.bottom, Ui.dp(11), fill);
            stroke.setColor(Ui.BG);
            stroke.setStrokeWidth(Ui.dp(3));
            c.drawCircle(z.right, z.bottom, Ui.dp(9.5f), stroke);
            txt.setTextSize(Ui.dp(12));
            txt.setColor(Ui.TEXT);
            txt.setTypeface(Typeface.DEFAULT);
            String label = "홈플레이트 바로 위";
            float tw = txt.measureText(label) + Ui.dp(14);
            float ty = z.bottom + Ui.dp(22);
            if (ty + Ui.dp(10) > getHeight()) ty = z.top - Ui.dp(12);
            tmp.set(z.centerX() - tw / 2, ty - Ui.dp(15), z.centerX() + tw / 2, ty + Ui.dp(6));
            fill.setColor(0xC70E1116);
            c.drawRoundRect(tmp, Ui.dp(6), Ui.dp(6), fill);
            c.drawText(label, z.centerX(), ty, txt);
            drawEntryArrow(c, z);
        } else {
            List<Game.Pitch> ps = host.currentAtBat();
            float d = Math.max(Ui.dp(17), Math.min(Ui.dp(24), z.width() / 5f));
            txt.setTypeface(Typeface.DEFAULT_BOLD);
            txt.setTextSize(d * 0.6f);
            for (int i = 0; i < ps.size(); i++) {
                Game.Pitch p = ps.get(i);
                if (!p.hasPos()) continue;
                // a ball far outside still shows, at the edge of the picture
                float x = Math.max(d / 2 + Ui.dp(4), Math.min(getWidth() - d / 2 - Ui.dp(4), z.left + p.nx * z.width()));
                float y = Math.max(d / 2 + Ui.dp(4), Math.min(getHeight() - d / 2 - Ui.dp(4), z.top + p.ny * z.height()));
                boolean lastOne = i == ps.size() - 1;
                // a dark outline under every dot, so it shows on a dark shirt and on a light wall
                fill.setColor(0xE6000000);
                c.drawCircle(x, y, d / 2 + Ui.dp(lastOne ? 5 : 2), fill);
                if (lastOne) {
                    stroke.setColor(0xFFFFFFFF);
                    stroke.setStrokeWidth(Ui.dp(2.5f));
                    c.drawCircle(x, y, d / 2 + Ui.dp(3), stroke);
                }
                // strike: yellow, ball: bright green, both filled so they stand out
                fill.setColor(p.strike ? Ui.YELLOW : Ui.GREEN);
                c.drawCircle(x, y, d / 2, fill);
                if (p.est) {
                    // a guess (the ball was seen only briefly): dashed white ring
                    stroke.setColor(0xFFFFFFFF);
                    stroke.setStrokeWidth(Ui.dp(2));
                    stroke.setPathEffect(new android.graphics.DashPathEffect(new float[]{Ui.dp(3), Ui.dp(3)}, 0));
                    c.drawCircle(x, y, d / 2 - Ui.dp(2), stroke);
                    stroke.setPathEffect(null);
                }
                txt.setColor(Ui.DARK_TEXT);
                c.drawText(String.valueOf(i + 1), x, y - (txt.descent() + txt.ascent()) / 2, txt);
            }
        }
    }

    /** An arrow on the pitcher's side pointing into the zone: the ball must come from there. */
    private void drawEntryArrow(Canvas c, RectF z) {
        int side = host.entrySide();
        float len = Ui.dp(40), gap = Ui.dp(side == 0 ? 40 : 14);
        float x0, y0, x1, y1;
        switch (side) {
            case 1: x1 = z.centerX() + z.width() * 0.3f; y1 = z.top - gap; x0 = x1; y0 = y1 - len; break;
            case 2: x1 = z.left - gap; y1 = z.centerY(); x0 = x1 - len; y0 = y1; break;
            case 3: x1 = z.right + gap; y1 = z.centerY(); x0 = x1 + len; y0 = y1; break;
            default: x1 = z.centerX() + z.width() * 0.3f; y1 = z.bottom + gap; x0 = x1; y0 = y1 + len; break;
        }
        stroke.setColor(Ui.GREEN);
        stroke.setStrokeWidth(Ui.dp(3));
        c.drawLine(x0, y0, x1, y1, stroke);
        float dx = x1 - x0, dy = y1 - y0;
        float l = (float) Math.hypot(dx, dy);
        dx /= l;
        dy /= l;
        float h = Ui.dp(10);
        c.drawLine(x1, y1, x1 - dx * h - dy * h * 0.7f, y1 - dy * h + dx * h * 0.7f, stroke);
        c.drawLine(x1, y1, x1 - dx * h + dy * h * 0.7f, y1 - dy * h - dx * h * 0.7f, stroke);
        txt.setTextSize(Ui.dp(11));
        txt.setTypeface(Typeface.DEFAULT_BOLD);
        txt.setColor(Ui.GREEN);
        txt.setTextAlign(Paint.Align.CENTER);
        float tx = x0, ty = y0 + (dy < 0 ? Ui.dp(14) : -Ui.dp(6));
        if (side >= 2) ty = y0 - Ui.dp(8);
        c.drawText("공 오는 쪽", tx, ty, txt);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (calMode != 0) {
            // glove height check: the picture is still, a touch only moves the yellow line
            int am = e.getActionMasked();
            if (calMode == 2 && (am == MotionEvent.ACTION_DOWN || am == MotionEvent.ACTION_MOVE || am == MotionEvent.ACTION_UP)) {
                calLineY = Math.max(0, Math.min(getHeight(), e.getY()));
                invalidate();
            }
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (sampling) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) host.onSampleTap(e.getX(), e.getY());
            return true;
        }
        if (mode != MODE_ZONE) return false;
        scaler.onTouchEvent(e);
        int am = e.getActionMasked();
        if (am == MotionEvent.ACTION_DOWN) pinching = false;
        if (pinching || e.getPointerCount() > 1) {
            drag = DRAG_NONE;
            if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) pinching = false;
            getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        RectF z = host.zoneOnView();
        CameraController cam = host.camera();
        if (z == null || cam == null || !cam.mapReady()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float x = e.getX(), y = e.getY();
                float dx = x - z.right, dy = y - z.bottom;
                float[] hp = new float[2];
                RectF g = gateRect(hp);
                if (dx * dx + dy * dy < Ui.dp(34) * Ui.dp(34)) drag = DRAG_SIZE;
                else if (g != null && nearGateLine(g, x, y)) {
                    drag = DRAG_GATE;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                else if (z.contains(x, y)) drag = DRAG_MOVE;
                else {
                    // tap outside: move the zone's centre there
                    startRect.set(z);
                    startRect.offset(x - z.centerX(), y - z.centerY());
                    clampAndSet(startRect, false);
                    drag = DRAG_MOVE;
                    z = host.zoneOnView();
                    if (z == null) return true;
                }
                downX = x;
                downY = y;
                startRect.set(z);
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP: {
                if (drag == DRAG_NONE) return true;
                if (drag == DRAG_GATE) {
                    boolean done = e.getActionMasked() == MotionEvent.ACTION_UP;
                    moveGate(e.getX(), e.getY(), z, cam, done);
                    if (done) drag = DRAG_NONE;
                    return true;
                }
                float dx = e.getX() - downX, dy = e.getY() - downY;
                RectF r = new RectF(startRect);
                if (drag == DRAG_MOVE) {
                    r.offset(dx, dy);
                } else {
                    r.right = Math.max(r.left + Ui.dp(24), r.right + dx);
                    r.bottom = Math.max(r.top + Ui.dp(24), r.bottom + dy);
                }
                boolean done = e.getActionMasked() == MotionEvent.ACTION_UP;
                clampAndSet(r, done);
                if (done) drag = DRAG_NONE;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                drag = DRAG_NONE;
                return true;
            default:
                return true;
        }
    }

    private boolean nearGateLine(RectF g, float x, float y) {
        float tol = Ui.dp(22);
        switch (host.entrySide()) {
            case 1: return Math.abs(y - g.bottom) < tol;
            case 2: return Math.abs(x - g.right) < tol;
            case 3: return Math.abs(x - g.left) < tol;
            default: return Math.abs(y - g.top) < tol;
        }
    }

    /** Drag the band's inner edge: it stays between a thin strip and half way to the zone (floor view). */
    private void moveGate(float x, float y, RectF z, CameraController cam, boolean done) {
        float l = cam.offX, t = cam.offY, w = cam.dispW, h = cam.dispH;
        float d, max;
        switch (host.entrySide()) {
            case 1: d = (y - t) / h; max = (z.top - t) / h * host.gateShare(); break;
            case 2: d = (x - l) / w; max = (z.left - l) / w * host.gateShare(); break;
            case 3: d = (l + w - x) / w; max = (l + w - z.right) / w * host.gateShare(); break;
            default: d = (t + h - y) / h; max = (t + h - z.bottom) / h * host.gateShare(); break;
        }
        d = Math.max(0.03f, Math.min(Math.max(0.03f, Math.min(0.6f, max)), d));
        host.setGateDepth(d, done);
        invalidate();
    }

    /** Keeps the rectangle inside the camera picture, then saves it. */
    void clampAndSet(RectF r, boolean done) {
        CameraController cam = host.camera();
        if (cam == null || !cam.mapReady()) return;
        float l = cam.offX, t = cam.offY, rr = cam.offX + cam.dispW, b = cam.offY + cam.dispH;
        float w = Math.min(r.width(), rr - l), h = Math.min(r.height(), b - t);
        float left = Math.max(l, Math.min(r.left, rr - w));
        float top = Math.max(t, Math.min(r.top, b - h));
        host.setZoneFromView(new RectF(left, top, left + w, top + h), done);
        invalidate();
    }
}
