#!/usr/bin/env bash
# 正式版 APK：品牌包名 com.eggyauctionking，名称 EggyAuctionking，图标自绘。
# 界面类全部打进 APK 直连装配（ShellActivity 自包含模式），不再连 8011、不再 dex 热更。
# 与预览壳并存安装：预览壳仍是 com.pixelsight.shell。
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SHELL="$HERE/shell"
FORMAL="$HERE/formal"
SRC="$ROOT/app/src/main/java"
OUT="$HERE/out"

ANDROID_JAR="${ANDROID_JAR:-/root/projects/111/build-libs/android-all.jar}"
R8_JAR="${R8_JAR:-/root/projects/111/build-libs/r8.jar}"
FRAMEWORK_RES="${FRAMEWORK_RES:-/usr/share/android-framework-res/framework-res.apk}"

for f in "$ANDROID_JAR" "$R8_JAR" "$FRAMEWORK_RES"; do
  [ -f "$f" ] || { echo "缺少 $f" >&2; exit 1; }
done

mkdir -p "$OUT"
rm -rf "$OUT/formal-build"
mkdir -p "$OUT/formal-build/classes" "$OUT/formal-build/dex"

echo "[1/5] aapt2 资源 + 清单"
ASSETS="$OUT/formal-build/assets"
mkdir -p "$ASSETS/rooms"
cp "$ROOT/tools/imagequant/assets/gameplay/地图品质上限/"*.json "$ASSETS/rooms/" 2>/dev/null || true
# 界面自带资源（面板图片、登录/验证码网页与动画库）：正式包不连本地 8011，全部打进 APK
if [ -d "$ROOT/app/src/main/assets" ]; then
  cp -r "$ROOT/app/src/main/assets/." "$ASSETS/"
fi
# 背景视频：取 uploads 里最新的 mp4 打进 assets/bg.mp4（center-crop 由代码侧适配所有机型）
BG_MP4="$(ls -t "$ROOT/uploads/"*.mp4 2>/dev/null | head -1 || true)"
if [ -n "$BG_MP4" ] && [ -f "$BG_MP4" ]; then cp "$BG_MP4" "$ASSETS/bg.mp4"; fi
aapt2 compile --dir "$FORMAL/res" -o "$OUT/formal-build/res.zip" >/dev/null
aapt2 link \
  -I "$FRAMEWORK_RES" \
  --manifest "$FORMAL/AndroidManifest.xml" \
  -A "$ASSETS" \
  -o "$OUT/formal-build/unsigned.apk" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 1 --version-name 1.0.0 \
  --auto-add-overlay \
  "$OUT/formal-build/res.zip" >/dev/null

echo "[2/5] javac 全部源码（app + 壳）"
find "$SRC" "$SHELL/src" -name '*.java' > "$OUT/formal-build/sources.txt"
javac --release 8 -nowarn -encoding UTF-8 \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/formal-build/classes" @"$OUT/formal-build/sources.txt" 2>&1 | grep -v '^警告\|^warning' || true

echo "[3/5] d8"
find "$OUT/formal-build/classes" -name '*.class' > "$OUT/formal-build/classes.txt"
java -cp "$R8_JAR" com.android.tools.r8.D8 \
  --release --min-api 26 --lib "$ANDROID_JAR" \
  --output "$OUT/formal-build/dex" @"$OUT/formal-build/classes.txt" >/dev/null

echo "[4/5] 打包 classes.dex"
python3 - "$OUT/formal-build/unsigned.apk" "$OUT/formal-build/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY
zipalign -f 4 "$OUT/formal-build/unsigned.apk" "$OUT/formal-build/aligned.apk"

echo "[5/5] 签名"
KS="$OUT/formal.ks"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias formalkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=EggyAuctionking,O=EggyAuctionking,C=CN" >/dev/null 2>&1
fi
rm -f "$OUT/EggyAuctionking.apk"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias formalkey --out "$OUT/EggyAuctionking.apk" "$OUT/formal-build/aligned.apk"

echo "完成：$OUT/EggyAuctionking.apk"
