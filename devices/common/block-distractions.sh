#!/data/data/com.termux/files/usr/bin/bash
# 任务时间禁用娱乐应用：
# 只有当天 14 天反思 / 每日主线里写了「休息」的时间段才能打开；
# 写了任务的时间段、没安排的时间都禁用（浏览器不拦）。
# 依赖 ~/bin/rish（本机 adb 或 Shizuku shell）；要改禁用的应用改 config.ini 的 [blocker] blocklist
export HOME="${HOME:-/data/data/com.termux/files/home}"
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$HOME/bin:$PATH"
INSTALL_DIR="${REFLECTION_DIR:-$(cat "$HOME/.reflection-dir" 2>/dev/null || echo "$HOME/60day-reflection")}"
RSH="$HOME/bin/rish"

# 从 config.ini 读禁用列表，读不到用默认值（QQ 和所有浏览器未列入，随时可用）
BLOCKLIST="$(python3 "$INSTALL_DIR/lib/config.py" get blocker blocklist "com.dragon.read tv.danmaku.bili com.xingin.xhs com.smile.gifmaker com.kwai.hisense com.tencent.tmgp.sgame com.ss.android.ugc.aweme com.ss.android.ugc.livelite com.ss.android.yumme.video" 2>/dev/null)"
[ -z "$BLOCKLIST" ] && BLOCKLIST="com.dragon.read tv.danmaku.bili com.xingin.xhs com.smile.gifmaker com.kwai.hisense com.tencent.tmgp.sgame com.ss.android.ugc.aweme com.ss.android.ugc.livelite com.ss.android.yumme.video"
# 转义单引号，避免写进远端脚本时破坏引号
BLOCKLIST_SAFE="$(python3 - "$BLOCKLIST" <<'PY'
import sys
print(sys.argv[1].replace("'", "'" + chr(92) + "''"), end="")
PY
)"
# 到点后强制锁屏时间（默认取 [reminders] charge，去掉冒号成 HHMM）
CHARGE_HM="$(python3 "$INSTALL_DIR/lib/config.py" get reminders charge 22:10 2>/dev/null | tr -d ':')"
case "$CHARGE_HM" in [0-9][0-9][0-9][0-9]) ;; *) CHARGE_HM=2210 ;; esac

LOG="$HOME/block-distractions.log"
REST_FILE="$HOME/.block-rest.txt"
REMOTE_REST="/data/local/tmp/block-rest.txt"
cd "$INSTALL_DIR" || exit 1
if [ -f "$HOME/.block-distractions.pid" ] && kill -0 "$(cat "$HOME/.block-distractions.pid")" 2>/dev/null; then
  exit 0
fi
echo $$ > "$HOME/.block-distractions.pid"
termux-wake-lock >/dev/null 2>&1
if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 200000 ]; then
  : > "$LOG"
fi
echo "START $(date '+%F %T') pid=$$" >> "$LOG"

# 远端脚本先落到 Termux 文件，再通过 stdin 传到手机的 /data/local/tmp，
# 避免多行命令经 adb shell 参数传递时换行被改写
REMOTE_FILE="$HOME/.block-remote.sh"
cat > "$REMOTE_FILE" <<RSH
BL='$BLOCKLIST_SAFE'
ALLOW_FILE='$REMOTE_REST'
T0=\$(date +%s)
while true; do
  # 优先取 mFocusedApp（通知栏/输入法/弹窗盖在上面时，mCurrentFocus 会是 NotificationShade 之类，看不到下面的应用）
  PKG=\$(dumpsys window displays 2>/dev/null | awk '/mFocusedApp=/{for(i=1;i<=NF;i++){if(\$i ~ /\//){split(\$i,a,"/"); print a[1]; exit}}}')
  if [ -z "\$PKG" ]; then
    PKG=\$(dumpsys window displays 2>/dev/null | awk '/mCurrentFocus=/{split(\$3,a,"/"); print a[1]; exit}')
  fi
  if [ -n "\$PKG" ]; then
    HM=\$(date +%H%M | sed 's/^0*//')
    [ -z "\$HM" ] && HM=0
    ALLOW=0
    if [ -f "\$ALLOW_FILE" ]; then
      while IFS= read -r line; do
        case "\$line" in
          [0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9])
            S=\$(echo "\$line" | cut -d- -f1 | sed 's/^0*//'); [ -z "\$S" ] && S=0
            E=\$(echo "\$line" | cut -d- -f2 | sed 's/^0*//'); [ -z "\$E" ] && E=0
            if [ "\$E" -gt "\$S" ]; then
              if [ "\$HM" -ge "\$S" ] && [ "\$HM" -lt "\$E" ]; then ALLOW=1; fi
            else
              if [ "\$HM" -ge "\$S" ] || [ "\$HM" -lt "\$E" ]; then ALLOW=1; fi
            fi
            ;;
        esac
      done < "\$ALLOW_FILE"
    fi
    if [ "\$ALLOW" = "0" ]; then
      case " \$BL " in
        *" \$PKG "*)
          am force-stop "\$PKG" >/dev/null 2>&1
          input keyevent KEYCODE_HOME >/dev/null 2>&1
          if [ "\$HM" -ge $CHARGE_HM ] && [ "\$HM" -lt 2400 ]; then
            input keyevent KEYCODE_SLEEP >/dev/null 2>&1
          fi
          echo "BLOCKED \$PKG \$(date +%H:%M)"
          sleep 2
          continue
          ;;
      esac
    fi
  fi
  sleep 1
  # 只跑 20 秒就退出，让 Termux 侧重新算一次休息时间段
  if [ \$(( \$(date +%s) - T0 )) -ge 20 ]; then
    break
  fi
