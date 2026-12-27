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
    /**
     * 0.8.4: a one-line label never wraps or gets cut on a narrow screen (a TV or mirrored picture):
     * its text gets smaller until it fits, and back to its own size when there is room again.
     */
    static void fitLine(final TextView t) {
        if (t.getTag() instanceof Float) return;
        t.setTag(t.getTextSize());
        t.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int tp, int r, int b, int ol, int ot, int or, int ob) {
                refit(t);
            }
        });
        t.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(android.text.Editable e) {
                t.post(new Runnable() {
                    public void run() {
                        refit(t);
                    }
                });
            }
        });
    }

    private static void refit(TextView t) {
        if (!(t.getTag() instanceof Float)) return;
        float base = (Float) t.getTag();
        int avail = t.getWidth() - t.getCompoundPaddingLeft() - t.getCompoundPaddingRight();
        android.view.ViewGroup.LayoutParams lp = t.getLayoutParams();
        if (avail <= 0 || lp == null || lp.width == android.view.ViewGroup.LayoutParams.WRAP_CONTENT) return;
        CharSequence txt = t.getText();
        if (txt == null || txt.length() == 0) return;
        android.graphics.Paint p = new android.graphics.Paint(t.getPaint());
        p.setTextSize(base);
        float w = p.measureText(txt, 0, txt.length());
        float want = w <= avail ? base : Math.max(dp(9), base * avail / w * 0.97f);
        if (Math.abs(want - t.getTextSize()) > 0.5f) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, want);
    }

    /**
     * 0.8.4: a row of pill buttons that size to their words (the top bar): when they don't fit across,
     * all their words get smaller together, so nothing wraps or drops off the edge.
     */
    static void fitRow(final LinearLayout row) {
        row.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int tp, int r, int b, int ol, int ot, int or, int ob) {
                final int avail = row.getWidth() - row.getPaddingLeft() - row.getPaddingRight();
                if (avail <= 0) return;
                float need = 0;
                java.util.List<Button> pills = new java.util.ArrayList<Button>();
                for (int i = 0; i < row.getChildCount(); i++) {
                    View c = row.getChildAt(i);
                    if (c.getVisibility() == View.GONE) continue;
                    android.view.ViewGroup.LayoutParams clp = c.getLayoutParams();
                    if (c instanceof Button && clp != null && clp.width == android.view.ViewGroup.LayoutParams.WRAP_CONTENT) {
                        Button bt = (Button) c;
                        if (!(bt.getTag() instanceof Float)) bt.setTag(bt.getTextSize());
                        pills.add(bt);
                        android.graphics.Paint p = new android.graphics.Paint(bt.getPaint());
                        p.setTextSize((Float) bt.getTag());
                        CharSequence s = bt.getText();
                        float tw = p.measureText(s, 0, s.length()) + bt.getPaddingLeft() + bt.getPaddingRight();
                        need += Math.max(tw, bt.getMinimumWidth());
                        if (clp instanceof android.view.ViewGroup.MarginLayoutParams) {
                            android.view.ViewGroup.MarginLayoutParams m = (android.view.ViewGroup.MarginLayoutParams) clp;
                            need += m.leftMargin + m.rightMargin;
                        }
                    }
                }
                // leave room for the status line beside them
                float room = avail * 0.78f;
                final float k = need > room ? Math.max(0.6f, room / need) : 1f;
                for (final Button bt : pills) {
                    final float want = (Float) bt.getTag() * k;
                    if (Math.abs(want - bt.getTextSize()) > 0.5f) {
                        row.post(new Runnable() {
                            public void run() {
                                bt.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, want);
                            }
                        });
                    }
                }
            }
        });
    }

    static void tidy(View v) {
        if (v instanceof TextView && !(v instanceof Button) && !(v instanceof android.widget.EditText)) {
            TextView t = (TextView) v;
            if (t.getMaxLines() == 1) fitLine(t);
            return;
        }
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
            if (lp != null && lp.width != android.view.ViewGroup.LayoutParams.WRAP_CONTENT && android.os.Build.VERSION.SDK_INT < 26) fitLine(b);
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
