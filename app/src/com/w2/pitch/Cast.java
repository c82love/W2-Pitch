package com.w2.pitch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

/** Sending the phone's screen to a TV (moved out of MainActivity in 1.0.0 so the batting screen can use it too). */
final class Cast {
    private Cast() {
    }

    /** TV button: Samsung Smart View (Miracast) or Google Cast (Mi Box, Chromecast, Android TV boxes). */
    static void open(final Activity act) {
        new AlertDialog.Builder(act, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("어떤 TV로 보낼까요?")
                .setItems(new String[]{"삼성 TV · 스마트뷰 (미라캐스트)", "구글 캐스트 (미박스, 크롬캐스트, U+ 셋톱 등 안드로이드 TV)"},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) openSmartView(act);
                                else openGoogleCast(act);
                            }
                        })
                .show();
    }

    static final String GOOGLE_HOME = "com.google.android.apps.chromecast.app";

    private static void openGoogleCast(final Activity act) {
        final Intent home = act.getPackageManager().getLaunchIntentForPackage(GOOGLE_HOME);
        AlertDialog.Builder b = new AlertDialog.Builder(act, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("구글 캐스트로 TV에 보내기");
        if (home != null) {
            b.setMessage("구글 홈 앱에서 TV(셋톱)를 누르고 아래쪽 '내 화면 전송'을 누르세요. 전송이 시작되면 W2-Ballpark로 돌아오면 돼요.\n\n"
                    + "TV와 이 폰이 같은 와이파이에 있어야 해요.")
                    .setPositiveButton("구글 홈 열기", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(home);
                            } catch (RuntimeException e) {
                                Toast.makeText(act, "구글 홈 앱을 열지 못했어요", Toast.LENGTH_LONG).show();
                            }
                        }
                    });
        } else {
            b.setMessage("구글 캐스트로 화면을 보내려면 구글 홈 앱이 필요해요. 설치한 뒤 TV(셋톱)를 고르고 '내 화면 전송'을 누르세요.\n\n"
                    + "폰에 '화면 전송' 설정이 있으면 그걸로도 될 수 있어요.")
                    .setPositiveButton("구글 홈 받기", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + GOOGLE_HOME)));
                            } catch (RuntimeException e) {
                                act.startActivity(new Intent(Intent.ACTION_VIEW,
                                        Uri.parse("https://play.google.com/store/apps/details?id=" + GOOGLE_HOME)));
                            }
                        }
                    });
        }
        b.setNeutralButton("폰 화면 전송 설정", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                try {
                    act.startActivity(new Intent("android.settings.CAST_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    Toast.makeText(act, "이 폰에는 화면 전송 설정이 없어요. 구글 홈 앱을 써 주세요", Toast.LENGTH_LONG).show();
                }
            }
        });
        b.setNegativeButton("닫기", null).show();
    }

    private static void openSmartView(final Activity act) {
        Intent[] tries = {
                new Intent().setClassName("com.samsung.android.smartmirroring", "com.samsung.android.smartmirroring.CastingDialog"),
                new Intent("android.settings.CAST_SETTINGS"),
                new Intent("android.settings.WIFI_DISPLAY_SETTINGS"),
        };
        for (Intent i : tries) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(i);
                return;
            } catch (RuntimeException ignored) {
            }
        }
        new AlertDialog.Builder(act, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("TV로 보기")
                .setMessage("화면 위에서 아래로 두 번 내려 빠른 설정을 열고, 스마트뷰(화면 전송)를 눌러 TV를 고르세요.")
                .setPositiveButton("확인", null)
                .show();
    }

}
