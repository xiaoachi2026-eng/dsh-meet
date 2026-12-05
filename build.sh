#!/usr/bin/env bash
# build.sh —— 无 Gradle 构建 APK（macOS / Linux）
# 用法:  ANDROID_SDK=/path/to/sdk bash build.sh
# 需要:  JDK 17（javac/java/keytool）、SDK 里的 android.jar 与 build-tools
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK:-${ANDROID_HOME:-}}"
[ -n "$SDK" ] || { echo "请设置 ANDROID_SDK"; exit 1; }

ANDROID_JAR="$(find "$SDK" -name android.jar | head -n1)"
BT="$(dirname "$(find "$SDK" -path '*/lib/d8.jar' | head -n1)")/.."
[ -n "$ANDROID_JAR" ] || { echo "找不到 android.jar"; exit 1; }
[ -f "$BT/lib/d8.jar" ] || { echo "找不到 build-tools"; exit 1; }

BUILD="$ROOT/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/gen"

echo "[1/6] javac"
find "$ROOT/src" -name '*.java' > "$BUILD/srcs.txt"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -d "$BUILD/classes" @"$BUILD/srcs.txt"

echo "[2/6] d8"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$ANDROID_JAR" --min-api 24 \
     --output "$BUILD/classes" @"$BUILD/classes.txt"

echo "[3/6] aapt2 compile"
if [ -d "$ROOT/res" ]; then
  "$BT/aapt2" compile --dir "$ROOT/res" -o "$BUILD/res.zip"
fi

echo "[4/6] aapt2 link"
LINK=("$BT/aapt2" link -o "$BUILD/unsigned.apk" -I "$ANDROID_JAR"
      --manifest "$ROOT/AndroidManifest.xml" --java "$BUILD/gen")
[ -f "$BUILD/res.zip" ] && LINK+=("$BUILD/res.zip")
"${LINK[@]}"

echo "[5/6] 打包 dex"
cp "$BUILD/unsigned.apk" "$BUILD/app-unsigned.apk"
cd "$BUILD" && zip -q app-unsigned.apk classes/classes.dex && cd "$ROOT"

echo "[6/6] 签名"
KS="$ROOT/meet.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias meet -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=DSH Meet, O=DSH, C=CN" -noprompt
fi
java -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
  --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$ROOT/meet.apk" "$BUILD/app-unsigned.apk"

echo "完成: $ROOT/meet.apk"
