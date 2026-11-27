#!/usr/bin/env bash
# Toddler fuzz: with an app pinned and locked, throw random taps, long presses,
# swipes from every edge and random button presses at it, and check after each
# batch that the app is still on top, still pinned, still locked and the volume
# unchanged. Random volume keys can hit the unlock pattern (that is the point
# of counting); when one does, the run re-locks and carries on.
# Usage: fuzz.sh [EVENTS] [VOLUME_KEYS=1]   (rooted emulator; keys via sendevent)
set -uo pipefail
N=${1:-300}; VOLKEYS=${2:-1}
a() { timeout 20 adb shell "$@" | tr -d '\r'; }
dump() { a am broadcast -n com.jmandel.toddlerlock/.DebugReceiver -a "${1:-dump}" | grep -o 'data="[^"]*"'; }
field() { dump | grep -o "$1=[^ \"]*" | cut -d= -f2; }
top() { a dumpsys activity activities | grep -m1 topResumedActivity | grep -o '[a-z.]*/[A-Za-z.$]*'; }
pinmode() { a dumpsys activity activities | grep -m1 -o 'mLockTaskModeState=[A-Z]*' | cut -d= -f2; }
KBD=$(a getevent -lp | awk '/^add device/{d=$4} /KEY_VOLUMEUP/{print d; exit}')
read W H < <(a wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | tr x ' ')

a am force-stop com.android.settings
a am start -W -a android.settings.SETTINGS >/dev/null; sleep 1
want=$(top)
task=$(a am stack list | grep -m1 -o 'taskId=[0-9]*: com.android.settings' | grep -o '[0-9]*')
a am task lock "$task" >/dev/null; sleep 1
dump end >/dev/null; dump lock >/dev/null; sleep 1
music=$(field music)
echo "fuzzing $want, ${W}x${H}, $N events, volume keys: $VOLKEYS"
unlocks=0; escapes=0; i=0; batch=""
r() { echo $(( RANDOM % $1 )); }
while [ $i -lt $N ]; do
  case $(r 10) in
    0|1|2) batch+="input tap $(r $W) $(r $H);" ;;
    3) batch+="input swipe $(r $W) $(r $H) $(r $W) $(r $H) $(( 50 + $(r 400) ));" ;;
    4) x=$(r $W); batch+="input swipe $x $((H-2)) $x $(( H/3 + $(r $((H/2))) )) $(( 100 + $(r 2500) ));" ;;  # from bottom, maybe held
    5) y=$(r $H); batch+="input swipe 1 $y $(( W/2 )) $y 150; input swipe $((W-2)) $y $(( W/2 )) $y 150;" ;;  # edges
    6) x=$(r $W); batch+="input swipe $x 1 $x $(( H/2 )) 250;" ;;  # from top
    7) xy="$(r $W) $(r $H)"; batch+="input swipe $xy $xy $(( 600 + $(r 2000) ));" ;;  # long press
    *) if [ "$VOLKEYS" = 1 ]; then ks=(115 114 113 158 172 164 115 114); else ks=(113 158 172 164); fi
       k=${ks[$(r ${#ks[@]})]}
       batch+="sendevent $KBD 1 $k 1; sendevent $KBD 0 0 0; sendevent $KBD 1 $k 0; sendevent $KBD 0 0 0; sleep 0.1;" ;;
  esac
  i=$((i+1))
  if [ $(( i % 20 )) = 0 ]; then
    a "$batch"; batch=""; sleep 1
    st=$(field state); t=$(top); p=$(pinmode); m=$(field music)
    if [ "$st" != LOCKED ]; then
      unlocks=$((unlocks+1)); echo "  after $i: unlocked by random keys ($st); re-locking"
      [ "$t" != "$want" ] || [ "$p" != PINNED ] && echo "  (while unlocked the app was left: $t $p)"
      a am force-stop com.android.settings; a am start -W -a android.settings.SETTINGS >/dev/null; sleep 1
      task=$(a am stack list | grep -m1 -o 'taskId=[0-9]*: com.android.settings' | grep -o '[0-9]*')
      a am task lock "$task" >/dev/null; dump lock >/dev/null; sleep 1; continue
    fi
    bad=""
    [ "$t" != "$want" ] && bad+=" top=$t"
    [ "$p" != PINNED ] && bad+=" pin=$p"
    [ "$m" != "$music" ] && bad+=" music=$m(was $music)"
    if [ -n "$bad" ]; then escapes=$((escapes+1)); echo "  after $i: ESCAPE$bad"; timeout 20 adb exec-out screencap -p > "/tmp/fuzz-escape-$i.png"
    else echo "  after $i: ok"; fi
  fi
done
echo "done: $N events, $escapes escapes, $unlocks accidental unlocks"
[ $escapes = 0 ]
