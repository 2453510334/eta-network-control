#!/bin/sh
# Eta 应用限速 · APK 构建（无 gradle，全离线）
# 用法：sh build.sh [versionName] [versionCode]
set -e
cd "$(dirname "$0")"

SDK=${SDK:-/opt/android-sdk}
BT="$SDK/build-tools/35.0.0"
AJ="$SDK/platforms/android-35/android.jar"
# 签名：把自己的 keystore 放这里，或者用环境变量指定
#   KS=my.jks KSPASS=yourpass sh build.sh
KS=${KS:-eta.jks}
KSPASS=${KSPASS:-etatiles}
OUT=eta_limiter.apk

VNAME=$1
VCODE=$2
if [ -z "$VNAME" ] || [ -z "$VCODE" ]; then
  if [ -f VERSION ]; then
    [ -z "$VNAME" ] && VNAME=$(sed -n 's/^name=//p' VERSION | head -1)
    [ -z "$VCODE" ] && VCODE=$(sed -n 's/^code=//p' VERSION | head -1)
  fi
fi
if [ -z "$VNAME" ] || [ -z "$VCODE" ]; then
  for p in ./module.prop ../module.prop; do
    [ -f "$p" ] || continue
    [ -z "$VNAME" ] && VNAME=$(sed -n 's/^version=v\{0,1\}//p' "$p" | head -1)
    [ -z "$VCODE" ] && VCODE=$(sed -n 's/^versionCode=//p' "$p" | head -1)
  done
fi
[ -z "$VNAME" ] && VNAME="dev"
[ -z "$VCODE" ] && VCODE="1"
echo "版本: name=$VNAME code=$VCODE"

rm -rf build
mkdir -p build/gen build/classes build/dex

echo "[1/6] aapt2 compile"
"$BT/aapt2" compile --dir res -o build/res.zip

echo "[2/6] aapt2 link"
AOPT=""
[ -d assets ] && AOPT="-A assets"
"$BT/aapt2" link \
  -o build/base.apk \
  -I "$AJ" \
  --manifest AndroidManifest.xml \
  -R build/res.zip \
  $AOPT \
  --java build/gen \
  --min-sdk-version 24 \
  --target-sdk-version 35 \
  --version-code "$VCODE" \
  --version-name "$VNAME" \
  --auto-add-overlay

echo "[3/6] javac"
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ" \
  -d build/classes \
  $(find src build/gen -name '*.java')

echo "[4/6] d8"
"$BT/d8" --lib "$AJ" --release --min-api 24 --output build/dex \
  $(find build/classes -name '*.class')

echo "[5/6] 打包 dex"
( cd build/dex && zip -q ../base.apk classes.dex )

echo "[6/6] zipalign + 签名"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias eta -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$KSPASS" -keypass "$KSPASS" \
    -dname "CN=Eta Network Control, O=Eta, C=CN" >/dev/null 2>&1
fi
rm -f build/aligned.apk "$OUT"
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KSPASS" --key-pass "pass:$KSPASS" \
  --out "$OUT" build/aligned.apk

echo "--- 校验 ---"
"$BT/aapt2" dump badging "$OUT" 2>/dev/null | grep -E "^package:|^application-label:"
ls -l "$OUT"
