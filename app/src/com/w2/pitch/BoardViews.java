package com.w2.pitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

import java.util.List;

/** The B / S / O count board and the "where the ball went" chart. */
final class BoardViews {

    private BoardViews() {}

    static final class CountView extends View {
        private int b, s, o;
        float scale = 1f;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        CountView(Context c) {
            super(c);
        }

        private int sd(float v) {
            return Ui.dp(v * scale);
        }

        void set(int b, int s, int o) {
            this.b = b;
            this.s = s;
            this.o = o;
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(resolveSize(sd(196), wSpec), sd(26 * 3 + 6 * 2));
        }

        @Override
        protected void onDraw(Canvas c) {
            row(c, 0, "B", "볼", Ui.GREEN, b, 4);
            row(c, 1, "S", "스트라이크", Ui.YELLOW, s, 3);
            row(c, 2, "O", "아웃", Ui.RED, o, 3);
        }

        private void row(Canvas c, int i, String letter, String word, int color, int n, int max) {
            float top = i * sd(32);
            float mid = top + sd(13);
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(sd(17));
            p.setColor(color);
            c.drawText(letter, 0, mid - (p.descent() + p.ascent()) / 2, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setTextSize(sd(12));
            p.setColor(Ui.SUB);
            c.drawText(word, sd(24), mid - (p.descent() + p.ascent()) / 2, p);
            float x0 = sd(24 + 78);
            float r = sd(8);
            for (int k = 0; k < max; k++) {
                float cx = x0 + k * sd(22) + r;
                if (k < n) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(color);
                    c.drawCircle(cx, mid, r, p);
                } else {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(sd(2));
                    p.setColor(Ui.DOT_OFF);
                    c.drawCircle(cx, mid, r - sd(1), p);
                }
            }
        }
    }

    static final class ChartView extends View {
        private List<Game.Pitch> pitches;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);

        ChartView(Context c) {
            super(c);
            dash.setStyle(Paint.Style.STROKE);
            dash.setStrokeWidth(Ui.dp(1));
            dash.setColor(0x59FFFFFF);
            dash.setPathEffect(new DashPathEffect(new float[]{Ui.dp(4), Ui.dp(4)}, 0));
        }

        void set(List<Game.Pitch> ps) {
            pitches = ps;
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(MeasureSpec.getSize(wSpec), Ui.dp(170));
        }

        @Override
        protected void onDraw(Canvas c) {
            float size = Math.min(getHeight() * 0.6f, getWidth() * 0.45f);
            float zw = size, zh = size * 1.15f;
            if (zh > getHeight() * 0.7f) {
                zh = getHeight() * 0.7f;
                zw = zh / 1.15f;
            }
            float left = (getWidth() - zw) / 2f, top = (getHeight() - zh) / 2f;
            for (int i = 1; i <= 2; i++) {
                c.drawLine(left + zw * i / 3f, top, left + zw * i / 3f, top + zh, dash);
                c.drawLine(left, top + zh * i / 3f, left + zw, top + zh * i / 3f, dash);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(0xD9FFFFFF);
            c.drawRect(left, top, left + zw, top + zh, p);
            if (pitches == null) return;
            float r = Ui.dp(6);
            for (Game.Pitch pt : pitches) {
                if (!pt.hasPos()) continue;
                float nx = Math.max(-0.3f, Math.min(1.3f, pt.nx));
                float ny = Math.max(-0.3f, Math.min(1.3f, pt.ny));
                float x = left + nx * zw, y = top + ny * zh;
                if (pt.strike) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Ui.YELLOW);
                    c.drawCircle(x, y, r, p);
                } else {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Ui.PANEL);
                    c.drawCircle(x, y, r, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Ui.dp(2));
                    p.setColor(Ui.GREEN);
                    c.drawCircle(x, y, r - Ui.dp(1), p);
                }
            }
        }
    }
}
