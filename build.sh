#!/usr/bin/env bash
# W2-Pitch APK 빌드 스크립트 (Gradle 없이 Android SDK 명령만 사용)
# 1.1.0부터는 ML Kit(손목 뼈대) 때문에 이 스크립트로는 빌드가 안 돼요. GitHub Actions(Gradle)로 빌드해요.
# 필요한 것: JDK 8 이상, Android SDK platform-23 이상 + build-tools(aapt, dx, zipalign, apksigner)
# 서명 키는 저장소 밖에 두고 환경변수로 알려 주세요:
#   W2_KEYSTORE=/경로/w2-pitch.jks W2_KEYSTORE_PASS=비밀번호 ./build.sh
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK:-/usr/lib/android-sdk}"
PLATFORM="${ANDROID_JAR:-$SDK/platforms/android-23/android.jar}"
BT="${BUILD_TOOLS:-$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)}"
VERSION_NAME="$(cat VERSION)"
IFS=. read -r MA MI PA <<<"$VERSION_NAME"
VERSION_CODE=$((MA * 10000 + MI * 100 + PA))
OUT=build
APK="$OUT/W2-Pitch-$VERSION_NAME.apk"

: "${W2_KEYSTORE:?W2_KEYSTORE(서명 키 파일 경로)를 알려 주세요}"
: "${W2_KEYSTORE_PASS:?W2_KEYSTORE_PASS(서명 키 비밀번호)를 알려 주세요}"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "[1/5] Java 컴파일"
javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options \
  -bootclasspath "$PLATFORM" -d "$OUT/classes" \
  $(find app/src -name '*.java')

echo "[2/5] DEX 변환"
"$BT/dx" --dex --min-sdk-version=26 --output="$OUT/dex/classes.dex" "$OUT/classes"

echo "[3/5] 리소스 묶기"
"$BT/aapt" package -f -M app/AndroidManifest.xml -S app/res -A app/assets -I "$PLATFORM" \
  --min-sdk-version 26 --target-sdk-version 33 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -F "$OUT/unsigned.apk"
(cd "$OUT/dex" && "$BT/aapt" add ../unsigned.apk classes.dex >/dev/null)

echo "[4/5] 정렬"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[5/5] 서명"
"$BT/apksigner" sign --ks "$W2_KEYSTORE" --ks-pass env:W2_KEYSTORE_PASS \
  --ks-key-alias w2pitch --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify "$APK"
echo "완료: $APK"
