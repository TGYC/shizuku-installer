#!/bin/sh
# Shizuku 安装器 构建脚本（资源无关：javac + d8 + 手写 AXML + apksigner，不需要 aapt2）
#
# 默认从 /tmp/sdk 读取 Android 工具，可用环境变量覆盖：
#   ANDROID_JAR   android.jar      （例如 $ANDROID_HOME/platforms/android-34/android.jar）
#   D8_JAR        d8.jar           （build-tools/<ver>/lib/d8.jar）
#   APKSIGNER_JAR apksigner.jar    （build-tools/<ver>/lib/apksigner.jar）
#   BUILD_DIR     临时构建目录      （默认 /tmp/szi-build）
set -e
PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK="${SDK:-/tmp/sdk}"
AJ="${ANDROID_JAR:-$SDK/p37x/android-37.0/android.jar}"
D8="${D8_JAR:-$SDK/bt34/android-14/lib/d8.jar}"
SIGNER="${APKSIGNER_JAR:-$SDK/bt34/android-14/lib/apksigner.jar}"
B="${BUILD_DIR:-/tmp/szi-build}"

for f in "$AJ" "$D8" "$SIGNER"; do
  if [ ! -f "$f" ]; then
    echo "缺少构建依赖: $f" >&2
    echo "请设置 ANDROID_JAR / D8_JAR / APKSIGNER_JAR 指向对应的 jar。" >&2
    exit 1
  fi
done

rm -rf "$B"
mkdir -p "$B/classes" "$B/dex" "$B/apk" "$PROJ/out"

echo "== javac"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJ" \
  -cp "$PROJ/libs/shizuku-api-13.1.0.jar:$PROJ/libs/shizuku-aidl-13.1.0.jar:$PROJ/libs/shizuku-shared-13.1.0.jar:$PROJ/libs/shizuku-provider-13.1.0.jar" \
  -d "$B/classes" "$PROJ"/src/io/minis/shizukuinstaller/*.java

echo "== d8"
java -cp "$D8" com.android.tools.r8.D8 --min-api 28 --lib "$AJ" --output "$B/dex" \
  "$B"/classes/io/minis/shizukuinstaller/*.class "$PROJ"/libs/*.jar
ls -la "$B/dex"

echo "== manifest"
python3 "$PROJ/build_manifest.py" "$B/apk/AndroidManifest.xml"

echo "== package"
cp "$B/dex/classes.dex" "$B/apk/classes.dex"
( cd "$B/apk" && zip -q -r "$B/unsigned.apk" AndroidManifest.xml classes.dex )

if [ ! -f "$PROJ/shizukuinstaller.keystore" ]; then
  echo "== keystore"
  keytool -genkeypair -keystore "$PROJ/shizukuinstaller.keystore" -alias installer -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android -dname "CN=Shizuku Installer, O=Minis, C=CN"
fi

echo "== sign"
java -jar "$SIGNER" sign --ks "$PROJ/shizukuinstaller.keystore" --ks-pass pass:android --ks-key-alias installer \
  --min-sdk-version 28 --out "$PROJ/out/Shizuku安装器.apk" "$B/unsigned.apk"
java -jar "$SIGNER" verify --verbose "$PROJ/out/Shizuku安装器.apk" | head -8

echo "== done"
ls -la "$PROJ/out/Shizuku安装器.apk"
