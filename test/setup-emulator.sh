#!/usr/bin/env bash
# Installs the APK and turns on what a person would turn on in Settings.
set -euo pipefail
cd "$(dirname "$0")/.."
adb install -r build/toddlerlock.apk >/dev/null
adb shell settings put secure enabled_accessibility_services com.jmandel.toddlerlock/com.jmandel.toddlerlock.LockService
adb shell settings put secure accessibility_enabled 1
adb shell cmd notification allow_dnd com.jmandel.toddlerlock
for i in $(seq 20); do
  out=$(adb shell am broadcast -n com.jmandel.toddlerlock/.DebugReceiver -a dump 2>/dev/null | tr -d '\r' | grep -o 'data="[^"]*"' || true)
  case "$out" in *state=*) echo "$out"; exit 0;; esac
  sleep 0.5
done
echo "service did not start" >&2; exit 1
