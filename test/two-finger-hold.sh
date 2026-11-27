#!/usr/bin/env bash
# Holds two fingers at once on the touchscreen (rooted emulator only), e.g. Back
# and Overview on 3-button navigation, which is how Android unpins an app.
# Mirrors what the emulator's own touches send (pressure and size, no BTN_TOUCH).
# Usage: two-finger-hold.sh DEVICE X1 Y1 X2 Y2 SECONDS [WIDTH HEIGHT]
set -euo pipefail
dev=$1 x1=$2 y1=$3 x2=$4 y2=$5 secs=$6 W=${7:-1080} H=${8:-2400}
s() { echo $(( $1 * 32767 / $2 )); }
adb shell "
sendevent $dev 3 47 0; sendevent $dev 3 57 101; sendevent $dev 3 53 $(s $x1 $W); sendevent $dev 3 54 $(s $y1 $H);
sendevent $dev 3 58 1024; sendevent $dev 3 48 1280; sendevent $dev 3 49 1280; sendevent $dev 0 0 0;
sendevent $dev 3 47 1; sendevent $dev 3 57 102; sendevent $dev 3 53 $(s $x2 $W); sendevent $dev 3 54 $(s $y2 $H);
sendevent $dev 3 58 1024; sendevent $dev 3 48 1280; sendevent $dev 3 49 1280; sendevent $dev 0 0 0;
sleep $secs;
sendevent $dev 3 47 1; sendevent $dev 3 58 0; sendevent $dev 3 57 -1; sendevent $dev 0 0 0;
sendevent $dev 3 47 0; sendevent $dev 3 58 0; sendevent $dev 3 57 -1; sendevent $dev 0 0 0"
