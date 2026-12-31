#!/bin/bash
# Screen check on the emulator (see .github/workflows/layout-check.yml). Test build only.
set -u
PKG=com.w2.pitch
APK=app/build/outputs/apk/debug/app-debug.apk
mkdir -p shots
adb install -r -g "$APK" || exit 1
# 1.4.11: screen size can be changed for one run (S25+ by default; small phone: 1080x1920 at 480)
SIZE=${W2SIZE:-1080x2340}
DENS=${W2DENS:-450}
adb shell wm size $SIZE
adb shell wm density $DENS
sleep 2
# 1.4.13: show which size really took effect
echo "화면 크기: $(adb shell wm size | tr '\r\n' '  ') / $(adb shell wm density | tr '\r\n' '  ')"
adb shell settings put system accelerometer_rotation 0
adb shell settings put secure immersive_mode_confirmations confirmed
sleep 3

SHOTS="home_pitch home_bat pitch_start remote_choice set_basic set_adv set_voice set_help hs_check stats_pitch stats_bat
zone_pitcher zone_floor zone_catcher zone_tools live live_gl live_codec live_chip options remote viewer_addr
bat:setup_basic bat:setup_adv bat:setup_voice bat:setup_help bat:qr bat:pitcher bat:side bat:placement bat:play bat:summary bat:aux bat:calibrate
swing:place swing:cam swing:replay swing:compare swing:compare_over swing:compare_ref swing:list swing:ref swing:ref_done swing:help"

: > shots/summary.txt
for O in ${W2ORIENT:-2 1}; do
  [ "$O" = 2 ] && ON="세로" || ON="가로"
  for S in $SHOTS; do
    N="$O-${S//:/_}"
    timeout 20 adb shell am force-stop $PKG
    timeout 20 adb logcat -c
    timeout 40 adb shell am start -W -n $PKG/.MainActivity --es w2shot "$S" --ei w2orient $O > /dev/null 2>&1
    sleep 7
    timeout 30 adb exec-out screencap -p > "shots/$N.png"
    timeout 20 adb logcat -d -v raw -s W2AUDIT:* W2POSE:* AndroidRuntime:E > "shots/$N.log" 2>/dev/null
    P=$(grep -c "| \(OUTSIDE\|TEXT-CUT-HEIGHT\|TEXT-CUT-WIDTH\|TEXT-ELLIPSIS\|BUTTON-SMALL\|CUT-BY-PARENT\|NEEDS-SCROLL\|CRASH\) " "shots/$N.log")
    C=$(grep -c "FATAL EXCEPTION" "shots/$N.log")
    echo "=== $ON $S: 문제 $P, 앱 멈춤 $C" | tee -a shots/summary.txt
    grep "| \(OUTSIDE\|TEXT-CUT-HEIGHT\|TEXT-CUT-WIDTH\|TEXT-ELLIPSIS\|BUTTON-SMALL\|CUT-BY-PARENT\|NEEDS-SCROLL\|CRASH\|SIZE\) " "shots/$N.log" | sed 's/^/    /' | head -40 | tee -a shots/summary.txt
    grep -A6 "FATAL EXCEPTION" "shots/$N.log" | sed 's/^/    /' | head -14 | tee -a shots/summary.txt
    grep -a "ms/frame\|^start \|new engine failed\|lighter model" "shots/$N.log" | sed 's/^/    사람 인식: /' | head -6 | tee -a shots/summary.txt
    # a small copy of the picture, printed into the log so it can be looked at without downloading
    if command -v convert > /dev/null; then
      convert "shots/$N.png" -resize 400x400 -quality 55 "shots/$N.jpg" 2>/dev/null && {
        echo "SHOT-BEGIN $N"
        base64 -w 4000 "shots/$N.jpg"
        echo
        echo "SHOT-END $N"
      }
    fi
  done
done
adb shell am force-stop $PKG
exit 0
