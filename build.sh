#!/bin/bash
# Lightweight build: aapt2 + javac + d8 + zipalign + apksigner.
# No Gradle, no dependencies -> tiny APK.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchain/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/workspace/toolchain/android-sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
KEYTOOL="$JAVA_HOME/bin/keytool"

OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/classes" "$OUT/test-classes"

echo "== tests (JVM) =="
"$JAVAC" -encoding UTF-8 -d "$OUT/test-classes" \
  src/app/filmdl/Hls.java src/app/filmdl/Net.java \
  src/app/filmdl/Downloader.java src/app/filmdl/Fmt.java \
  test/app/filmdl/Tests.java
"$JAVA" -Dhttp.nonProxyHosts="127.0.0.1|localhost" -Dhttps.nonProxyHosts="127.0.0.1|localhost" -cp "$OUT/test-classes" app.filmdl.Tests

echo "== resources =="
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" \
  -I "$ANDROID_JAR" --manifest AndroidManifest.xml "$OUT/res.zip"

echo "== compile =="
find src -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" -d "$OUT/classes" @"$OUT/sources.txt" \
  2> >(grep -v "bootstrap class path" >&2 || true)

echo "== dex =="
"$BT/d8" --release --min-api 26 --lib "$ANDROID_JAR" \
  --output "$OUT" $(find "$OUT/classes" -name '*.class')

echo "== package =="
cd "$OUT"
"$JAVA_HOME/bin/jar" uf app-unsigned.apk classes.dex
cd ..

echo "== sign =="
SIGN_DIR="$HOME/workspace/filmdl-signing"
PROPS="$SIGN_DIR/keystore.properties"
if [ ! -f "$PROPS" ]; then
  mkdir -p "$SIGN_DIR"
  PASS=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')
  "$KEYTOOL" -genkeypair -keystore "$SIGN_DIR/filmdl.jks" \
    -alias filmdl -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=FilmDL, O=Saeid, C=IR" >/dev/null 2>&1
  cat > "$PROPS" <<EOF
storeFile=$SIGN_DIR/filmdl.jks
storePassword=$PASS
keyAlias=filmdl
keyPassword=$PASS
EOF
  chmod 600 "$PROPS" "$SIGN_DIR/filmdl.jks"
  echo "signing key created at $SIGN_DIR (outside repo)"
fi
STORE_FILE=$(grep '^storeFile=' "$PROPS" | cut -d= -f2-)
STORE_PASS=$(grep '^storePassword=' "$PROPS" | cut -d= -f2-)
KEY_ALIAS=$(grep '^keyAlias=' "$PROPS" | cut -d= -f2-)
KEY_PASS=$(grep '^keyPassword=' "$PROPS" | cut -d= -f2-)

"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign --ks "$STORE_FILE" --ks-pass "pass:$STORE_PASS" \
  --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASS" \
  --out "$OUT/FilmDL-v0.1.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" verify "$OUT/FilmDL-v0.1.apk"

echo "== done =="
ls -l "$OUT/FilmDL-v0.1.apk"
stat -c '%s bytes' "$OUT/FilmDL-v0.1.apk"
sha256sum "$OUT/FilmDL-v0.1.apk"
