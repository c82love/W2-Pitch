package com.w2.pitch;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours and small helpers shared by every screen (same palette as the mockup). */
final class Ui {
    static final int BG = 0xFF0E1116;
    static final int CAM_BG = 0xFF0A0D11;
    static final int PANEL = 0xFF151A22;
    static final int LINE = 0xFF232B37;
    static final int BORDER = 0xFF2F3A48;
    static final int BTN = 0xFF1A212B;
    static final int CARD_ON = 0xFF1F2733;
    static final int TEXT = 0xFFE8EDF3;
    static final int SUB = 0xFF9AA6B5;
    static final int SUB2 = 0xFFC3CCD7;
    static final int YELLOW = 0xFFFFC93C;
    static final int GREEN = 0xFF3DDC84;
    static final int RED = 0xFFFF6B5E;
    static final int DARK_TEXT = 0xFF1A1300;
    static final int DOT_OFF = 0xFF3A4656;

    static float density = 1f;

    /** One button height on every screen (finger-friendly). The big start button is the only taller one. */
    static final float H = 48f;
    static final float H_MAIN = 56f;

    private Ui() {}

    static int dp(float v) {
        return Math.round(v * density);
    }

    static GradientDrawable round(int fill, int stroke, float radiusDp, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    static Drawable ripple(Drawable content) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, null);
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    static Typeface heavy() {
        return Typeface.create("sans-serif-black", Typeface.BOLD);
    }

    private static Button base(Context c, String s, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(H));
        b.setMinimumHeight(dp(H));
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    static Button primary(Context c, String s, View.OnClickListener l) {
        Button b = base(c, s, l);
        b.setBackground(ripple(round(YELLOW, 0, 12, 0)));
        b.setTextColor(DARK_TEXT);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        return b;
    }

    static Button secondary(Context c, String s, View.OnClickListener l) {
        Button b = base(c, s, l);
        b.setBackground(ripple(round(BTN, BORDER, 12, 1)));
        b.setTextColor(TEXT);
        b.setTextSize(14);
        return b;
    }

    static Button outline(Context c, String s, int color, View.OnClickListener l) {
        Button b = base(c, s, l);
        b.setBackground(ripple(round(BG, color, 12, 2)));
        b.setTextColor(color);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        return b;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lpTop(int w, int h, float topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(topDp);
        return p;
    }

    static LinearLayout.LayoutParams weight(float w, float leftDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w);
        p.leftMargin = dp(leftDp);
        return p;
    }

    /** A horizontal row of equally wide views with a gap between them. */
    static LinearLayout row(Context c, float gapDp, View... views) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < views.length; i++) {
            r.addView(views[i], weight(1, i == 0 ? 0 : gapDp));
        }
        return r;
    }

    /**
     * Run over a screen once it is built: every button gets the same height, keeps its label on one
     * line, and (where its width is set by the layout) shrinks the letters to fit instead of wrapping.
     */
    static void tidy(View v) {
        if (v instanceof Button) {
            Button b = (Button) v;
            b.setSingleLine(true);
            b.setMaxLines(1);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (b.getMinHeight() < dp(H)) {
                b.setMinHeight(dp(H));
                b.setMinimumHeight(dp(H));
            }
            android.view.ViewGroup.LayoutParams lp = b.getLayoutParams();
            if (lp != null && lp.height > 0 && lp.height < dp(H)) {
                lp.height = dp(H);
                b.setLayoutParams(lp);
            }
            if (lp != null && lp.width != android.view.ViewGroup.LayoutParams.WRAP_CONTENT && android.os.Build.VERSION.SDK_INT >= 26) {
                try {
                    int max = Math.max(dp(10), Math.round(b.getTextSize()));
                    TextView.class.getMethod("setAutoSizeTextTypeUniformWithConfiguration", int.class, int.class, int.class, int.class)
                            .invoke(b, Math.min(max, Math.round(10 * density * 1.0f)), max, 1, android.util.TypedValue.COMPLEX_UNIT_PX);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            // a row of buttons is never lower than a button
            android.view.ViewGroup.LayoutParams glp = g.getLayoutParams();
            boolean hasButton = false;
            for (int i = 0; i < g.getChildCount(); i++) if (g.getChildAt(i) instanceof Button) hasButton = true;
            if (hasButton && glp != null && glp.height > 0 && glp.height < dp(H)) {
                glp.height = dp(H);
                g.setLayoutParams(glp);
            }
            for (int i = 0; i < g.getChildCount(); i++) tidy(g.getChildAt(i));
        }
    }

    static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
}
