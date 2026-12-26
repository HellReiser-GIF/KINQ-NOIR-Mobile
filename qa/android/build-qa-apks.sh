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

if [[ ${NOIR_QA_RESIGN_BASELINE:-0} == 1 ]]; then
  # Download the exact original public 1.3.1 binary. Verify its official original digest
  # and production certificate before changing ONLY its APK signature for emulator upgrade QA.
  curl --proto '=https' --tlsv1.2 --fail --location --retry 3 'https://github.com/HellReiser-GIF/KINQ-NOIR-Mobile/releases/download/v1.3.1/KINQ-NOIR-Mobile-1.3.1.apk' -o "$tmp/prior-original.apk"
  printf '%s  %s\n' 9ce1e94ba76db6091b1aebb9eb91488cd7e172fc0c4483586d2cbfe27fd5fe17 "$tmp/prior-original.apk" | sha256sum -c -
  "$BT/apksigner" verify --verbose --print-certs "$tmp/prior-original.apk" > "$tmp/prior-orig-certs.txt"
  grep -Fx 'Signer #1 certificate SHA-256 digest: 1fd2d60e12fb8a012483320d1e74e73dd096ed5e5ad6d0685ca68f68d0a39e17' "$tmp/prior-orig-certs.txt"
  "$BT/apksigner" sign --ks "$tmp/qa.jks" --ks-pass pass:noirqastream --out "$out/noir-prior.apk" "$tmp/prior-original.apk"
  for apk in "$out/noir-qa.apk" "$out/noir-prior.apk"; do
    "$BT/apksigner" verify --print-certs "$apk" | grep 'Signer #1 certificate SHA-256 digest:' > "$apk-cert.txt"
  done
  cmp "$out/noir-qa.apk-cert.txt" "$out/noir-prior.apk-cert.txt"
  "$BT/aapt" dump badging "$out/noir-prior.apk" | grep -E "package: name='com\.kinq\.noir\.mobile' versionCode='131' versionName='1\.3\.1'"
  # The APK payload must be unchanged except signing metadata (APK signing block lies outside ZIP entries).
  python3 - "$tmp/prior-original.apk" "$out/noir-prior.apk" <<'PYAPK'
import sys, zipfile, hashlib

def contents(path):
    with zipfile.ZipFile(path) as a:
        return {i.filename: hashlib.sha256(a.read(i.filename)).hexdigest() for i in a.infolist()
                if not i.filename.upper().startswith('META-INF/') and not i.is_dir()}
assert contents(sys.argv[1]) == contents(sys.argv[2]), 'Original 1.3.1 payload changed during signing'
print('Original 1.3.1 APK payload identical after temporary QA signing')
PYAPK
  printf '%s\n' 'disposable-key-same-code-upgrade' > "$out/signing-mode.txt"
  (cd "$out" && sha256sum noir-qa.apk noir-prior.apk probe-qa.apk > SHA256SUMS.txt)
fi
