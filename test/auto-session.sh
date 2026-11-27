#!/usr/bin/env bash
# Auto pin + 3-button navigation, end to end. Needs a rooted emulator (keys via
# sendevent), the app paired with Wireless debugging and its helper running.
set -uo pipefail
pass=0; fail=0
a() { timeout 20 adb shell "$@" | tr -d '\r'; }
dump() { a am broadcast -n com.jmandel.toddlerlock/.DebugReceiver -a "$@" | grep -o 'data="[^"]*"'; }
field() { dump dump | grep -o "$1=[^ \"]*" | cut -d= -f2; }
top() { a dumpsys activity activities | grep -m1 topResumedActivity | grep -o '[a-z.]*/[A-Za-z.$]*'; }
pinmode() { a dumpsys activity activities | grep -m1 -o 'mLockTaskModeState=[A-Z]*' | cut -d= -f2; }
nav() { a settings get secure navigation_mode; }
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; pass=$((pass+1)); else echo "FAIL $1: expected '$2', got '$3'"; fail=$((fail+1)); fi; }
adb root >/dev/null 2>&1; sleep 2; adb wait-for-device
KBD=$(a getevent -lp | awk '/^add device/{d=$4} /KEY_VOLUMEUP/{print d; exit}')
pattern() { a "for k in 115 115 114 114; do sendevent $KBD 1 \$k 1; sendevent $KBD 0 0 0; sendevent $KBD 1 \$k 0; sendevent $KBD 0 0 0; sleep 0.15; done"; }
wait_for() { for i in $(seq 40); do [ "$($1)" = "$2" ] && return; sleep 0.25; done; }

a settings put global adb_wifi_enabled 1; sleep 4
# adb root restarts adbd, which ends the helper; start it again (as a person would after a restart).
check "helper starts through Wireless debugging" '"started"' "$(dump helper-start | cut -d= -f2)"
check "helper answers" ok "$(dump helper --es cmd ping | cut -d= -f2 | tr -d '"' | cut -d' ' -f1)"
check "wrong token is refused" "err" "$(a "echo 'nottoken ping' | toybox nc 127.0.0.1 47211")"
check "unknown command is refused" "err" "$(a "echo 'nottoken sh -c id' | toybox nc 127.0.0.1 47211")"
dump end >/dev/null; dump auto-on >/dev/null
a cmd activity task lock stop >/dev/null 2>&1
a cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural; sleep 3
check "starts on gesture navigation" 2 "$(nav)"
# Magnification on the two-finger swipe, as set in Settings; a session must leave it there.
a settings put secure accessibility_gesture_targets com.android.server.accessibility.MagnificationController
a settings delete secure accessibility_button_targets >/dev/null; a settings put secure accessibility_button_mode 1
shortcuts() { a settings list secure | grep -E "^accessibility_(button_mode|button_targets|gesture_targets)=" | sort | tr '\n' ' '; }
before=$(shortcuts)
a am force-stop com.android.settings; a am start -W -a android.settings.SETTINGS >/dev/null; sleep 1
want=$(top)

pattern; wait_for pinmode PINNED; wait_for nav 0
check "keys lock" LOCKED "$(field state)"
check "session pins the app on screen" PINNED "$(pinmode)"
check "session switches to 3-button" 0 "$(nav)"
check "same app still on top" "$want" "$(top)"
a input tap 850 2337; a input tap 540 2337; sleep 1
check "3-button bar is covered" "$want" "$(top)"

pattern; sleep 1
check "keys unlock" UNLOCKED "$(field state)"
check "still pinned and 3-button while unlocked" "PINNED 0" "$(pinmode) $(nav)"
pattern; sleep 1
check "keys re-lock without re-pinning issues" "LOCKED PINNED" "$(field state) $(pinmode)"
pattern; sleep 1

dump end >/dev/null; wait_for pinmode NONE; wait_for nav 2
check "End unpins" NONE "$(pinmode)"
check "End puts gesture navigation back" 2 "$(nav)"
for i in $(seq 30); do [ "$(shortcuts)" = "$before" ] && break; sleep 0.5; done
check "accessibility shortcuts are as they were" "$before" "$(shortcuts)"

pattern; wait_for pinmode PINNED; wait_for nav 0
check "second session pins again" "PINNED 0" "$(pinmode) $(nav)"
pattern; sleep 1
a cmd activity task lock stop; wait_for nav 2; sleep 1
check "unpinning while unlocked ends the session" OFF "$(field state)"
check "and puts gesture navigation back" 2 "$(nav)"

a am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null; sleep 1
pattern; sleep 3
check "on the home screen it locks but does not pin" "LOCKED NONE" "$(field state) $(pinmode)"
pattern; sleep 1; dump end >/dev/null; wait_for nav 2
check "nav restored after that session" 2 "$(nav)"
dump auto-off >/dev/null
echo "$pass passed, $fail failed"
[ $fail = 0 ]
