#!/bin/bash
# Send one key chord to the device through a real uinput kernel keyboard, then
# report how many pixels changed on the scrcpy display.
#   scripts/emu-chord.sh META SPACE
#   scripts/emu-chord.sh META SHIFT 1
set -e
S=${ANDROID_SERIAL:?set ANDROID_SERIAL}
A=${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb
KEYS=""
for k in "$@"; do case "$k" in META) k=LEFTMETA;; ALT) k=LEFTALT;; SHIFT) k=LEFTSHIFT;; CTRL) k=LEFTCTRL;; esac; KEYS="$KEYS KEY_$k"; done
KEYS=${KEYS# }
# Logical display id of the scrcpy virtual display (used for SurfaceFlinger display lookup).
# Android 16+ lists virtual displays in `--display-id`, Android 15 only in `--displays`.
DISP=$($A -s "$S" shell dumpsys SurfaceFlinger --displays | awk '/^Virtual Display/{id=$3} /name="scrcpy"/{print id; exit}')
[ -n "$DISP" ] || { echo "no scrcpy display"; exit 1; }
if $A -s "$S" shell dumpsys SurfaceFlinger --display-id | grep -q 'Virtual display'; then
  PID=$($A -s "$S" shell dumpsys SurfaceFlinger --display-id | awk '/Virtual display/{gsub(/\(/,""); print $2}' | tail -1)
else
  PID=$DISP
fi
[ -n "$PID" ] || { echo "no scrcpy display"; exit 1; }

$A -s "$S" shell screencap -d "$PID" -p /sdcard/chord0.png
$A -s "$S" pull /sdcard/chord0.png /tmp/opencode/chord0.png >/dev/null

python3 - "$KEYS" > /tmp/opencode/chord.json <<'EOF'
import json, sys
keys = sys.argv[1].split()
def ev(k, v): return ["EV_KEY", k, v, "EV_SYN", "SYN_REPORT", 0]
events = []
for k in keys: events += ev(k, 1)
for k in reversed(keys): events += ev(k, 0)
print(json.dumps({"id": 1, "command": "register", "name": "Test Uinput Keyboard", "vid": 6353, "pid": 11330, "bus": "usb",
                  "configuration": [{"type": "UI_SET_EVBIT", "data": ["EV_KEY"]},
                                    {"type": "UI_SET_KEYBIT", "data": ["KEY_LEFTMETA", "KEY_LEFTALT", "KEY_LEFTSHIFT", "KEY_LEFTCTRL", "KEY_SPACE", "KEY_K", "KEY_TAB", "KEY_LEFT", "KEY_RIGHT", "KEY_UP", "KEY_DOWN", "KEY_1", "KEY_2", "KEY_3", "KEY_T", "KEY_L", "KEY_Q", "KEY_W", "KEY_M", "KEY_F", "KEY_S", "KEY_A", "KEY_COMMA", "KEY_ENTER", "KEY_BACKSPACE", "KEY_ESC", "KEY_MINUS", "KEY_EQUAL"]}]}))
print(json.dumps({"id": 1, "command": "delay", "duration": 500}))
print(json.dumps({"id": 1, "command": "inject", "events": events}))
print(json.dumps({"id": 1, "command": "delay", "duration": 200}))
EOF

$A -s "$S" push /tmp/opencode/chord.json /data/local/tmp/chord.json >/dev/null
$A -s "$S" shell "uinput - < /data/local/tmp/chord.json"
sleep 2
$A -s "$S" shell screencap -d "$PID" -p /sdcard/chord1.png
$A -s "$S" pull /sdcard/chord1.png /tmp/opencode/chord1.png >/dev/null
python3 - <<'EOF'
from PIL import Image, ImageChops
a = Image.open('/tmp/opencode/chord0.png').convert('RGB')
b = Image.open('/tmp/opencode/chord1.png').convert('RGB')
d = ImageChops.difference(a, b)
print(f"changed: {sum(1 for p in d.getdata() if p != (0, 0, 0))}  bbox: {d.getbbox()}")
EOF