done
RSH

app_name() {
  case "$1" in
    com.dragon.read) echo "番茄免费小说" ;;
    tv.danmaku.bili) echo "哔哩哔哩" ;;
    com.xingin.xhs) echo "小红书" ;;
    com.smile.gifmaker|com.kwai.hisense) echo "快手" ;;
    com.tencent.tmgp.sgame) echo "王者荣耀" ;;
    com.ss.android.ugc.aweme|com.ss.android.ugc.livelite|com.ss.android.yumme.video) echo "抖音" ;;
    *) echo "娱乐应用" ;;
  esac
}

while true; do
  START_TS=$(date +%s)
  # 0) 看护反思网页服务：HTTP 不通就自动拉起（脚本会自动清理卡死进程）
  PORT_CHECK="$(python3 "$INSTALL_DIR/lib/config.py" get server port 8765 2>/dev/null || echo 8765)"
  if ! python3 - "$PORT_CHECK" <<'PY' >>"$LOG" 2>&1
import sys, urllib.request
try:
    with urllib.request.urlopen(f"http://127.0.0.1:{sys.argv[1]}/", timeout=3) as r:
        sys.exit(0 if r.status == 200 else 1)
except Exception:
    sys.exit(1)
PY
  then
    "$HOME/bin/reflection-web-start.sh" >> "$LOG" 2>&1 || true
  fi
  # 1) 算今天的休息时间段并上传
  python3 "$INSTALL_DIR/rest_windows.py" > "$REST_FILE" 2>>"$LOG" || : > "$REST_FILE"
  if ! timeout -k 2 50 "$RSH" -c "cat > $REMOTE_REST" < "$REST_FILE" >> "$LOG" 2>&1; then
    echo "UPLOAD_FAIL $(date '+%F %T')" >> "$LOG"
  fi
  # 2) 上传远端脚本（单行命令）
  if ! timeout -k 2 50 "$RSH" -c 'cat > /data/local/tmp/block-distractions.sh' < "$REMOTE_FILE" >> "$LOG" 2>&1; then
    echo "UPLOAD_FAIL $(date '+%F %T')" >> "$LOG"
  fi
  # 3) 运行 20 秒左右的检测循环，输出 BLOCKED 行由 Termux 侧记日志/通知
  timeout -k 2 55 "$RSH" -c 'sh /data/local/tmp/block-distractions.sh' 2>>"$LOG" | while IFS= read -r line; do
    case "$line" in
      BLOCKED\ *)
        echo "$(date '+%F %T') $line" >> "$LOG"
        PKG=${line#BLOCKED }
        PKG=${PKG%% *}
        NAME=$(app_name "$PKG")
        NOW=$(date +%s)
        LAST=$(cat "$HOME/.block-last-notify" 2>/dev/null || echo 0)
        if [ $((NOW - LAST)) -ge 15 ]; then
          echo "$NOW" > "$HOME/.block-last-notify"
          CONTENT="$NAME 已关掉：现在是任务/未安排时间，只有表里写了「休息」的时间段能玩"
          termux-notification --id 2190 --title "现在是任务时间" --content "$CONTENT" --priority high --vibrate 400 --sound >/dev/null 2>&1
          termux-vibrate -d 300 -f >/dev/null 2>&1
        fi
        ;;
    esac
  done
  END_TS=$(date +%s)
  if [ $((END_TS - START_TS)) -lt 8 ]; then
    echo "RSH_EXIT_EARLY $(date '+%F %T')" >> "$LOG"
    NOW=$(date +%s)
    LAST=$(cat "$HOME/.block-shizuku-warn" 2>/dev/null || echo 0)
    if [ $((NOW - LAST)) -ge 600 ]; then
      echo "$NOW" > "$HOME/.block-shizuku-warn"
      termux-notification --id 2191 --title "娱乐应用禁用没在运行" --content "rish 没连上：打开 Shizuku 点启动，或连电脑启动 adb" --priority high >/dev/null 2>&1
    fi
    sleep 20
  else
    sleep 1
  fi
done
