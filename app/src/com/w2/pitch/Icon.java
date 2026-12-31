package com.w2.pitch;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** 1.2.0: small line icons for the home tiles and round buttons (drawn on a 24x24 grid, like the mockup). */
final class Icon extends Drawable {
    static final int HOME = 0, ROT = 1, STATS = 2, REMOTE = 3, TV = 4, AUX = 5, SET = 6, BALL = 7, BAT = 8, PLAY = 9, INFO = 10, SHARE = 11;

    private final int kind;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int sizePx;

    Icon(int kind, int color, float sizeDp) {
        this.kind = kind;
        this.sizePx = Ui.dp(sizeDp);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        setBounds(0, 0, sizePx, sizePx);
    }

    @Override
    public int getIntrinsicWidth() {
        return sizePx;
    }

    @Override
    public int getIntrinsicHeight() {
        return sizePx;
    }

    private Path path(float... xy) {
        Path pa = new Path();
        pa.moveTo(xy[0], xy[1]);
        for (int i = 2; i + 1 < xy.length; i += 2) pa.lineTo(xy[i], xy[i + 1]);
        return pa;
    }

    @Override
    public void draw(Canvas c) {
        float s = Math.min(getBounds().width(), getBounds().height()) / 24f;
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(s, s);
        p.setStrokeWidth(1.8f);
        p.setStyle(Paint.Style.STROKE);
        switch (kind) {
            case HOME:
                c.drawPath(path(3, 11, 12, 4, 21, 11), p);
                c.drawPath(path(5, 10, 5, 20, 19, 20, 19, 10), p);
                c.drawPath(path(10, 20, 10, 14, 14, 14, 14, 20), p);
                break;
            case ROT:
                c.drawArc(new RectF(4, 4, 20, 20), 180, 130, false, p);
                c.drawArc(new RectF(4, 4, 20, 20), 0, 130, false, p);
                c.drawPath(path(18, 3, 18, 7, 14, 7), p);
                c.drawPath(path(6, 21, 6, 17, 10, 17), p);
                break;
            case STATS:
                c.drawLine(5, 20, 5, 11, p);
                c.drawLine(11, 20, 11, 5, p);
                c.drawLine(17, 20, 17, 13, p);
                c.drawLine(3, 20, 21, 20, p);
                break;
            case REMOTE:
                c.drawRoundRect(new RectF(6, 3, 16, 21), 2, 2, p);
                c.drawLine(9, 7, 13, 7, p);
                c.drawCircle(11, 16, 1.3f, p);
                c.drawArc(new RectF(15, 8, 21, 14), -90, 180, false, p);
                break;
            case TV:
                c.drawRoundRect(new RectF(3, 5, 21, 17), 2, 2, p);
                c.drawLine(8, 21, 16, 21, p);
                c.drawLine(12, 17, 12, 21, p);
                break;
            case AUX:
                c.drawRoundRect(new RectF(3, 7, 15, 17), 2, 2, p);
                c.drawPath(path(15, 11, 20, 8, 20, 16, 15, 13), p);
                c.drawLine(19, 2, 19, 6, p);
                c.drawLine(17, 4, 21, 4, p);
                break;
            case SET:
                c.drawLine(4, 6, 13, 6, p);
                c.drawLine(17, 6, 20, 6, p);
                c.drawLine(4, 12, 7, 12, p);
                c.drawLine(11, 12, 20, 12, p);
                c.drawLine(4, 18, 15, 18, p);
                c.drawLine(19, 18, 20, 18, p);
                c.drawCircle(15, 6, 2, p);
                c.drawCircle(9, 12, 2, p);
                c.drawCircle(17, 18, 2, p);
                break;
            case BALL:
                c.drawCircle(12, 12, 9, p);
                c.drawArc(new RectF(1.5f, 4.5f, 11.5f, 19.5f), -60, 120, false, p);
                c.drawArc(new RectF(12.5f, 4.5f, 22.5f, 19.5f), 120, 120, false, p);
                break;
            case BAT:
                c.drawLine(5, 19, 3.5f, 20.5f, p);
                c.drawPath(path(6.5f, 17.5f, 17, 7, 20.5f, 10.5f, 10, 21, 6.5f, 17.5f), p);
                break;
            case PLAY:
                p.setStyle(Paint.Style.FILL);
                c.drawPath(path(8, 5, 19, 12, 8, 19, 8, 5), p);
                break;
            case INFO:
                c.drawCircle(12, 12, 9, p);
                c.drawLine(12, 11, 12, 16.5f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(12, 7.8f, 1.2f, p);
                break;
            case SHARE:
                // 1.4.20: three dots joined, the usual Android share sign
                c.drawLine(7, 12, 17, 6, p);
                c.drawLine(7, 12, 17, 18, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(6, 12, 2.6f, p);
                c.drawCircle(18, 5.5f, 2.6f, p);
                c.drawCircle(18, 18.5f, 2.6f, p);
                break;
            default:
                break;
        }
        c.restore();
    }

    @Override
    public void setAlpha(int a) {
        p.setAlpha(a);
    }

    @Override
    public void setColorFilter(ColorFilter f) {
        p.setColorFilter(f);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
