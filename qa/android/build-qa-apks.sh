#!/usr/bin/env bash
set -euo pipefail
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK missing}}"
BT="$sdk/build-tools/35.0.0"
JAR="$sdk/platforms/android-36/android.jar"
out="$PWD/qa-apks"
mkdir -p "$out"
tmp=$(mktemp -d); trap 'rm -rf -- "$tmp"' EXIT
# A disposable signing key is exclusively for the ephemeral emulator. Never access production signing material.
keytool -genkeypair -keystore "$tmp/qa.jks" -storepass noirqastream -keypass noirqastream -alias noir-qa -keyalg RSA -keysize 2048 -validity 30 -dname 'CN=NOIR ephemeral QA' >/dev/null
src=$(find app/build/outputs/apk/release -name '*universal*unsigned.apk' -type f -print -quit)
test -n "$src" && test -f "$src"
"$BT/zipalign" -P 16 -f 4 "$src" "$tmp/noir.apk"
"$BT/apksigner" sign --ks "$tmp/qa.jks" --ks-pass pass:noirqastream --out "$out/noir-qa.apk" "$tmp/noir.apk"
"$BT/apksigner" verify --verbose "$out/noir-qa.apk"
"$BT/aapt" dump badging "$out/noir-qa.apk" > "$out/noir-badging.txt"
# Independent HTTP app; no third-party service or protocol bypass needed.
mkdir "$tmp/classes" "$tmp/dex"
javac -source 8 -target 8 -classpath "$JAR" -d "$tmp/classes" qa/android/Probe.java
"$BT/d8" --lib "$JAR" --min-api 31 --output "$tmp/dex" "$tmp/classes/noir/qa/probe/Probe.class"
"$BT/aapt2" link -I "$JAR" --manifest qa/android/probe-manifest.xml -o "$tmp/probe-unsigned.apk"
(cd "$tmp/dex" && zip -q "$tmp/probe-unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$tmp/probe-unsigned.apk" "$tmp/probe.apk"
"$BT/apksigner" sign --ks "$tmp/qa.jks" --ks-pass pass:noirqastream --out "$out/probe-qa.apk" "$tmp/probe.apk"
"$BT/apksigner" verify "$out/probe-qa.apk"
(cd "$out" && sha256sum noir-qa.apk probe-qa.apk > SHA256SUMS.txt)
