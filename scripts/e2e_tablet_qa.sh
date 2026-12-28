#!/usr/bin/env bash
set -euo pipefail

SERIAL="${1:-U8BBB20430100613}"
PORT="${2:-19877}"
TOKEN="tenaza-test-token-2026"
STATE_DIR="/tmp/tenaza-e2e-gateway"
SHOT_DIR="/tmp/tenaza-e2e-shots"

cleanup() {
  pkill -f "tenaza-e2e-gateway" 2>/dev/null || true
  adb -s "$SERIAL" reverse --remove "tcp:$PORT" 2>/dev/null || true
  rm -rf "$STATE_DIR"
}
trap cleanup EXIT

rm -rf "$STATE_DIR" "$SHOT_DIR"
mkdir -m 700 -p "$STATE_DIR" "$SHOT_DIR"

# Pre-create dev config with 2 agents so Multi-Agent Arena can be launched end-to-end
cat > "$STATE_DIR/openclaw.json" <<'JSON'
{
  "gateway": {
    "mode": "local",
    "port": 19877,
    "bind": "loopback",
    "auth": {
      "mode": "token",
      "token": "tenaza-test-token-2026"
    }
  },
  "agents": {
    "entries": {
      "alpha": {
        "name": "Alpha",
        "identity": { "name": "Alpha", "emoji": "🤖" },
        "model": { "primary": "openai/gpt-6.2-sol" }
      },
      "beta": {
        "name": "Beta",
        "identity": { "name": "Beta", "emoji": "⚡" },
        "model": { "primary": "google/gemini-4-neon" }
      }
    }
  }
}
JSON

adb -s "$SERIAL" reverse "tcp:$PORT" "tcp:$PORT"

OPENCLAW_STATE_DIR="$STATE_DIR" openclaw gateway run --dev --port "$PORT" --bind loopback --auth token --token "$TOKEN" --compact > "$SHOT_DIR/gateway.log" 2>&1 &
GW_PID=$!

for i in $(seq 1 30); do
  if ss -ltn | grep -q ":$PORT "; then
    break
  fi
  sleep 1
done
ss -ltn | grep ":$PORT "

# Reset logcat and launch Tenaza
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am force-stop com.tenaza
adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$SERIAL" shell wm dismiss-keyguard
adb -s "$SERIAL" shell monkey -p com.tenaza -c android.intent.category.LAUNCHER 1
sleep 5

# 1. Dashboard (connected with 2 agents)
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/01-dashboard.png"
adb -s "$SERIAL" shell uiautomator dump /sdcard/e2e_01.xml >/dev/null
adb -s "$SERIAL" shell cat /sdcard/e2e_01.xml > "$SHOT_DIR/01-dashboard.xml"

# 2. Tap first agent ("Alpha") -> Agent Detail
# Find Alpha bounds from XML or tap around (400, 740)
ALPHA_Y=$(grep -o 'text="Alpha"[^/]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$SHOT_DIR/01-dashboard.xml" | grep -oE '[0-9]+' | sed -n '2p' || echo "740")
adb -s "$SERIAL" shell input tap 400 "${ALPHA_Y:-740}"
sleep 2
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/02-agent-detail.png"
adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
sleep 1

# 3. Chat tab (2nd of 5 tabs -> x=576, y=1080)
adb -s "$SERIAL" shell input tap 576 1080
sleep 2
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/03-chat.png"

# 4. Arena tab (3rd of 5 tabs -> x=960, y=1080) -> Setup with 2 agents
adb -s "$SERIAL" shell input tap 960 1080
sleep 2
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/04-arena-setup.png"
adb -s "$SERIAL" shell uiautomator dump /sdcard/e2e_04.xml >/dev/null
adb -s "$SERIAL" shell cat /sdcard/e2e_04.xml > "$SHOT_DIR/04-arena-setup.xml"

# Select both agents in Arena Setup (Alpha ~y=370, Beta ~y=520) and tap Launch Arena (~y=770)
adb -s "$SERIAL" shell input tap 300 370
sleep 0.6
adb -s "$SERIAL" shell input tap 300 520
sleep 0.6
adb -s "$SERIAL" shell input tap 960 770
sleep 3
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/05-arena-chat.png"

# 5. Crons tab (4th of 5 tabs -> x=1344, y=1080)
adb -s "$SERIAL" shell input tap 1344 1080
sleep 2
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/06-crons.png"

# 6. Settings tab (5th of 5 tabs -> x=1728, y=1080) -> Light & Dark mode
adb -s "$SERIAL" shell input tap 1728 1080
sleep 2
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/07-settings-light.png"
adb -s "$SERIAL" shell uiautomator dump /sdcard/e2e_07.xml >/dev/null
adb -s "$SERIAL" shell cat /sdcard/e2e_07.xml > "$SHOT_DIR/07-settings-light.xml"

# Tap "Dark" chip in Theme section
DARK_COORDS=$(grep -o 'text="Dark"[^/]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$SHOT_DIR/07-settings-light.xml" | grep -oE '[0-9]+' | tr '\n' ' ' || echo "")
if [ -n "$DARK_COORDS" ]; then
  X1=$(echo "$DARK_COORDS" | awk '{print $1}')
  Y1=$(echo "$DARK_COORDS" | awk '{print $2}')
  adb -s "$SERIAL" shell input tap "$((X1+20))" "$((Y1+15))"
  sleep 1
fi
adb -s "$SERIAL" exec-out screencap -p > "$SHOT_DIR/08-settings-dark.png"

# Restore System theme so we leave tablet clean
SYS_COORDS=$(grep -o 'text="System"[^/]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$SHOT_DIR/07-settings-light.xml" | grep -oE '[0-9]+' | tr '\n' ' ' || echo "")
if [ -n "$SYS_COORDS" ]; then
  X1=$(echo "$SYS_COORDS" | awk '{print $1}')
  Y1=$(echo "$SYS_COORDS" | awk '{print $2}')
  adb -s "$SERIAL" shell input tap "$((X1+20))" "$((Y1+15))"
  sleep 1
fi

# Capture logcat
adb -s "$SERIAL" logcat -d -s WebSocketManager:V GatewayRpcClient:V DashboardVM:V AgentDetailVM:V ChatVM:V ArenaVM:V CronVM:V AndroidRuntime:E > "$SHOT_DIR/logcat.txt"

ls -lh "$SHOT_DIR"/*.png
echo "=== LOGCAT SUMMARY ==="
grep -E "Handshake|Gateway version|RPC <-|Error|Exception|FATAL|Arena iniciada|Cargados" "$SHOT_DIR/logcat.txt" | head -n 60 || true
