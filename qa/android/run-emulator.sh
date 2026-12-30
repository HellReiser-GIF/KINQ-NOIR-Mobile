#!/usr/bin/env bash
set -euo pipefail
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK missing}}"
export PATH="$sdk/platform-tools:$sdk/emulator:$PATH"
mkdir -p qa-results
emupid=''
qa_home=''
export ANDROID_SERIAL=emulator-5554
infra_fail() { echo "Infrastructure blocker: $*" | tee qa-results/infra-error.txt; if [[ -f qa-results/emulator.log ]]; then tail -80 qa-results/emulator.log; fi; exit 2; }
cleanup() {
  set +e
  timeout 20 adb logcat -d -b all -v threadtime > qa-results/logcat.txt 2>&1
  timeout 20 adb shell dumpsys activity exit-info com.kinq.noir.mobile > qa-results/exit-info.txt 2>&1
  timeout 20 adb shell dumpsys activity services com.kinq.noir.mobile > qa-results/services-end.txt 2>&1
  timeout 20 adb shell dumpsys connectivity > qa-results/connectivity-end.txt 2>&1
  timeout 20 adb shell dumpsys package com.kinq.noir.mobile > qa-results/package.txt 2>&1
  timeout 10 adb emu kill >/dev/null 2>&1
  if [[ -n "$emupid" ]]; then kill "$emupid" 2>/dev/null; wait "$emupid" 2>/dev/null; fi
  if [[ -n "$qa_home" && -d "$qa_home" ]]; then rm -rf -- "$qa_home"; fi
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
# The earlier run recorded SDK packages only BEFORE installing emulator/image. Capture actual
# installed state now; distinguish SDK package registration failures from AVD home failures.
"${SDKMANAGER:-sdkmanager}" --sdk_root="$sdk" --list_installed 2>&1 | tee qa-results/sdk-installed-after.txt
grep -E '^[[:space:]]*emulator[[:space:]]*\|' qa-results/sdk-installed-after.txt >/dev/null || infra_fail 'SDK manager does not recognize installed emulator package'
grep -F "$NOIR_QA_IMAGE" qa-results/sdk-installed-after.txt >/dev/null || infra_fail 'SDK manager does not recognize installed requested system image'
[[ -x "$sdk/emulator/emulator" ]] || infra_fail 'Native emulator missing after SDK install'
"${AVDMANAGER:-avdmanager}" list device > qa-results/avd-devices.txt
if ! grep -F "\"$NOIR_QA_DEVICE\"" qa-results/avd-devices.txt >/dev/null; then
  echo "Required device profile missing: $NOIR_QA_DEVICE" | tee qa-results/infra-error.txt; exit 2
fi
# Make Java AVD manager and native emulator agree on a single private home. Modern tools use
# ANDROID_USER_HOME/ANDROID_AVD_HOME; HOME and Java user.home are aligned as fallback. Unset
# deprecated ANDROID_SDK_HOME (its legacy paths differ between CLI/emulator implementations).
qa_home=$(mktemp -d "${RUNNER_TEMP:-/tmp}/noir-avd.XXXXXX")
export HOME="$qa_home" ANDROID_USER_HOME="$qa_home/.android" ANDROID_EMULATOR_HOME="$qa_home/.android"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
unset ANDROID_SDK_HOME
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Duser.home=$qa_home"
mkdir -p "$ANDROID_AVD_HOME"
{
  printf 'HOME=%s\nANDROID_USER_HOME=%s\nANDROID_EMULATOR_HOME=%s\nANDROID_AVD_HOME=%s\nANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$HOME" "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME" "$ANDROID_AVD_HOME" "$sdk" "$sdk"
  printf 'AVDMANAGER=%s\n' "${AVDMANAGER:-avdmanager}"
} > qa-results/avd-environment.txt
avd_dir="$ANDROID_AVD_HOME/noirqa.avd"
avd_ini="$ANDROID_AVD_HOME/noirqa.ini"
image_dir="$sdk/${NOIR_QA_IMAGE//;/\/}"
[[ -f "$image_dir/system.img" && -f "$image_dir/source.properties" ]] || infra_fail "Requested image files are missing at $image_dir after SDK install"
# avdmanager 12.0 can return success even when no registration file reached emulator's lookup path.
# Assert actual output files instead of trusting the exit status alone.
if ! printf 'no\n' | "${AVDMANAGER:-avdmanager}" create avd --force -n noirqa -p "$avd_dir" -k "$NOIR_QA_IMAGE" -d "$NOIR_QA_DEVICE" 2>&1 | tee qa-results/avd-create.log; then
  infra_fail 'avdmanager create avd failed (see avd-create.log)'
fi
find "$qa_home" -maxdepth 4 -type f -name '*.ini' -print > qa-results/avd-created-ini-paths.txt
[[ -s "$avd_ini" ]] || infra_fail "AVD registration not found: $avd_ini"
[[ -s "$avd_dir/config.ini" ]] || infra_fail "AVD config missing: $avd_dir/config.ini"
cp "$avd_ini" qa-results/noirqa.ini
cp "$avd_dir/config.ini" qa-results/noirqa-config.ini
registered_path=$(sed -n 's/^path=//p' "$avd_ini" | head -1 | tr -d '\r')
[[ -n "$registered_path" && "$(realpath -e "$registered_path")" == "$(realpath -e "$avd_dir")" ]] || infra_fail 'AVD index references a different data directory'
configured_image=$(sed -n 's/^image.sysdir.1=//p' "$avd_dir/config.ini" | head -1 | tr -d '\r')
[[ -n "$configured_image" ]] || infra_fail 'AVD config lacks image.sysdir.1'
if [[ "$configured_image" != /* ]]; then configured_image="$sdk/$configured_image"; fi
[[ "$(realpath -e "$configured_image")" == "$(realpath -e "$image_dir")" ]] || infra_fail "AVD points to wrong SDK image: $configured_image"
# This check is native emulator discovery, not just Java's listing.
if ! "$sdk/emulator/emulator" -list-avds 2>&1 | tee qa-results/emulator-list-avds.txt; then infra_fail 'emulator -list-avds failed'; fi
grep -Fx noirqa qa-results/emulator-list-avds.txt || infra_fail 'Native emulator cannot discover noirqa'
"${AVDMANAGER:-avdmanager}" list avd > qa-results/avd-list-manager.txt 2>&1 || true
adb start-server
# Keep AVD data across app process restarts, not across test runs.
"$sdk/emulator/emulator" -avd noirqa -port 5554 -accel on -gpu swiftshader_indirect -no-window -no-snapshot -no-boot-anim -no-audio -no-metrics -memory 2048 > qa-results/emulator.log 2>&1 &
emupid=$!
# Do not block on adb wait-for-device before checking the emulator child alive. Poll the actual PID
# and ADB in the same bounded loop, so an immediately failed emulator reports its real log.
for attempt in $(seq 1 240); do
  if ! kill -0 "$emupid" 2>/dev/null; then
    status=0; wait "$emupid" || status=$?; emupid=''
    infra_fail "Emulator exited before boot (status $status)"
  fi
  state=$(timeout 5 adb get-state 2>/dev/null || true)
  if [[ "$state" == device ]]; then
    boot=$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
    if [[ "$boot" == 1 ]]; then break; fi
  fi
  if [[ $attempt == 240 ]]; then infra_fail 'Emulator boot timeout'; fi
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
python3 qa/android/ui_qa.py --form "$NOIR_QA_FORM" --seconds "${NOIR_QA_SOAK_SECONDS:-900}" --suite "${NOIR_QA_SUITE:-full}" --out qa-results

# Additional independent debug dashboard instrumentation, strictly on the isolated GitHub
# QA emulator. The complete release APK upgrade/UI/900s soak above must pass first; retain
# its final state before uninstalling only the disposable emulator app for this separation.
if [[ ${NOIR_QA_DASHBOARD_INSTRUMENTATION:-0} == 1 ]]; then
  [[ ${GITHUB_ACTIONS:-false} == true && $ANDROID_SERIAL == emulator-5554 ]] || infra_fail 'Instrumentation is CI-only'
  [[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]] || infra_fail 'Instrumentation requires a verified Android emulator'
  mkdir -p qa-results/release-before-debug-instrumentation
  adb shell dumpsys package com.kinq.noir.mobile > qa-results/release-before-debug-instrumentation/package.txt
  adb shell dumpsys connectivity > qa-results/release-before-debug-instrumentation/connectivity.txt
  adb shell dumpsys activity services com.kinq.noir.mobile > qa-results/release-before-debug-instrumentation/services.txt
  adb logcat -d -b all -v threadtime > qa-results/release-before-debug-instrumentation/logcat.txt
  debug_apk=$(find app/build/outputs/apk/debug -name '*universal*debug.apk' -type f -print -quit)
  test_apk=$(find app/build/outputs/apk/androidTest/debug -name '*debug-androidTest.apk' -type f -print -quit)
  [[ -f $debug_apk && -f $test_apk ]] || infra_fail 'Debug and instrumentation APKs unavailable'
  BT="$sdk/build-tools/35.0.0"
  "$BT/aapt" dump badging "$debug_apk" | grep -E "package: name='com\.kinq\.noir\.mobile' versionCode='140' versionName='1\.4\.0'"
  "$BT/aapt" dump badging "$test_apk" | grep -E "package: name='com\.kinq\.noir\.mobile\.test'"
  printf '%s\n' 'Independent debug APK/test pair; release UI qualification already completed.'
  adb shell am force-stop com.kinq.noir.mobile
  adb uninstall com.kinq.noir.mobile
  adb install -t "$debug_apk"
  adb install -t "$test_apk"
  adb logcat -c
  adb shell am instrument -w -r -e class io.github.romanvht.byedpi.NoirDashboardVisibilityTest com.kinq.noir.mobile.test/androidx.test.runner.AndroidJUnitRunner | tee qa-results/dashboard-debug-instrumentation.txt
  grep -E '^OK \(2 tests\)[[:space:]]*$' qa-results/dashboard-debug-instrumentation.txt
  ! grep -E 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' qa-results/dashboard-debug-instrumentation.txt
  echo 'Independent debug dashboard instrumentation: two tests PASS (legacy test classes compiled only).'
fi
