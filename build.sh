#!/bin/sh
# Shizuku 安装器 构建脚本（资源无关：javac + d8 + 手写 AXML + apksigner）
set -e
PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK=/tmp/sdk
AJ=$SDK/p37x/android-37.0/android.jar
D8=$SDK/bt34/android-14/lib/d8.jar
SIGNER=$SDK/bt34/android-14/lib/apksigner.jar
B=/tmp/szi-build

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
