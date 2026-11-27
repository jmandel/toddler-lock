#!/usr/bin/env bash
# Tiny UI driver for emulator tests.
#   ui.sh tap TEXT_REGEX     tap the first node whose text or description matches
#   ui.sh texts              list visible texts
set -euo pipefail
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr -d '\r'; }
case "$1" in
  texts) dump | python3 -c 'import sys,re; [print(t) for t in re.findall(r"text=\"([^\"]+)\"", sys.stdin.read())]' ;;
  tap)
    xy=$(dump | python3 -c '
import sys,re
pat=re.compile(sys.argv[1])
for m in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    n=m.group(0)
    g=lambda k: (re.search(k+r"=\"([^\"]*)\"",n) or [None,""])[1]
    t=g(" text"); d=g("content-desc")
    if not re.search(r"bounds=",n): continue
    if pat.search(t) or (d and pat.search(d)):
        x1,y1,x2,y2=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups())
        print((x1+x2)//2,(y1+y2)//2); break
' "$2")
    [ -n "$xy" ] || { echo "no node matching $2" >&2; exit 1; }
    adb shell input tap $xy ;;
esac
