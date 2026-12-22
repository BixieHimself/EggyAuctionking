#!/usr/bin/env bash
# 构建一次性安装的预览壳 APK。只有改壳本身时才需要重跑 + 重装。
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SHELL="$HERE/shell"
OUT="$HERE/out"

ANDROID_JAR="${ANDROID_JAR:-/root/projects/111/build-libs/android-all.jar}"
R8_JAR="${R8_JAR:-/root/projects/111/build-libs/r8.jar}"
FRAMEWORK_RES="${FRAMEWORK_RES:-/usr/share/android-framework-res/framework-res.apk}"
PLUGIN_SRC="$ROOT/app/src/main/java/com/pixelsight/preview/UiPlugin.java"

mkdir -p "$OUT"
rm -rf "$OUT/shell-build"
mkdir -p "$OUT/shell-build/classes" "$OUT/shell-build/dex" "$OUT/shell-build/gen"

echo "[1/5] aapt2 资源 + 清单"
aapt2 compile --dir "$SHELL/res" -o "$OUT/shell-build/res.zip" >/dev/null
aapt2 link \
  -I "$FRAMEWORK_RES" \
  --manifest "$SHELL/AndroidManifest.xml" \
  -o "$OUT/shell-build/unsigned.apk" \
  --java "$OUT/shell-build/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 1 --version-name 1.0 \
  --auto-add-overlay \
  "$OUT/shell-build/res.zip" >/dev/null

echo "[2/5] javac 壳代码"
find "$SHELL/src" -name '*.java' > "$OUT/shell-build/sources.txt"
echo "$PLUGIN_SRC" >> "$OUT/shell-build/sources.txt"
javac --release 8 -nowarn -encoding UTF-8 \
  -classpath "$ANDROID_JAR:$OUT/shell-build/gen" \
  -d "$OUT/shell-build/classes" @"$OUT/shell-build/sources.txt" 2>&1 | grep -v '^警告\|^warning' || true

echo "[3/5] d8"
find "$OUT/shell-build/classes" -name '*.class' > "$OUT/shell-build/classes.txt"
java -cp "$R8_JAR" com.android.tools.r8.D8 \
  --release --min-api 26 --lib "$ANDROID_JAR" \
  --output "$OUT/shell-build/dex" @"$OUT/shell-build/classes.txt" >/dev/null

echo "[4/5] 打包 classes.dex"
python3 - "$OUT/shell-build/unsigned.apk" "$OUT/shell-build/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY
zipalign -f 4 "$OUT/shell-build/unsigned.apk" "$OUT/shell-build/aligned.apk"

echo "[5/5] 签名"
KS="$OUT/debug.ks"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=PixelSight Preview,O=Android,C=CN" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$OUT/shell.apk" "$OUT/shell-build/aligned.apk"
apksigner verify --print-certs "$OUT/shell.apk" | head -3

echo "完成：$OUT/shell.apk ($(du -h "$OUT/shell.apk" | cut -f1))"
