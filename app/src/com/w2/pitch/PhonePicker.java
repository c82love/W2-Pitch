package com.w2.pitch;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.4.11: in the "connect to the camera phone" window, list every camera phone on the same Wi-Fi
 * (its name and what it is doing), so with two camera phones the user taps one instead of typing.
 * The 4-digit number of each phone is remembered after the first time, so a tap connects at once.
 */
final class PhonePicker {

    interface Pick {
        /** UI thread. savedCode is the number used last time with this phone, or null. */
        void picked(RemoteServer.Found f, String savedCode);
    }

    private PhonePicker() {}

    static String savedCode(SharedPreferences p, String id) {
        return id == null ? null : p.getString("phoneCode_" + id, null);
    }

    static void saveCode(SharedPreferences p, String id, String code) {
        if (id != null && code != null && code.matches("[0-9]{4}")) p.edit().putString("phoneCode_" + id, code).apply();
    }

    /**
     * Keeps listening while the window is open and shows one button per phone in list.
     * wantRole: phones doing this come first (null = any). lastId: the phone used last time comes first.
     */
    static void run(final Activity a, final Dialog dlg, final LinearLayout list, final TextView status,
                    final String what, final String wantRole, final String lastId, final SharedPreferences prefs, final Pick pick) {
        final Handler ui = new Handler(Looper.getMainLooper());
        final android.content.Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            String shown = null;
            int rounds = 0;

            public void run() {
                while (dlg.isShowing() && !a.isFinishing()) {
                    final List<RemoteServer.Found> found = RemoteServer.findAll(app, 2500);
                    rounds++;
                    final List<RemoteServer.Found> sorted = sort(found, wantRole, lastId);
                    StringBuilder key = new StringBuilder();
                    for (RemoteServer.Found f : sorted) key.append(f.addr).append(f.id).append(f.role).append(';');
                    final boolean changed = !key.toString().equals(shown);
                    shown = key.toString();
                    final boolean first = rounds == 1;
                    ui.post(new Runnable() {
                        public void run() {
                            if (!dlg.isShowing()) return;
                            if (changed || first) show(a, list, status, what, sorted, lastId, prefs, pick, dlg);
                        }
                    });
                }
            }
        }, "w2-pick").start();
    }

    private static List<RemoteServer.Found> sort(List<RemoteServer.Found> in, String wantRole, String lastId) {
        List<RemoteServer.Found> out = new ArrayList<RemoteServer.Found>();
        for (int pass = 0; pass < 3; pass++) {
            for (RemoteServer.Found f : in) {
                boolean last = f.id.equals(lastId);
                boolean want = wantRole == null || wantRole.equals(f.role);
                int rank = last && want ? 0 : want ? 1 : 2;
                if (rank == pass) out.add(f);
            }
        }
        return out;
    }

    private static void show(final Activity a, LinearLayout list, TextView status, String what,
                             List<RemoteServer.Found> found, String lastId, final SharedPreferences prefs,
                             final Pick pick, final Dialog dlg) {
        list.removeAllViews();
        if (found.isEmpty()) {
            status.setText("같은 와이파이에서 " + what + "을 못 찾았어요. " + what + "이 켜져 있는지, 같은 와이파이인지 확인해 주세요. 계속 찾고 있어요.");
            status.setTextColor(Ui.SUB2);
            return;
        }
        status.setText(found.size() == 1 ? what + "을 찾았어요. 눌러서 연결해요." : what + " " + found.size() + "대를 찾았어요. 연결할 폰을 누르세요.");
        status.setTextColor(Ui.GREEN);
        for (final RemoteServer.Found f : found) {
            final String code = savedCode(prefs, f.id);
            String label = f.name + (f.role.isEmpty() ? "" : " · " + f.role) + (f.id.equals(lastId) ? " · 지난번" : "");
            Button b = Ui.secondary(a, label, new View.OnClickListener() {
                public void onClick(View v) {
                    if (dlg.isShowing()) pick.picked(f, code);
                }
            });
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setAllCaps(false);
            list.addView(b, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
            TextView note = Ui.text(a, code != null ? "번호 기억함: 누르면 바로 연결돼요" : "처음이에요: 누른 뒤 4자리 번호를 넣어요", 11, Ui.SUB, false);
            list.addView(note, Ui.lpTop(-1, -2, 2));
        }
    }
}
