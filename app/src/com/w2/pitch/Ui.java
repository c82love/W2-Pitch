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
    /** 1.2.0: a chosen setting is sky blue; yellow is kept for buttons that move on (start, next). */
    static final int SEL = 0xFF5EC8FF;
    static final int SEL_BG = 0xFF123247;
    static final int SEL_TEXT = 0xFFD8F3FF;

    static float density = 1f;

    /** One button height on every screen (finger-friendly). The big start button is the only taller one. */
    static final float H = 48f;
    static final float H_MAIN = 56f;

    private Ui() {}

    static int dp(float v) {
        return Math.round(v * density);
    }

    private static android.os.PowerManager.WakeLock screenLock;

    /**
     * 1.4.11: keep the phone's screen on while any W2-Ballpark screen is open (onResume: true, onPause: false).
     * The window flag alone was not always enough on the user's phones, so a screen wake lock holds it too.
     */
    static void holdScreen(android.app.Activity a, boolean on) {
        if (on) a.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try {
            if (on) {
                if (screenLock == null) {
                    android.os.PowerManager pm = (android.os.PowerManager) a.getApplicationContext().getSystemService(android.content.Context.POWER_SERVICE);
                    @SuppressWarnings("deprecation")
                    int kind = android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK | android.os.PowerManager.ON_AFTER_RELEASE;
                    screenLock = pm.newWakeLock(kind, "w2ballpark:screen");
                    screenLock.setReferenceCounted(false);
                }
                screenLock.acquire(6 * 3600 * 1000L);
            } else if (screenLock != null && screenLock.isHeld()) {
                screenLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    /** 1.4.11: a window's contents in a scroll box, in case a list of phones grows long. */
    static View scrollWrap(View body) {
        android.widget.ScrollView sv = new android.widget.ScrollView(body.getContext());
        sv.addView(body, new android.widget.FrameLayout.LayoutParams(-1, -2));
        return sv;
    }

    /** 1.4.11: every screen is laid out and checked on a 384 x 832 dp phone (S25+ size). */
    static final float FIT_W = 384f, FIT_H = 832f;

    /**
     * 1.4.11: on a smaller phone (for example Galaxy A7 2016, 360 x 640 dp) the whole screen is made smaller
     * as one picture, so nothing is cut off and no screen has to scroll. Bigger phones stay as they are.
     * Call in onCreate before the screen is built, in onConfigurationChanged after super, and after making a WebView.
     */
    static void fitScreen(android.app.Activity a) {
        android.util.DisplayMetrics sys = android.content.res.Resources.getSystem().getDisplayMetrics();
        float d = sys.density;
        try {
            android.graphics.Point p = new android.graphics.Point();
            a.getWindowManager().getDefaultDisplay().getRealSize(p);
            float w = Math.min(p.x, p.y), h = Math.max(p.x, p.y);
            if (w > 0 && h > 0) d = Math.min(d, Math.min(w / FIT_W, h / FIT_H));
        } catch (Exception ignored) {
        }
        float ratio = d / sys.density;
        fitMetrics(a.getResources(), d, sys.scaledDensity * ratio);
        fitMetrics(a.getApplicationContext().getResources(), d, sys.scaledDensity * ratio);
        density = d;
    }

    private static void fitMetrics(android.content.res.Resources r, float d, float sd) {
        android.util.DisplayMetrics m = r.getDisplayMetrics();
        if (m.density == d && m.scaledDensity == sd) return;
        m.density = d;
        m.scaledDensity = sd;
        m.densityDpi = Math.round(d * 160);
        android.content.res.Configuration c = r.getConfiguration();
        c.densityDpi = m.densityDpi;
        c.screenWidthDp = Math.round(m.widthPixels / d);
        c.screenHeightDp = Math.round(m.heightPixels / d);
        c.smallestScreenWidthDp = Math.min(c.screenWidthDp, c.screenHeightDp);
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
    /** 1.4.8: the setting "점검 문구 보기" (shared by pitching, batting and swing practice); off by default */
    static final String DIAG_PREF = "diag_text";

    static boolean diagOn(Context c) {
        return c.getSharedPreferences("w2pitch", Context.MODE_PRIVATE).getBoolean(DIAG_PREF, false);
    }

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
            if (b.getMaxLines() < 2) { // 1.3.0: a settings button made two-line by fit() stays two-line
                b.setSingleLine(true);
                b.setMaxLines(1);
            }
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

    // ---------------------------------------------------------------- 1.2.0 layout pieces (same as the mockup "1.2")

    /** A choice button: sky blue when chosen. */
    static Button choice(Context c, String s, boolean on, View.OnClickListener l) {
        Button b = base(c, s, l);
        b.setTextSize(13);
        b.setPadding(dp(4), 0, dp(4), 0);
        setChoice(b, on);
        return b;
    }

    static void setChoice(Button b, boolean on) {
        b.setBackground(ripple(round(on ? SEL_BG : BTN, on ? SEL : BORDER, 10, on ? 2 : 1)));
        b.setTextColor(on ? SEL_TEXT : TEXT);
        b.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    /** A plain small button for a settings cell. */
    static Button cellButton(Context c, String s, View.OnClickListener l) {
        Button b = base(c, s, l);
        b.setBackground(ripple(round(BTN, BORDER, 10, 1)));
        b.setTextColor(TEXT);
        b.setTextSize(13);
        b.setPadding(dp(4), 0, dp(4), 0);
        return b;
    }

    /** One setting: a small label and a row of equally wide buttons under it, edge to edge. */
    static LinearLayout cell(Context c, String label, View... buttons) {
        LinearLayout v = vbox(c);
        v.setGravity(Gravity.TOP); // 1.4.1: the label stays at the top when the cell next to it is taller (판정 외치기)
        v.setTag(CELL);
        TextView t = text(c, label, 12, SUB, false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.addView(t);
        // 1.4.0: buttons that don't fit side by side go to a second row instead of being squashed
        WrapRow r = new WrapRow(c);
        for (int i = 0; i < buttons.length; i++) {
            if (buttons[i] instanceof TextView) fit((TextView) buttons[i]);
            r.addView(buttons[i]);
        }
        v.addView(r, lpTop(-1, -2, 4));
        return v;
    }

    /** 1.4.1: how many buttons a settings cell holds (3 or more = the cell gets a wider place and one row) */
    static int cellButtons(View cell) {
        if (!(cell instanceof LinearLayout) || !CELL.equals(cell.getTag())) return 0;
        LinearLayout cl = (LinearLayout) cell;
        for (int i = 0; i < cl.getChildCount(); i++) {
            View ch = cl.getChildAt(i);
            if (ch instanceof WrapRow) {
                int n = 0;
                WrapRow r = (WrapRow) ch;
                for (int k = 0; k < r.getChildCount(); k++) if (r.getChildAt(k).getVisibility() != View.GONE) n++;
                return n;
            }
        }
        return 0;
    }

    /**
     * 1.4.0: a row of equally wide buttons that wraps. As many go side by side as fit with their words
     * readable (each at least its words' width at a slightly smaller size); the rest go on the next row,
     * which is shared out evenly too. Its own height (set by the cell) is the height of one row.
     */
    static final class WrapRow extends android.view.ViewGroup {
        private int cols = 1, rows = 1;
        /** 1.4.1: the height of one row of buttons (the row's own height is rows of it, so a second row is never cut off) */
        int rowHeight = dp(H);
        /** 1.4.1: 3 or more buttons stay on one row (the cell is given a wider place for them) */
        boolean oneRow;

        WrapRow(Context c) {
            super(c);
        }

        private int rowH() {
            return rowHeight;
        }

        private static int natural(View v) {
            if (!(v instanceof TextView)) return dp(56);
            TextView t = (TextView) v;
            String s = t.getText().toString();
            android.graphics.Paint p = new android.graphics.Paint(t.getPaint());
            p.setTextSize(t.getTextSize() * 0.86f);
            float wmax = 0;
            String[] parts = s.split("\n");
            for (String part : parts) {
                // a long label may break at its space onto two lines
                float whole = p.measureText(part);
                int sp = part.indexOf(' ', part.length() / 3);
                if (sp > 0 && parts.length == 1) {
                    whole = Math.min(whole, Math.max(p.measureText(part.substring(0, sp)), p.measureText(part.substring(sp + 1))));
                }
                wmax = Math.max(wmax, whole);
            }
            return Math.max(dp(52), Math.round(wmax) + t.getPaddingLeft() + t.getPaddingRight() + dp(10));
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            int n = 0;
            for (int i = 0; i < getChildCount(); i++) if (getChildAt(i).getVisibility() != GONE) n++;
            int w = MeasureSpec.getSize(ws);
            int gap = dp(5);
            int need = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() != GONE) need = Math.max(need, natural(ch));
            }
            cols = Math.max(1, n);
            if (w > 0 && !oneRow) {
                while (cols > 1 && (w - gap * (cols - 1)) / cols < need) cols--;
            }
            rows = n == 0 ? 1 : (n + cols - 1) / cols;
            // even rows: 5 buttons in rows of 3 + 2 rather than 4 + 1
            if (rows > 1) cols = (n + rows - 1) / rows;
            int rh = rowH();
            int vgap = dp(5);
            int idx = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                int row = idx / cols;
                int inRow = Math.min(cols, n - row * cols);
                int cw = Math.max(1, (w - gap * (inRow - 1)) / inRow);
                ch.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rh, MeasureSpec.EXACTLY));
                idx++;
            }
            setMeasuredDimension(w, rows * rh + (rows - 1) * vgap);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int n = 0;
            for (int i = 0; i < getChildCount(); i++) if (getChildAt(i).getVisibility() != GONE) n++;
            int w = r - l, gap = dp(5), vgap = dp(5), rh = rowH();
            int idx = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                int row = idx / cols, col = idx % cols;
                int inRow = Math.min(cols, n - row * cols);
                int cw = Math.max(1, (w - gap * (inRow - 1)) / inRow);
                int x = col * (cw + gap), y = row * (rh + vgap);
                ch.layout(x, y, x + cw, y + rh);
                idx++;
            }
        }
    }

    static final String CELL = "w2cell";

    /**
     * 1.3.0: a button whose words don't fit (3 buttons in a narrow cell, lying down: "투수 뒤",
     * "120프레임 (시험)") goes to two lines and then a smaller size (down to 10sp) instead of "투수…".
     */
    static void fit(TextView b) {
        float sp = b.getTextSize() / b.getResources().getDisplayMetrics().scaledDensity;
        int max = Math.max(11, Math.round(sp));
        b.setSingleLine(false);
        b.setMaxLines(2);
        b.setLineSpacing(0, 0.92f);
        b.setPadding(dp(3), 0, dp(3), 0);
        try {
            TextView.class.getMethod("setAutoSizeTextTypeUniformWithConfiguration", int.class, int.class, int.class, int.class)
                    .invoke(b, 10, max, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        } catch (Exception ignored) {
            // older phones: the words just wrap to two lines
        }
    }

    /**
     * 1.2.1: settings grid fills the screen. When the cells leave empty space below, each cell becomes
     * a card, its buttons grow a little (at most 16dp), and the rest is shared evenly between the rows,
     * so the long button at the bottom no longer sits under a blank area. When the cells do not fit,
     * nothing changes and the list scrolls as before.
     */
    static void fillGrid(final android.widget.ScrollView sv, final LinearLayout grid) {
        sv.setFillViewport(true);
        // 1.4.7: the boxes go on now, and the taller buttons are worked out just before the first picture is
        // drawn (that picture is skipped and drawn again). Before, the list was drawn once without boxes, then
        // again with them a moment later, so every press of a tab or a button made the screen jump.
        styleCells(grid, dp(H), true);
        final int[] last = {-1, -1};
        final android.view.ViewTreeObserver.OnPreDrawListener pre = new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                int avail = sv.getHeight() - sv.getPaddingTop() - sv.getPaddingBottom();
                int w = sv.getWidth() - sv.getPaddingLeft() - sv.getPaddingRight();
                if (avail <= 0 || w <= 0 || (avail == last[0] && w == last[1])) return true;
                last[0] = avail;
                last[1] = w;
                styleCells(grid, dp(H), true);
                grid.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int rows = Math.max(1, grid.getChildCount());
                int extra = avail - grid.getMeasuredHeight();
                int grow = 0;
                if (extra > rows * dp(22)) {
                    int left = extra - rows * dp(14);
                    grow = Math.max(0, Math.min(dp(16), left / rows));
                }
                if (grow == 0) return true;
                styleCells(grid, dp(H) + grow, true);
                grid.requestLayout();
                return false; // drawn after the new layout
            }
        };
        sv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.getViewTreeObserver().addOnPreDrawListener(pre);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.getViewTreeObserver().removeOnPreDrawListener(pre);
            }
        });
    }

    private static void styleCells(LinearLayout grid, int buttonH, boolean card) {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View row = grid.getChildAt(i);
            if (!(row instanceof LinearLayout)) continue;
            LinearLayout rl = (LinearLayout) row;
            for (int k = 0; k < rl.getChildCount(); k++) {
                View cv = rl.getChildAt(k);
                if (!CELL.equals(cv.getTag()) || !(cv instanceof LinearLayout)) continue;
                LinearLayout cl = (LinearLayout) cv;
                if (card) {
                    cl.setBackground(round(PANEL, LINE, 14, 1));
                    cl.setPadding(dp(8), dp(7), dp(8), dp(7));
                } else {
                    cl.setBackground(null);
                    cl.setPadding(0, 0, 0, 0);
                }
                if (cl.getChildCount() > 1) {
                    View br = cl.getChildAt(1);
                    if (br instanceof WrapRow) {
                        WrapRow wr = (WrapRow) br;
                        if (wr.rowHeight != buttonH) {
                            wr.rowHeight = buttonH;
                            wr.requestLayout();
                        }
                    } else {
                        android.view.ViewGroup.LayoutParams lp = br.getLayoutParams();
                        if (lp != null && lp.height != buttonH) {
                            lp.height = buttonH;
                            br.setLayoutParams(lp);
                        }
                    }
                }
            }
        }
    }

    /**
     * Cells in columns: every row has the same column edges, so a row with one, three or four buttons
     * lines up with the rows above and below. A cell marked wide takes the whole row.
     */
    static LinearLayout grid(Context c, int cols, java.util.List<View> cells, java.util.List<Boolean> wide, float gapDp) {
        LinearLayout g = vbox(c);
        // 1.4.1: when a wider item would leave half a row empty, the next one-place item moves up to fill it
        cells = new java.util.ArrayList<View>(cells);
        java.util.List<Boolean> wl = new java.util.ArrayList<Boolean>();
        for (int i = 0; i < cells.size(); i++) wl.add(wide != null && i < wide.size() && wide.get(i));
        {
            int u = 0;
            for (int i = 0; i < cells.size(); i++) {
                int sp = spanOf(cells.get(i), wl.get(i), cols);
                if (u > 0 && u + sp > cols) {
                    for (int j = i + 1; j < cells.size(); j++) {
                        if (spanOf(cells.get(j), wl.get(j), cols) == 1) {
                            cells.add(i, cells.remove(j));
                            wl.add(i, wl.remove(j));
                            sp = 1;
                            break;
                        }
                    }
                }
                if (u + sp > cols) u = 0;
                u += sp;
                if (u >= cols) u = 0;
            }
        }
        wide = wl;
        LinearLayout row = null;
        int used = 0;
        for (int i = 0; i < cells.size(); i++) {
            boolean w = wide != null && i < wide.size() && wide.get(i);
            // 1.4.1: a cell with 3 or more buttons keeps them on one row and gets a wider place for that:
            // the whole row standing up (2 columns), half the row lying down (4 columns)
            int nb = cellButtons(cells.get(i));
            int span = spanOf(cells.get(i), w, cols);
            if (nb >= 3 && nb <= 4) setOneRow(cells.get(i)); // a longer list still wraps
            if (row != null && used + span > cols) {
                fillRow(c, row, cols - used);
                row = null;
            }
            if (row == null) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBaselineAligned(false);
                LinearLayout.LayoutParams rlp = lpTop(-1, -2, g.getChildCount() == 0 ? 0 : gapDp);
                rlp.weight = 1; // 1.2.1: when the grid gets more room than it needs, rows share it
                g.addView(row, rlp);
                used = 0;
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, span);
            p.leftMargin = used == 0 ? 0 : dp(10);
            row.addView(cells.get(i), p);
            used += span;
        }
        if (row != null) fillRow(c, row, cols - used);
        return g;
    }

    private static int spanOf(View cell, boolean wide, int cols) {
        int nb = cellButtons(cell);
        return wide ? cols : nb >= 3 && nb <= 4 ? Math.min(cols, 2) : nb > 4 ? cols : 1;
    }

    private static void setOneRow(View cell) {
        LinearLayout cl = (LinearLayout) cell;
        for (int i = 0; i < cl.getChildCount(); i++) if (cl.getChildAt(i) instanceof WrapRow) ((WrapRow) cl.getChildAt(i)).oneRow = true;
    }

    // ---------------------------------------------------------------- 1.4.1: a settings list keeps its place when it is drawn again

    private static final java.util.HashMap<String, Integer> scrollAt = new java.util.HashMap<String, Integer>();

    /** The list opens where it was the last time it was shown under this key (a button press draws the screen again). */
    static void keepScroll(final android.widget.ScrollView sv, final String key) {
        final Integer y = scrollAt.get(key);
        if (y != null && y > 0) {
            sv.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                int tries;

                @Override
                public void onGlobalLayout() {
                    sv.scrollTo(0, y);
                    // the cards can grow once after the first layout: try again then, and stop once the place is reached
                    if (sv.getScrollY() == y || ++tries > 4) sv.getViewTreeObserver().removeGlobalOnLayoutListener(this);
                }
            });
        }
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int x, int sy, int ox, int oy) {
                scrollAt.put(key, sy);
            }
        });
    }

    /** start these lists from the top again (the screen is opened anew, not drawn again) */
    static void forgetScroll(String prefix) {
        java.util.Iterator<String> it = scrollAt.keySet().iterator();
        while (it.hasNext()) if (it.next().startsWith(prefix)) it.remove();
    }

    private static void fillRow(Context c, LinearLayout row, int empty) {
        for (int k = 0; k < empty; k++) {
            // 1.2.3: MATCH_PARENT like the cells. A fixed 1px filler made LinearLayout take the row's
            // height from the filler only (its "not all children fill the parent" rule), so a row with
            // an empty place (감지 확인 모드, the row of 3 lying down, 화면 180도) was squashed and cut off.
            // 1.3.0: a Space, not a View. A plain View with MATCH_PARENT takes the whole height it is offered
            // (the grid offers all of the screen), so the row with an empty place grew to the full screen and
            // the other rows were squashed until their buttons were cut (고급 탭: 화면 180도 row). A Space
            // measures 0 there and still counts as "fills the parent", so the row takes its cells' height.
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
            p.leftMargin = dp(10);
            row.addView(new android.widget.Space(c), p);
        }
    }

    /** Tabs in one rounded strip: the chosen one is sky blue. */
    static LinearLayout tabs(Context c, String[] names, int[] icons, int sel, boolean vertical, float hDp, final IntPick pick) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        t.setBackground(round(PANEL, LINE, 16, 1));
        t.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            boolean on = i == sel;
            Button b = base(c, names[i], new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pick.pick(k);
                }
            });
            b.setTextSize(hDp >= 64 ? 18 : 16);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setTextColor(on ? SEL_TEXT : SUB2);
            b.setBackground(on ? ripple(round(SEL_BG, SEL, 12, 2)) : ripple(round(0x00000000, 0, 12, 0)));
            if (icons != null) {
                Icon ic = new Icon(icons[i], on ? SEL_TEXT : SUB2, hDp >= 64 ? 24 : 20);
                b.setCompoundDrawables(ic, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
                centerIcon(b);
            }
            b.setMinHeight(dp(hDp));
            b.setMinimumHeight(dp(hDp));
            b.setContentDescription(names[i] + (on ? ", 선택됨" : ""));
            LinearLayout.LayoutParams p = vertical ? new LinearLayout.LayoutParams(-1, dp(hDp)) : new LinearLayout.LayoutParams(0, dp(hDp), 1);
            if (i > 0) {
                if (vertical) p.topMargin = dp(4);
                else p.leftMargin = dp(4);
            }
            t.addView(b, p);
        }
        return t;
    }

    /** A button with an icon before its words: keep icon and words together in the middle. */
    static void centerIcon(final Button b) {
        b.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int bt, int ol, int ot, int or, int ob) {
                android.graphics.drawable.Drawable d = b.getCompoundDrawables()[0];
                if (d == null || b.getWidth() == 0) return;
                CharSequence s = b.getText();
                float tw = b.getPaint().measureText(s, 0, s.length());
                int content = (int) (tw + d.getBounds().width() + b.getCompoundDrawablePadding());
                final int pad = Math.max(dp(4), (b.getWidth() - content) / 2);
                if (Math.abs(b.getPaddingLeft() - pad) > 1) {
                    b.post(new Runnable() {
                        public void run() {
                            b.setPadding(pad, b.getPaddingTop(), pad, b.getPaddingBottom());
                        }
                    });
                }
            }
        });
    }

    interface IntPick {
        void pick(int i);
    }

    /** A round 48dp button with an icon (home, help). */
    static Button roundIcon(Context c, int icon, String desc, View.OnClickListener l) {
        Button b = base(c, "", l);
        b.setBackground(ripple(round(0xCC0E1116, BORDER, 999, 1)));
        b.setCompoundDrawables(new Icon(icon, TEXT, 22), null, null, null);
        b.setPadding(dp(13), 0, 0, 0);
        b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));
        b.setContentDescription(desc);
        return b;
    }

    /** The long yellow go/next button: full width standing up, the right half lying down. */
    static LinearLayout longButton(Context c, String label, boolean land, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        if (land) r.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));
        Button b = primary(c, label, l);
        b.setTextSize(17);
        b.setMinHeight(dp(H_MAIN));
        b.setMinimumHeight(dp(H_MAIN));
        r.addView(b, new LinearLayout.LayoutParams(0, dp(H_MAIN), 1));
        return r;
    }

    /** The same colour, partly see-through (alpha 0..255). */
    static int glass(int color, int alpha) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }

    /** A home tile: icon, title and one small line. */
    static LinearLayout tile(Context c, int icon, String title, String sub, boolean accent, View.OnClickListener l) {
        LinearLayout t = vbox(c);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(6), dp(6), dp(6));
        // 1.2.3: see-through, so the home screen's ballpark shows behind the tiles
        t.setBackground(ripple(round(accent ? glass(CARD_ON, 0xA6) : glass(BTN, 0x8C), accent ? YELLOW : glass(BORDER, 0xD9), 16, accent ? 2 : 1)));
        android.widget.ImageView iv = new android.widget.ImageView(c);
        iv.setImageDrawable(new Icon(icon, accent ? YELLOW : TEXT, 26));
        t.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView tt = text(c, title, 15, TEXT, true);
        tt.setGravity(Gravity.CENTER);
        tt.setSingleLine(true);
        tt.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        t.addView(tt, lpTop(-2, -2, 6));
        TextView ts = text(c, sub, 11, SUB2, false);
        ts.setGravity(Gravity.CENTER);
        ts.setMaxLines(2);
        ts.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        t.addView(ts, lpTop(-2, -2, 2));
        t.setClickable(true);
        t.setContentDescription(title);
        t.setOnClickListener(l);
        return t;
    }

    static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    // ---------------------------------------------------------------- 1.3.5: help windows

    /**
     * The items of a help window, one under another: each item's title on its own line (bold,
     * sky blue), what it means on the line below, and a thin line between items. pairs = title,
     * text, title, text, ... A title that starts with "#" is a group heading (yellow) with its own
     * text (may be empty); an empty title is a plain paragraph.
     */
    static LinearLayout helpList(Context c, String... pairs) {
        LinearLayout box = vbox(c);
        boolean first = true;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String t = pairs[i], body = pairs[i + 1];
            boolean group = t.startsWith("#");
            if (!first && !group) {
                View line = new View(c);
                line.setBackgroundColor(LINE);
                box.addView(line, lpTop(-1, Math.max(1, dp(1)), 10));
            }
            if (t.length() > 0) {
                TextView tt = text(c, group ? t.substring(1).trim() : t, group ? 16 : 15, group ? YELLOW : SEL, true);
                box.addView(tt, lpTop(-1, -2, first ? 0 : group ? 22 : 10));
            }
            if (body.length() > 0) box.addView(text(c, body, 14, TEXT, false), lpTop(-1, -2, t.length() > 0 ? 4 : first ? 0 : 10));
            first = false;
        }
        return box;
    }

    /** A dark help window holding helpList (and anything put above it), scrolling when long. */
    static android.app.AlertDialog helpDialog(android.app.Activity a, String title, View top, String... pairs) {
        return helpBuilder(a, title, top, pairs).show();
    }

    static android.app.AlertDialog.Builder helpBuilder(android.app.Activity a, String title, View top, String... pairs) {
        LinearLayout box = vbox(a);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        if (top != null) box.addView(top, lpTop(-1, -2, 0));
        box.addView(helpList(a, pairs), lpTop(-1, -2, top == null ? 0 : 14));
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(box);
        return new android.app.AlertDialog.Builder(a, android.app.AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("닫기", null);
    }
}
