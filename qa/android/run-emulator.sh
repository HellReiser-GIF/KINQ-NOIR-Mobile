#!/usr/bin/env bash
set -euo pipefail
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK missing}}"
export PATH="$sdk/platform-tools:$sdk/emulator:$PATH"
mkdir -p qa-results
emupid=''
cleanup() {
  set +e
  timeout 20 adb logcat -d -b all -v threadtime > qa-results/logcat.txt 2>&1
  timeout 20 adb shell dumpsys activity exit-info com.kinq.noir.mobile > qa-results/exit-info.txt 2>&1
  timeout 20 adb shell dumpsys activity services com.kinq.noir.mobile > qa-results/services-end.txt 2>&1
  timeout 20 adb shell dumpsys connectivity > qa-results/connectivity-end.txt 2>&1
  timeout 20 adb shell dumpsys package com.kinq.noir.mobile > qa-results/package.txt 2>&1
  timeout 10 adb emu kill >/dev/null 2>&1
  if [[ -n "$emupid" ]]; then kill "$emupid" 2>/dev/null; fi
}
trap cleanup EXIT
# GitHub standard Ubuntu x64 supports KVM (docs.github.com/actions/reference/runners/github-hosted-runners).
# Only adjust access to the emulator device on this disposable VM, not production networking/security.
if [[ ! -e /dev/kvm ]]; then echo 'Infrastructure blocker: /dev/kvm is absent' | tee qa-results/infra-error.txt; exit 2; fi
sudo chmod a+rw /dev/kvm
"${SDKMANAGER:-sdkmanager}" --sdk_root="$sdk" --list > qa-results/sdk-list.txt
# Check that the exact official requested form-factor/architecture image exists before downloading.
grep -F "$NOIR_QA_IMAGE" qa-results/sdk-list.txt >/dev/null || { echo "Image missing: $NOIR_QA_IMAGE" | tee qa-results/infra-error.txt; exit 2; }
yes | "${SDKMANAGER:-sdkmanager}" --sdk_root="$sdk" --licenses >/dev/null || true
"${SDKMANAGER:-sdkmanager}" --sdk_root="$sdk" 'platform-tools' 'emulator' "$NOIR_QA_IMAGE"
"${AVDMANAGER:-avdmanager}" list device > qa-results/avd-devices.txt
if ! grep -F "\"$NOIR_QA_DEVICE\"" qa-results/avd-devices.txt >/dev/null; then
  echo "Required device profile missing: $NOIR_QA_DEVICE" | tee qa-results/infra-error.txt; exit 2
fi
printf 'no\n' | "${AVDMANAGER:-avdmanager}" create avd --force -n noirqa -k "$NOIR_QA_IMAGE" -d "$NOIR_QA_DEVICE"
# Keep AVD data across app process restarts, not across test runs.
emulator -avd noirqa -port 5554 -accel on -gpu swiftshader_indirect -no-window -no-snapshot -no-boot-anim -no-audio -no-metrics -memory 2048 > qa-results/emulator.log 2>&1 &
emupid=$!
export ANDROID_SERIAL=emulator-5554
timeout 240 adb wait-for-device
for attempt in $(seq 1 180); do
  if [[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; then break; fi
  if ! kill -0 "$emupid"; then echo 'Emulator exited before boot' | tee qa-results/infra-error.txt; exit 2; fi
  if [[ $attempt == 180 ]]; then echo 'Emulator boot timeout' | tee qa-results/infra-error.txt; exit 2; fi
  sleep 2
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell svc power stayon true
adb shell getprop > qa-results/device-properties.txt
adb shell pm list features > qa-results/device-features.txt
# Refuse to treat tablet landscape mode as TV: verify OS-level leanback feature.
if [[ "$NOIR_QA_FORM" == tv ]]; then grep -F 'android.software.leanback' qa-results/device-features.txt; else ! grep -F 'android.software.leanback' qa-results/device-features.txt; fi
adb shell wm size > qa-results/display-size.txt
adb shell wm density > qa-results/display-density.txt
(cd qa-apks && sha256sum -c SHA256SUMS.txt)
if [[ -f qa-apks/noir-prior.apk ]]; then
  adb install qa-apks/noir-prior.apk
  export NOIR_QA_UPGRADE_APK="$PWD/qa-apks/noir-qa.apk"
  export NOIR_QA_SIGNING_MODE="$(cat qa-apks/signing-mode.txt)"
else
  adb install qa-apks/noir-qa.apk
fi
adb install qa-apks/probe-qa.apk
# Notification permission only, not VPN consent. VPN authorization must be handled through actual OS dialog.
adb shell pm grant com.kinq.noir.mobile android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb logcat -c
python3 qa/android/ui_qa.py --form "$NOIR_QA_FORM" --seconds "${NOIR_QA_SOAK_SECONDS:-900}" --out qa-results
