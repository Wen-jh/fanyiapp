#!/usr/bin/env bash
# The hosted Ubuntu runner normally has all three packages already installed.
set -euo pipefail
sdk="${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK root}"
packages=()
[[ -x "$sdk/platform-tools/adb" ]] || packages+=("platform-tools")
[[ -s "$sdk/platforms/android-36/android.jar" ]] || packages+=("platforms;android-36")
tools="$sdk/build-tools/34.0.0"
if [[ ! -x "$tools/aapt" || ! -x "$tools/apksigner" || ! -x "$tools/zipalign" ]]; then
  packages+=("build-tools;34.0.0")
fi
if (( ${#packages[@]} )); then
  manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
  if [[ ! -x "$manager" ]]; then
    manager=$(command -v sdkmanager) || { echo 'Missing Android command-line tools' >&2; exit 1; }
  fi
  "$manager" --sdk_root="$sdk" "${packages[@]}"
fi
test -s "$sdk/platforms/android-36/android.jar"
test -x "$sdk/platform-tools/adb"
"$tools/aapt" version
"$tools/apksigner" version
test -x "$tools/zipalign"
