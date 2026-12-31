package com.w2.pitch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.4.18: on the camera phone, the "○○ wants to connect · 허용" window, on whatever screen is in front
 * (home, pitching, batting, swing practice, settings), and the list of connected phones with 연결 해제.
 */
final class PairUi {
    private PairUi() {
    }

    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static volatile Activity front;

    /** the app is on the screen, so the window can be shown now */
    static boolean inFront() {
        return front != null;
    }
    private static AlertDialog open;
    /** asks not answered yet: {id, name, kind} */
    private static final List<String[]> waiting = new ArrayList<String[]>();

    private static void install() {
        if (RemoteServer.pairAsk != null) return;
        RemoteServer.pairAsk = new RemoteServer.PairAsk() {
            public void ask(final String id, final String name, final String kind) {
                ui.post(new Runnable() {
                    public void run() {
                        for (String[] w : waiting) if (w[0].equals(id)) return;
                        waiting.add(new String[]{id, name, kind});
                        showNext();
                    }
                });
            }
        };
    }

    /** every screen calls this in onResume */
    static void resumed(Activity a) {
        install();
        front = a;
        showNext();
    }

    /** every screen calls this in onPause */
    static void paused(Activity a) {
        if (front == a) {
            front = null;
            if (open != null) {
                // asked again on the next screen
                AlertDialog d = open;
                open = null;
                d.setOnDismissListener(null);
                d.dismiss();
            }
        }
    }

    private static void showNext() {
        final Activity a = front;
        if (a == null || a.isFinishing() || open != null || waiting.isEmpty()) return;
        final String[] w = waiting.get(0);
        // 1.4.24: the title says what for (리모컨 / 보조 카메라) and which phone
        String what = w[2].isEmpty() ? "" : w[2];
        String as = what.isEmpty() ? "" : " " + what + (what.endsWith("컨") ? "으로" : "로");
        open = new AlertDialog.Builder(a, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle((what.isEmpty() ? "연결 요청" : what + " 연결 요청") + " · " + w[1])
                .setMessage("같은 와이파이의 " + w[1] + "이(가) 이 폰에" + as + " 연결하려고 해요. 허용하면 다음부터는 묻지 않고 바로 연결돼요. 모르는 폰이면 거절하세요.")
                .setPositiveButton("허용", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        answer(a, w, true);
                    }
                })
                .setNegativeButton("거절", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        answer(a, w, false);
                    }
                })
                .create();
        open.setCanceledOnTouchOutside(false);
        open.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                open = null;
                showNext();
            }
        });
        open.show();
    }

    private static void answer(Activity a, String[] w, boolean yes) {
        waiting.remove(w);
        RemoteServer.shared(a).answer(w[0], w[1], yes);
        android.widget.Toast.makeText(a, yes ? w[1] + " 연결을 허용했어요" : w[1] + " 연결을 거절했어요", android.widget.Toast.LENGTH_SHORT).show();
    }

    /** the camera phone: phones allowed to connect, each with 연결 해제 */
    static void showPaired(final Activity a) {
        final RemoteServer rs = RemoteServer.shared(a);
        final LinearLayout box = Ui.vbox(a);
        box.setPadding(Ui.dp(22), Ui.dp(8), Ui.dp(22), Ui.dp(8));
        final AlertDialog[] dlg = new AlertDialog[1];
        final Runnable[] fill = new Runnable[1];
        fill[0] = new Runnable() {
            public void run() {
                box.removeAllViews();
                List<String[]> list = rs.pairedList();
                box.addView(Ui.text(a, list.isEmpty()
                        ? "허용한 폰이 없어요. 다른 폰에서 이 폰을 고르면 여기에 '허용' 창이 떠요."
                        : "허용한 폰은 번호 없이 바로 연결돼요. 연결 해제하면 그 폰은 다시 '허용'을 받아야 해요.", 13, Ui.SUB2, false));
                for (final String[] p : list) {
                    LinearLayout r = new LinearLayout(a);
                    r.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    TextView n = Ui.text(a, p[1], 15, Ui.TEXT, true);
                    n.setSingleLine(true);
                    n.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
                    Button b = Ui.secondary(a, "연결 해제", new View.OnClickListener() {
                        public void onClick(View v) {
                            rs.unpair(p[0]);
                            fill[0].run();
                        }
                    });
                    r.addView(b, new LinearLayout.LayoutParams(-2, Ui.dp(44)));
                    box.addView(r, Ui.lpTop(-1, -2, 10));
                }
            }
        };
        fill[0].run();
        dlg[0] = new AlertDialog.Builder(a, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("연결된 폰")
                .setView(Ui.scrollWrap(box))
                .setPositiveButton("닫기", null)
                .show();
    }
}
