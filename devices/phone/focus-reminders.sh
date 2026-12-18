#!/data/data/com.termux/files/usr/bin/bash
# 每日固定提醒（Termux 通知 + 震动），时间从 config.ini 的 [reminders] 读取。
# PID 文件 ~/.focus-reminders.pid，日志 ~/focus-reminders.log。
export HOME="${HOME:-/data/data/com.termux/files/home}"
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$HOME/bin:$PATH"
INSTALL_DIR="${REFLECTION_DIR:-$(cat "$HOME/.reflection-dir" 2>/dev/null || echo "$HOME/60day-reflection")}"
PID_FILE="$HOME/.focus-reminders.pid"
LAST_FILE="$HOME/.focus-reminders.last"
if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
  exit 0
fi
echo $$ > "$PID_FILE"
trap 'rm -f "$PID_FILE"' EXIT
termux-wake-lock >/dev/null 2>&1

cfg_time() { python3 "$INSTALL_DIR/lib/config.py" get reminders "$1" "$2" 2>/dev/null || echo "$2"; }
T_MORNING="$(cfg_time morning 07:30)"
T_NOON="$(cfg_time noon 12:40)"
T_EVENING="$(cfg_time evening 21:30)"
T_CHARGE="$(cfg_time charge 22:10)"
T_REFLECT="$(cfg_time reflect 22:20)"
STOP_FILE="$HOME/.focus-reminders.stop"

notify() {
  termux-notification --id "$1" --title "$2" --content "$3" --priority high --vibrate 600 --sound >/dev/null 2>&1
  termux-vibrate -d 400 -f >/dev/null 2>&1
}

while [ ! -f "$STOP_FILE" ]; do
  NOW="$(date +%H:%M)"
  LAST="$(cat "$LAST_FILE" 2>/dev/null || echo '')"
  if [ "$NOW" != "$LAST" ]; then
    echo "$NOW" > "$LAST_FILE"
    case "$NOW" in
      "$T_MORNING") notify 2101 "早读提醒" "该早读了，20 分钟起步" ;;
      "$T_NOON") notify 2102 "午睡提醒" "午休 20–30 分钟，别刷手机" ;;
      "$T_EVENING") notify 2103 "停一停" "到收尾时间了，准备休息" ;;
      "$T_CHARGE") notify 2104 "手机充电" "手机放到书桌充电，别带上床" ;;
      "$T_REFLECT") notify 2105 "60 天反思" "点桌面「60 天反思」填今天这页，写完就睡" ;;
    esac
  fi
  sleep 20
done
