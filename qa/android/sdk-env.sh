#!/usr/bin/env bash
# Source this file in every SDK/Gradle/emulator step; Ubuntu runner SDK tools need not be on PATH.
set -euo pipefail
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
if [[ ! -d "$sdk" || ! -w "$sdk" ]]; then sdk="${RUNNER_TEMP:-$HOME}/noir-android-sdk"; mkdir -p "$sdk"; fi
manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$manager" ]]; then
  # Reuse an installed official version if the runner has a numbered cmdline-tools path.
  for possible in "$sdk"/cmdline-tools/*/bin/sdkmanager; do
    if [[ -x "$possible" ]]; then manager="$possible"; break; fi
  done
fi
if [[ ! -x "$manager" ]]; then
  # Official Google SDK repository URL, pinned archive and known checksum from repository metadata.
  work=$(mktemp -d)
  url='https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip'
  curl --proto '=https' --tlsv1.2 --fail --location --retry 3 "$url" -o "$work/tools.zip"
  printf '%s  %s\n' 004febf4fc1c08a429c3a8bb9811ce5b48c69652 "$work/tools.zip" | sha1sum -c -
  printf '%s  %s\n' c71a5ad028f8cd0ed744b0876beb0007f93d082a7ba3e215685bb2b6420da9d3 "$work/tools.zip" | sha256sum -c -
  unzip -q "$work/tools.zip" -d "$work"
  test -x "$work/cmdline-tools/bin/sdkmanager"
  mkdir -p "$sdk/cmdline-tools"
  # Never overwrite an existing SDK install; use a pinned version-specific folder.
  dest="$sdk/cmdline-tools/noir-17093898"
  test ! -e "$dest"
  mv "$work/cmdline-tools" "$dest"
  rm -rf "$work"
  manager="$dest/bin/sdkmanager"
fi
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
export SDKMANAGER="$manager" AVDMANAGER="$(dirname "$manager")/avdmanager"
export PATH="$(dirname "$manager"):$sdk/platform-tools:$sdk/emulator:$PATH"
if [[ -n ${GITHUB_ENV:-} ]]; then
  printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\nSDKMANAGER=%s\nAVDMANAGER=%s\n' "$ANDROID_HOME" "$ANDROID_SDK_ROOT" "$SDKMANAGER" "$AVDMANAGER" >> "$GITHUB_ENV"
  printf '%s\n' "$(dirname "$manager")" "$sdk/platform-tools" "$sdk/emulator" >> "$GITHUB_PATH"
fi
"$SDKMANAGER" --version
# The AGP project selects pinned ndkVersion itself rather than the runner's default NDK variables.
unset ANDROID_NDK_HOME ANDROID_NDK_ROOT ANDROID_NDK || true
