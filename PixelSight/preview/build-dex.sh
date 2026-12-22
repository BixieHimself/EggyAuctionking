#!/usr/bin/env bash
# 编译界面代码 -> ui.dex。改完 UI 跑这个，预览壳会在 1-2 秒内自动换上。
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SRC="$ROOT/app/src/main/java"
OUT="$HERE/out"

ANDROID_JAR="${ANDROID_JAR:-/root/projects/111/build-libs/android-all.jar}"
R8_JAR="${R8_JAR:-/root/projects/111/build-libs/r8.jar}"

for f in "$ANDROID_JAR" "$R8_JAR"; do
  [ -f "$f" ] || { echo "缺少 $f（可用 ANDROID_JAR / R8_JAR 环境变量覆盖）" >&2; exit 1; }
done

# 强制 Bug 检查门禁：任何未审查的 P1/P2 告警都不允许出包
CHECK="$(cd "$ROOT/../.." && pwd)/tools/check-bugs.sh"
if [ -f "$CHECK" ]; then bash "$CHECK"; fi

mkdir -p "$OUT"
rm -rf "$OUT/classes" "$OUT/sources.txt" "$OUT/classes.dex" "$OUT/ui.dex"
mkdir -p "$OUT/classes"

find "$SRC" -name '*.java' > "$OUT/sources.txt"
# 壳侧类（ShellActivity/AiCaptureService 等）运行时由宿主 ClassLoader 提供，
# 编译期先跑 build-shell.sh 生成它们的 class，挂进 classpath 才能 import。
SHELL_CP="$OUT/shell-build/classes"
CP="$ANDROID_JAR"
if [ -d "$SHELL_CP" ]; then CP="$ANDROID_JAR:$SHELL_CP"; fi
echo "[1/3] javac $(wc -l < "$OUT/sources.txt") 个文件"
javac --release 8 -nowarn -encoding UTF-8 \
  -classpath "$CP" \
  -d "$OUT/classes" @"$OUT/sources.txt" 2>&1 | grep -v '^警告\|^warning' || true

echo "[2/3] d8 -> ui.dex"
# UiPlugin 由壳（父 ClassLoader）提供，绝不能编进 ui.dex，否则强转会 ClassCastException
find "$OUT/classes" -name '*.class' | grep -v '/com/pixelsight/preview/UiPlugin\.class$' > "$OUT/classes.txt"
(cd "$OUT/classes" && jar --create --file "$OUT/api.jar" com/pixelsight/preview/UiPlugin.class)
java -cp "$R8_JAR" com.android.tools.r8.D8 \
  --release --min-api 26 --lib "$ANDROID_JAR" \
  --classpath "$OUT/api.jar" \
  --output "$OUT" @"$OUT/classes.txt" >/dev/null
mv "$OUT/classes.dex" "$OUT/ui.dex"
rm -f "$OUT/classes.txt" "$OUT/sources.txt"

VER="$(sha256sum "$OUT/ui.dex" | cut -c1-12)"
printf '%s' "$VER" > "$OUT/.version.tmp"
mv "$OUT/.version.tmp" "$OUT/version"

echo "[3/3] 完成：ui.dex $(du -h "$OUT/ui.dex" | cut -f1)，版本 $VER"
