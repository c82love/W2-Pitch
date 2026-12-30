package com.w2.pitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 1.2.2: the batting set-up seen from above: TV (the pitcher), home plate, the batter and the side
 * phone, for the settings now chosen (우타/좌타 and 공 오는 쪽). The phone is at the bottom looking
 * up, so left and right here are left and right on the phone's picture.
 */
final class Placement extends View {
    private final boolean tvLeft, chest, rhb;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);

    Placement(Context c, boolean tvLeft, boolean rhb, boolean chest) {
        super(c);
        this.tvLeft = tvLeft;
        this.rhb = rhb;
        this.chest = chest;
        t.setTextSize(Ui.dp(12));
        t.setTextAlign(Paint.Align.CENTER);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) w = Ui.dp(300);
        setMeasuredDimension(w, Math.round(w * 0.8f));
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight(), u = W / 100f;
        int tv = tvLeft ? -1 : 1; // the TV side on this drawing
        p.setStyle(Paint.Style.FILL);
        p.setPathEffect(null);
        p.setColor(Ui.PANEL);
        c.drawRoundRect(new RectF(0, 0, W, H), Ui.dp(12), Ui.dp(12), p);

        float px = W / 2f, py = H * 0.42f;           // home plate
        float fx = W / 2f, fy = H * 0.9f;            // the phone
        float tx = px + tv * W * 0.4f;               // the TV

        // the pitch: TV to the plate
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dp(2));
        p.setColor(0x99FFFFFF);
        p.setPathEffect(new DashPathEffect(new float[]{Ui.dp(6), Ui.dp(5)}, 0));
        c.drawLine(tx - tv * 5 * u, py, px + tv * 5 * u, py, p);
        p.setPathEffect(null);

        // TV
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF2B6CB0);
        c.drawRoundRect(new RectF(tx - 2.5f * u, py - 11 * u, tx + 2.5f * u, py + 11 * u), u, u, p);
        t.setColor(Ui.TEXT);
        t.setFakeBoldText(true);
        c.drawText("TV", tx - tv * 7.5f * u, py - 14 * u, t);
        t.setFakeBoldText(false);
        t.setColor(Ui.SUB);
        c.drawText("(투수)", tx - tv * 7.5f * u, py - 14 * u + Ui.dp(14), t);

        // home plate: point toward the catcher side
        Path pl = new Path();
        float s = 4 * u;
        pl.moveTo(px + tv * s, py - s);
        pl.lineTo(px + tv * s, py + s);
        pl.lineTo(px - tv * 0.2f * s, py + s);
        pl.lineTo(px - tv * 1.3f * s, py);
        pl.lineTo(px - tv * 0.2f * s, py - s);
        pl.close();
        p.setColor(0xFFF2F5F8);
        c.drawPath(pl, p);
        t.setColor(Ui.SUB);
        c.drawText("포수 쪽", px - tv * 30 * u, py + Ui.dp(4), t);

        // the batter: above the plate when the phone sees his chest, below (between) when it sees his back
        float by = chest ? py - 15 * u : py + 15 * u;
        float bx = px;
        // shoulders along the pitch line
        p.setColor(0xFFB9C2CE);
        c.drawOval(new RectF(bx - 9 * u, by - 3.2f * u, bx + 9 * u, by + 3.2f * u), p);
        // bat, up and back over the catcher-side shoulder
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dp(4));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0xFFE8D27A);
        float sy = chest ? -1 : 1; // away from the plate
        c.drawLine(bx - tv * 6 * u, by, bx - tv * 13 * u, by + sy * 5 * u, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStyle(Paint.Style.FILL);
        // head with the nose toward the TV
        p.setColor(0xFF7E8A9A);
        c.drawCircle(bx, by, 3.6f * u, p);
        p.setColor(0xFFB9C2CE);
        Path nose = new Path();
        nose.moveTo(bx + tv * 3.2f * u, by - 1.4f * u);
        nose.lineTo(bx + tv * 5.6f * u, by);
        nose.lineTo(bx + tv * 3.2f * u, by + 1.4f * u);
        nose.close();
        c.drawPath(nose, p);
        // eyes to the TV
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dp(1.5f));
        p.setColor(0xCCFFC93C);
        p.setPathEffect(new DashPathEffect(new float[]{Ui.dp(3), Ui.dp(3)}, 0));
        c.drawLine(bx + tv * 6.5f * u, by, tx - tv * 4 * u, py - 6 * u, p);
        p.setPathEffect(null);
        p.setStyle(Paint.Style.FILL);
        t.setColor(Ui.TEXT);
        t.setFakeBoldText(true);
        c.drawText("타자 (" + (rhb ? "우타" : "좌타") + ")", bx, chest ? by - 6 * u : by + 9 * u, t);
        t.setFakeBoldText(false);

        // the phone, lying on its side, looking at the batter
        p.setColor(0x223DDC84);
        Path cone = new Path();
        cone.moveTo(fx, fy - 2 * u);
        cone.lineTo(fx - 34 * u, py - 22 * u);
        cone.lineTo(fx + 34 * u, py - 22 * u);
        cone.close();
        c.drawPath(cone, p);
        p.setColor(0xFF3DDC84);
        c.drawRoundRect(new RectF(fx - 7 * u, fy - 2 * u, fx + 7 * u, fy + 2 * u), u, u, p);
        t.setColor(Ui.TEXT);
        t.setFakeBoldText(true);
        c.drawText("폰", fx + 13 * u, fy + Ui.dp(4), t);
        t.setFakeBoldText(false);

        // distance
        float dx = fx - 24 * u;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dp(1.2f));
        p.setColor(0xAAFFFFFF);
        c.drawLine(dx, py + 6 * u, dx, fy - 3 * u, p);
        c.drawLine(dx - 1.5f * u, py + 6 * u, dx + 1.5f * u, py + 6 * u, p);
        c.drawLine(dx - 1.5f * u, fy - 3 * u, dx + 1.5f * u, fy - 3 * u, p);
        p.setStyle(Paint.Style.FILL);
        t.setColor(Ui.TEXT);
        t.setTextAlign(Paint.Align.RIGHT);
        c.drawText("2.5~3m", dx - 2 * u, (py + fy) / 2f + 6 * u, t);
        t.setTextAlign(Paint.Align.CENTER);
    }
}
