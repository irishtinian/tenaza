#!/usr/bin/env bash
set -euo pipefail
SERIAL="U8BBB20430100613"
PORT="19877"
SHOT="/tmp/tenaza-final-shots"
rm -rf "$SHOT" && mkdir -p "$SHOT"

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

dump_ui() {
  local out="$1"
  adb -s "$SERIAL" shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb -s "$SERIAL" shell cat /sdcard/ui.xml | tr '>' '\n' > "$out"
}

adb -s "$SERIAL" reverse "tcp:$PORT" "tcp:$PORT"
node /home/casa/Projects/tenaza/scripts/mock_v4_gateway.mjs > "$SHOT/mock.log" 2>&1 &
MOCK_PID=$!
cleanup() {
  kill "$MOCK_PID" 2>/dev/null || true
  adb -s "$SERIAL" reverse --remove "tcp:$PORT" 2>/dev/null || true
}
trap cleanup EXIT
sleep 1

adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am force-stop com.tenaza
adb -s "$SERIAL" shell input keyevent KEYCODE_HOME
sleep 0.5
adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$SERIAL" shell wm dismiss-keyguard
adb -s "$SERIAL" shell monkey -p com.tenaza -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 3

# 1. Dashboard with LIVE Pending Approval -> tap Allow once
adb -s "$SERIAL" exec-out screencap -p > "$SHOT/01-pending-approval.png"
dump_ui "$SHOT/u01.xml"
tap_node "$SHOT/u01.xml" 'text="Allow once"' || true
sleep 1.5

# 2. Crons tab -> capture & toggle first Switch
adb -s "$SERIAL" shell input tap 1344 1080
sleep 1.5
adb -s "$SERIAL" exec-out screencap -p > "$SHOT/04-crons-live.png"
dump_ui "$SHOT/u02.xml"
tap_node "$SHOT/u02.xml" 'checkable="true"' || true
sleep 1.5

# 3. Chat tab -> pick Alpha -> send message -> capture streaming response
adb -s "$SERIAL" shell input tap 576 1080
sleep 1.5
dump_ui "$SHOT/u03.xml"
tap_node "$SHOT/u03.xml" 'text="Alpha"' || true
sleep 1.5
dump_ui "$SHOT/u04.xml"
tap_node "$SHOT/u04.xml" 'class="android.widget.EditText"' || true
sleep 0.5
adb -s "$SERIAL" shell input text "HelloTenaza"
sleep 0.5
adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
sleep 0.5
dump_ui "$SHOT/u05.xml"
tap_node "$SHOT/u05.xml" 'content-desc="Enviar"|content-desc="Send"' || adb -s "$SERIAL" shell input tap 1860 950
sleep 2
adb -s "$SERIAL" exec-out screencap -p > "$SHOT/02-chat-streaming.png"

# 4. Arena tab -> select Alpha & Beta -> Launch Arena -> send message
adb -s "$SERIAL" shell input tap 960 1080
sleep 1.5
dump_ui "$SHOT/u06.xml"
tap_node "$SHOT/u06.xml" 'text="Alpha"' || true
sleep 0.5
tap_node "$SHOT/u06.xml" 'text="Beta"' || true
sleep 0.8
dump_ui "$SHOT/u07.xml"
tap_node "$SHOT/u07.xml" 'text="Launch Arena' || true
sleep 2
dump_ui "$SHOT/u08.xml"
tap_node "$SHOT/u08.xml" 'class="android.widget.EditText"' || true
sleep 0.5
adb -s "$SERIAL" shell input text "CompareModels"
sleep 0.5
adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
sleep 0.5
dump_ui "$SHOT/u09.xml"
tap_node "$SHOT/u09.xml" 'content-desc="Send to Arena"' || adb -s "$SERIAL" shell input tap 1860 950
sleep 2.5
adb -s "$SERIAL" exec-out screencap -p > "$SHOT/03-arena-live.png"

curl -s http://127.0.0.1:19877/assertions
echo ""
cat "$SHOT/mock.log"
