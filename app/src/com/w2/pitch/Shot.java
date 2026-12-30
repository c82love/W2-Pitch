package com.w2.pitch;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 1.3.0 screen check, only in a test (debug) build: the layout-check workflow opens each screen on an
 * emulator the size of a Galaxy S25+ (384 x 832 dp), lying down and standing up, takes a picture and
 * lists what does not fit: text cut at the top or bottom, buttons squashed, things outside the screen,
 * lists that need scrolling. The real app (release build) never runs any of this.
 */
final class Shot {
    static final String TAG = "W2AUDIT";

    interface Runner {
        void run(String name) throws Exception;
    }

    private Shot() {
    }

    static boolean on(Context c) {
        return (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    /** before the activity reads its settings: the orientation to test (1 lying down, 2 standing up) */
    static void prep(Activity a, SharedPreferences prefs) {
        if (!on(a)) return;
        Intent i = a.getIntent();
        if (i == null || !i.hasExtra("w2orient")) return;
        prefs.edit().putInt("orient", i.getIntExtra("w2orient", 0)).commit();
    }

    static String name(Activity a) {
        if (!on(a) || a.getIntent() == null) return null;
        return a.getIntent().getStringExtra("w2shot");
    }

    /** opens the screen, then checks it once things have settled */
    static void run(final Activity a, final Runner r) {
        final String n = name(a);
        if (n == null) return;
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(() -> {
            try {
                r.run(n);
            } catch (Throwable e) {
                Log.e(TAG, n + " | CRASH | " + e);
            }
            h.postDelayed(() -> {
                try {
                    audit(a, n);
                } catch (Throwable e) {
                    Log.e(TAG, n + " | AUDIT-FAIL | " + e);
                }
            }, 2200);
        }, 1600);
    }

    static Intent forward(Activity a, Class<?> to, String shot) {
        Intent i = new Intent(a, to);
        i.putExtra("w2shot", shot);
        if (a.getIntent() != null && a.getIntent().hasExtra("w2orient")) i.putExtra("w2orient", a.getIntent().getIntExtra("w2orient", 0));
        return i;
    }

    static void audit(Activity a, String n) {
        View root = a.getWindow().getDecorView();
        int[] o = new int[2];
        root.getLocationOnScreen(o);
        Rect screen = new Rect(o[0], o[1], o[0] + root.getWidth(), o[1] + root.getHeight());
        float d = a.getResources().getDisplayMetrics().density;
        Log.i(TAG, n + " | SIZE | " + Math.round(root.getWidth() / d) + "x" + Math.round(root.getHeight() / d) + "dp");
        int[] count = {0};
        walk(root, n, screen, d, false, count);
        Log.i(TAG, n + " | DONE | " + count[0] + " problems");
    }

    private static String label(View v) {
        CharSequence s = v instanceof TextView ? ((TextView) v).getText() : v.getContentDescription();
        if (s == null || s.length() == 0) s = v.getContentDescription();
        if (s == null || s.length() == 0) return v.getClass().getSimpleName();
        String t = s.toString().replace('\n', ' ');
        return t.length() > 30 ? t.substring(0, 30) + "…" : t;
    }

    private static void walk(View v, String n, Rect screen, float d, boolean inScroll, int[] count) {
        if (!v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        int[] o = new int[2];
        v.getLocationOnScreen(o);
        Rect r = new Rect(o[0], o[1], o[0] + v.getWidth(), o[1] + v.getHeight());
        String where = " @" + Math.round((r.left - screen.left) / d) + "," + Math.round((r.top - screen.top) / d) + " "
                + Math.round(r.width() / d) + "x" + Math.round(r.height() / d) + "dp";
        if (!inScroll && (r.right > screen.right + 2 || r.bottom > screen.bottom + 2 || r.left < screen.left - 2 || r.top < screen.top - 2)) {
            // only the outermost view that sticks out
            boolean parentOut = false;
            if (v.getParent() instanceof View) {
                View p = (View) v.getParent();
                int[] po = new int[2];
                p.getLocationOnScreen(po);
                parentOut = po[0] + p.getWidth() > screen.right + 2 || po[1] + p.getHeight() > screen.bottom + 2 || po[0] < screen.left - 2 || po[1] < screen.top - 2;
            }
            if (!parentOut) {
                Log.w(TAG, n + " | OUTSIDE | " + label(v) + where);
                count[0]++;
            }
        }
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            Layout l = t.getLayout();
            if (l != null && t.getText().length() > 0) {
                int need = l.getHeight() + t.getCompoundPaddingTop() + t.getCompoundPaddingBottom();
                if (v.getHeight() + 2 < need) {
                    Log.w(TAG, n + " | TEXT-CUT-HEIGHT | " + label(v) + where + " needs " + Math.round(need / d) + "dp");
                    count[0]++;
                }
                for (int i = 0; i < l.getLineCount(); i++) {
                    if (l.getEllipsisCount(i) > 0) {
                        Log.w(TAG, n + " | TEXT-ELLIPSIS | " + label(v) + where);
                        count[0]++;
                        break;
                    }
                }
                float avail = v.getWidth() - t.getCompoundPaddingLeft() - t.getCompoundPaddingRight();
                if (l.getLineCount() == 1 && l.getEllipsisCount(0) == 0 && l.getLineWidth(0) > avail + 2) {
                    Log.w(TAG, n + " | TEXT-CUT-WIDTH | " + label(v) + where);
                    count[0]++;
                }
            }
            if (v.isClickable() && r.height() < 36 * d) {
                Log.w(TAG, n + " | BUTTON-SMALL | " + label(v) + where);
                count[0]++;
            }
        }
        // cut off by its parent (squashed rows)
        if (v.getParent() instanceof ViewGroup && !(v.getParent() instanceof ScrollView) && !(v.getParent() instanceof HorizontalScrollView)) {
            ViewGroup p = (ViewGroup) v.getParent();
            if (v.getBottom() > p.getHeight() + 2 || v.getRight() > p.getWidth() + 2 || v.getTop() < -2 || v.getLeft() < -2) {
                if (v instanceof TextView || v.isClickable()) {
                    Log.w(TAG, n + " | CUT-BY-PARENT | " + label(v) + where);
                    count[0]++;
                }
            }
        }
        if (v instanceof ScrollView) {
            ScrollView s = (ScrollView) v;
            if (s.getChildCount() > 0) {
                int over = s.getChildAt(0).getHeight() - (s.getHeight() - s.getPaddingTop() - s.getPaddingBottom());
                if (over > 2) {
                    Log.w(TAG, n + " | NEEDS-SCROLL | " + Math.round(over / d) + "dp more" + where);
                    count[0]++;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            boolean sc = inScroll || v instanceof ScrollView || v instanceof HorizontalScrollView;
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), n, screen, d, sc, count);
        }
    }

    /** a made-up swing for checking the swing screens (no recording is used) */
    static SwingMath.Swing fakeSwing(boolean rhb) {
        int n = 60;
        float fps = 30;
        SwingMath.Swing s = new SwingMath.Swing();
        s.t = new float[n];
        s.p = new float[n][];
        s.tip = new float[n][];
        float[][] g = {{.98f, .42f}, {1.12f, .64f}, {.84f, .64f}, {.90f, .78f}, {.74f, .80f}, {.80f, .62f}, {.80f, .62f},
                {1.08f, 1.05f}, {.90f, 1.05f}, {1.18f, 1.42f}, {.84f, 1.42f}, {1.24f, 1.85f}, {.80f, 1.85f}};
        for (int f = 0; f < n; f++) {
            s.t[f] = f / fps;
            float[] p = new float[SwingMath.JOINTS * 2];
            // hands go round from behind the head to the front between frame 30 and 40
            float k = Math.max(0, Math.min(1, (f - 30) / 10f));
            k = k * k * (3 - 2 * k);
            double ang = Math.PI * (0.85 - 1.3 * k);
            float hx = .95f + .30f * (float) Math.cos(ang), hy = .80f - .18f * (float) Math.sin(ang);
            for (int j = 0; j < SwingMath.JOINTS; j++) {
                p[j * 2] = g[j][0] / 2.2f;
                p[j * 2 + 1] = g[j][1] / 2.2f;
            }
            float hip = k * .04f;
            p[SwingMath.LHIP * 2] -= hip;
            p[SwingMath.RHIP * 2] += hip;
            p[SwingMath.LWR * 2] = hx / 2.2f;
            p[SwingMath.LWR * 2 + 1] = hy / 2.2f;
            p[SwingMath.RWR * 2] = (hx + .02f) / 2.2f;
            p[SwingMath.RWR * 2 + 1] = (hy + .02f) / 2.2f;
            p[SwingMath.LEL * 2] = (hx + .9f) / 2 / 2.2f;
            p[SwingMath.REL * 2] = (hx + .86f) / 2 / 2.2f;
            s.p[f] = p;
            double ba = ang + 0.9;
            s.tip[f] = new float[]{(hx + .35f * (float) Math.cos(ba)) / 2.2f, (hy - .35f * (float) Math.sin(ba)) / 2.2f};
        }
        SwingMath.fillGaps(s);
        SwingMath.find(s);
        s.rhb = rhb;
        s.fps = fps;
        s.when = System.currentTimeMillis();
        return s;
    }
}
