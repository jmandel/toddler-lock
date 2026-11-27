#!/usr/bin/env bash
# End-to-end check on a running emulator: pin Settings, lock with the key
# pattern, try to escape and change things, unlock, unpin. Every step has a
# short timeout.
#
# Keys must come from a real input device: the accessibility key filter never
# sees `adb shell input keyevent`. So this needs a rootable (google_apis, not
# playstore) image, where keys are written to the kernel with sendevent.
set -uo pipefail
SHOTS=${SHOTS:-/tmp/toddlerlock-shots}; mkdir -p "$SHOTS"
pass=0; fail=0
a() { timeout 20 adb shell "$@" | tr -d '\r'; }
dump() { a am broadcast -n com.jmandel.toddlerlock/.DebugReceiver -a "${1:-dump}" | grep -o 'data="[^"]*"'; }
field() { dump | grep -o "$1=[^ \"]*" | cut -d= -f2; }
top() { a dumpsys activity activities | grep -m1 topResumedActivity | grep -o '[a-z.]*/[A-Za-z.$]*'; }
pinmode() { a dumpsys activity activities | grep -m1 -o 'mLockTaskModeState=[A-Z]*' | cut -d= -f2; }
check() { # name expected actual
  if [ "$2" = "$3" ]; then echo "ok   $1"; pass=$((pass+1)); else echo "FAIL $1: expected '$2', got '$3'"; fail=$((fail+1)); fi; }
adb root >/dev/null 2>&1; sleep 2; adb wait-for-device
KBD=$(a getevent -lp | awk '/^add device/{d=$4} /KEY_VOLUMEUP/{print d; exit}')
[ -n "$KBD" ] || { echo "no input device with volume keys (need a rootable image)"; exit 2; }
# hw CODE...: press and release each Linux key code, 150 ms apart.
hw() { local cmd=""; for k in "$@"; do
  cmd="$cmd sendevent $KBD 1 $k 1; sendevent $KBD 0 0 0; sendevent $KBD 1 $k 0; sendevent $KBD 0 0 0; sleep 0.15;"; done
  a "$cmd"; }
VUP=115 VDOWN=114 MUTE=113 BACK=158 HOMEKEY=172 PLAY=164
pattern() { hw $VUP $VUP $VDOWN $VDOWN; sleep 1; }
shot() { timeout 20 adb exec-out screencap -p > "$SHOTS/$1.png"; }

dump end >/dev/null
a cmd activity task lock stop >/dev/null 2>&1
setvol() { a cmd media_session volume --stream 3 --set "$1" >/dev/null 2>&1; }
setvol 5
a input keyevent KEYCODE_WAKEUP
a am force-stop com.android.settings
a am start -W -a android.settings.SETTINGS >/dev/null; sleep 2
want=$(top); echo "app under test: $want"
task=$(a am stack list | grep -m1 -o 'taskId=[0-9]*: com.android.settings' | grep -o '[0-9]*')
a am task lock "$task" >/dev/null; sleep 2
check "pinned" PINNED "$(pinmode)"

dnd_before=$(field dnd)
pattern
check "pattern locks" LOCKED "$(field state)"
sleep 1
check "pattern leaves the volume where it was" 5 "$(field music)"
check "DND alarms only" 4 "$(field dnd)"
shot locked

# Taps on the Settings list, a long press, multi-step drags.
for xy in "540 800" "540 1200" "300 1600" "900 400"; do a input tap $xy; done
a input swipe 540 1500 540 1490 1500
a input swipe 100 1200 1000 1200 200
sleep 1
check "taps do nothing" "$want" "$(top)"

hw $BACK; sleep 1
check "back ignored" "$want" "$(top)"
hw $VUP $VUP $VUP $VDOWN $VUP $VUP $VUP; sleep 1
check "volume keys ignored" 5 "$(field music)"
setvol 1; sleep 1
check "volume put back after another app changes it" 5 "$(field music)"
hw $MUTE $PLAY; sleep 1
check "mute key ignored" false "$(field musicMuted)"

# System gestures: home swipe from the bottom edge, back from the side, shade from the top.
a input swipe 540 2395 540 1400 150; sleep 1
check "home gesture does not leave (pinned)" "$want" "$(top)"
a input swipe 2 1200 500 1200 150; sleep 1
check "back gesture does not leave" "$want" "$(top)"
a input swipe 540 2 540 1500 200; sleep 1
shot after-shade-swipe
hw $HOMEKEY; sleep 1
check "home key does not leave (pinned)" "$want" "$(top)"
check "still locked" LOCKED "$(field state)"

pattern
check "pattern unlocks" UNLOCKED "$(field state)"
check "DND restored" "$dnd_before" "$(field dnd)"
shot unlocked
hw $VUP $VDOWN; sleep 0.5
check "volume keys work when unlocked" 5 "$(field music)"
a input tap 540 1200; sleep 1
moved=$(top)
[ "$moved" != "$want" ] && check "taps work when unlocked" yes yes || check "taps work when unlocked" "not $want" "$moved"
hw $BACK; sleep 1

pattern
check "pattern re-locks" LOCKED "$(field state)"
pattern
check "pattern unlocks again" UNLOCKED "$(field state)"
a cmd activity task lock stop >/dev/null 2>&1; sleep 2
check "unpinning while unlocked ends the session" OFF "$(field state)"

# Option: tap 1, 2, 3 after the keys (off by default).
dump tap-on >/dev/null
a am start -W -a android.settings.SETTINGS >/dev/null; sleep 1
pattern
check "option: keys lock" LOCKED "$(field state)"
pattern
check "option: keys alone do not unlock" LOCKED "$(field state)"
t=$(dump); shot challenge
xy() { echo "$t" | grep -o "$1=[0-9,]*" | cut -d= -f2 | tr , ' '; }
[ -n "$(xy t1)" ] && check "option: keys show the 1-2-3 circles" yes yes || check "option: keys show the 1-2-3 circles" yes no
a input tap $(xy t2); sleep 0.5
check "option: tapping 2 first cancels" "" "$(xy_now=$(dump); echo "$xy_now" | grep -o 't1=')"
pattern; t=$(dump)
a input tap $(xy t1); a input tap $(xy t2); a input tap $(xy t3); sleep 1
check "option: keys then 1-2-3 unlocks" UNLOCKED "$(field state)"
dump tap-off >/dev/null; dump end >/dev/null

echo "$pass passed, $fail failed (screenshots in $SHOTS)"
[ "$fail" = 0 ]
