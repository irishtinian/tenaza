#!/usr/bin/env bash
set -euo pipefail
SERIAL="U8BBB20430100613"
PORT="19877"
SHOT="/tmp/tenaza-arena-shots"
rm -rf "$SHOT" && mkdir -p "$SHOT"

dump_ui() {
  adb -s "$SERIAL" shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb -s "$SERIAL" shell cat /sdcard/ui.xml | tr '>' '\n' > "$1"
}

tap_node() {
  local xml="$1"
  local pattern="$2"
  local coords
  coords=$(grep -E "$pattern" "$xml" | head -n 1 | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE '[0-9]+' | tr '\n' ' ' || true)
  if [ -n "$coords" ]; then
    local x1 y1 x2 y2
    read -r x1 y1 x2 y2 <<< "$coords"
    adb -s "$SERIAL" shell input tap "$(((x1+x2)/2))" "$(((y1+y2)/2))"
    return 0
  fi
  return 1
}

adb -s "$SERIAL" reverse "tcp:$PORT" "tcp:$PORT"
node /home/casa/Projects/tenaza/scripts/mock_v4_gateway.mjs > "$SHOT/mock.log" 2>&1 &
MOCK_PID=$!
trap "kill $MOCK_PID 2>/dev/null || true; adb -s $SERIAL reverse --remove tcp:$PORT 2>/dev/null || true" EXIT
sleep 1

adb -s "$SERIAL" shell am force-stop com.tenaza
adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$SERIAL" shell wm dismiss-keyguard
adb -s "$SERIAL" shell monkey -p com.tenaza -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 4

# Go directly to Arena tab
adb -s "$SERIAL" shell input tap 960 1080
sleep 1.5
dump_ui "$SHOT/a1.xml"
tap_node "$SHOT/a1.xml" 'text="Alpha"' || true
sleep 0.8
dump_ui "$SHOT/a1b.xml"
tap_node "$SHOT/a1b.xml" 'text="Beta"' || true
sleep 0.8
dump_ui "$SHOT/a2.xml"
tap_node "$SHOT/a2.xml" 'text="Launch Arena' || true
sleep 2
dump_ui "$SHOT/a3.xml"
tap_node "$SHOT/a3.xml" 'class="android.widget.EditText"' || true
sleep 0.5
adb -s "$SERIAL" shell input text "CompareModels"
sleep 0.8
dump_ui "$SHOT/a4.xml"
tap_node "$SHOT/a4.xml" 'content-desc="Send to Arena"' || true
sleep 2.5
adb -s "$SERIAL" exec-out screencap -p > "$SHOT/arena-live.png"
curl -s http://127.0.0.1:19877/assertions
echo ""
cat "$SHOT/mock.log"
